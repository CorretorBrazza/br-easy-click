package com.breasyclick.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.breasyclick.App
import com.breasyclick.R
import com.breasyclick.engine.RunState
import com.breasyclick.engine.StartResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import kotlin.math.abs

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private var panelView: View? = null
    private var playStopButton: ImageButton? = null

    private val markers = mutableListOf<Marker>()
    private var wakeLock: PowerManager.WakeLock? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null

    private var captureMode: Boolean = false

    private data class Marker(
        val view: TextView,
        var xPx: Int,
        var yPx: Int
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            Timber.w("Overlay sem permissão; encerrando serviço")
            stopSelf()
            return
        }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(NOTIF_ID, buildNotification("Painel ativo"))
        showPanel()
        observeEngineState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopEverything()
            ACTION_CAPTURE_POINT -> {
                captureMode = true
                toast("Modo captura: arraste o ponto e solte para capturar.")
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stateJob?.cancel()
        serviceScope.cancel()
        removeMarkers()
        panelView?.let { runCatching { wm.removeView(it) } }
        panelView = null
        releaseWakeLock()
        super.onDestroy()
    }

    private fun showPanel() {
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_panel, FrameLayout(this), false)
        val params = overlayParams(
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 120
        }

        val playStop = view.findViewById<ImageButton>(R.id.btnPlayStop)
        val addPoint = view.findViewById<ImageButton>(R.id.btnAddPoint)
        val removePoint = view.findViewById<ImageButton>(R.id.btnRemovePoint)
        val close = view.findViewById<ImageButton>(R.id.btnClose)

        playStop.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { togglePlayStop() }
        ))
        addPoint.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { addMarkerAtCenter() }
        ))
        removePoint.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { removeLastMarker() }
        ))
        close.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { stopEverything() }
        ))

        panelView = view
        playStopButton = playStop
        wm.addView(view, params)
    }

    private fun togglePlayStop() {
        val container = (application as App).container
        val engine = container.engine
        val state = engine.state.value
        if (state is RunState.Running || state is RunState.Armed) {
            engine.stop()
            toast("Automação parada")
            return
        }

        val selectedId = container.prefsStore.getSelectedMacroId()
        val macro = selectedId?.let { container.macroRepository.get(it) }
            ?: container.macroRepository.all().firstOrNull { it.enabled }

        if (macro == null) {
            toast("Selecione/crie uma macro no app antes de iniciar.")
            return
        }
        if (!macro.enabled) {
            toast("A macro selecionada está desativada.")
            return
        }

        when (val result = engine.start(macro)) {
            StartResult.Started -> toast("Macro iniciada: ${macro.name}")
            is StartResult.LimitReached -> {
                val msg = if (result.canWatchReward) {
                    "Limite diário atingido. Assista um vídeo para ganhar +5 execuções."
                } else {
                    "Limite diário atingido."
                }
                toast(msg)
            }
            StartResult.ServiceNotReady -> toast("Ative o serviço de acessibilidade do BR Easy Click.")
            is StartResult.Invalid -> toast("Macro inválida: ${result.reason}")
        }
    }

    private fun addMarkerAtCenter() {
        val dm = resources.displayMetrics
        val sizePx = dp(44)
        val x = (dm.widthPixels / 2 - sizePx / 2).coerceAtLeast(0)
        val y = (dm.heightPixels / 2 - sizePx / 2).coerceAtLeast(0)

        val markerView = TextView(this).apply {
            text = (markers.size + 1).toString()
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            background = getDrawable(R.drawable.bg_marker)
        }

        val params = overlayParams(sizePx, sizePx).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }

        val marker = Marker(view = markerView, xPx = x, yPx = y)
        markerView.setOnTouchListener(MarkerTouchListener(marker, params, sizePx))
        wm.addView(markerView, params)
        markers.add(marker)
        toast("Ponto ${markers.size} adicionado. Arraste para ajustar.")
    }

    private fun removeLastMarker() {
        val last = markers.removeLastOrNull() ?: run {
            toast("Não há pontos para remover.")
            return
        }
        runCatching { wm.removeView(last.view) }
        renumberMarkers()
    }

    private fun renumberMarkers() {
        markers.forEachIndexed { index, marker -> marker.view.text = (index + 1).toString() }
    }

    private fun removeMarkers() {
        markers.forEach { runCatching { wm.removeView(it.view) } }
        markers.clear()
    }

    private fun observeEngineState() {
        val engine = (application as App).container.engine
        stateJob = serviceScope.launch {
            engine.state.collect { state ->
                updatePlayIcon(state)
                when (state) {
                    is RunState.Running -> {
                        acquireWakeLock()
                        val msg = when (state.phase) {
                            RunState.Running.Phase.WAITING_TARGET_FOREGROUND -> "Aguardando app alvo..."
                            RunState.Running.Phase.WAITING_CONDITION -> "Aguardando condicao..."
                            RunState.Running.Phase.EXECUTING_ACTION -> "Executando passo ${state.stepIndex + 1}..."
                            RunState.Running.Phase.POST_DELAY -> "Aguardando pos-delay..."
                        }
                        updateNotification(msg)
                    }
                    is RunState.Armed -> {
                        releaseWakeLock()
                        updateNotification("Aguardando gatilho de texto...")
                    }
                    is RunState.Completed -> {
                        releaseWakeLock()
                        updateNotification("Macro concluida")
                        toast("Macro concluida")
                    }
                    is RunState.Error -> {
                        releaseWakeLock()
                        val reason = when (state) {
                            is RunState.Error.ServiceLost -> "servico de acessibilidade desconectado"
                            is RunState.Error.TargetNotForeground -> "app alvo nao esta em primeiro plano (abra o app da macro)"
                            is RunState.Error.Timeout -> "timeout no passo ${state.stepIndex + 1}"
                            is RunState.Error.GestureFailed -> "falha no gesto: ${state.reason}"
                        }
                        updateNotification("Erro: $reason")
                        toast("Erro: $reason")
                    }
                    is RunState.Stopped -> {
                        releaseWakeLock()
                        updateNotification("Painel ativo")
                        toast("Macro parada")
                    }
                    RunState.Idle -> {
                        releaseWakeLock()
                        updateNotification("Painel ativo")
                    }
                    is RunState.Paused -> {
                        releaseWakeLock()
                        updateNotification("Pausado")
                    }
                }
            }
        }
    }

    private fun updatePlayIcon(state: RunState) {
        val icon = when (state) {
            is RunState.Running, is RunState.Armed -> android.R.drawable.ic_media_pause
            else -> android.R.drawable.ic_media_play
        }
        playStopButton?.setImageResource(icon)
    }

    private fun stopEverything() {
        runCatching { (application as App).container.engine.stop() }
        stopSelf()
    }

    private fun overlayParams(width: Int, height: Int): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            width,
            height,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val wl = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "breasyclick:run")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        if (!wl.isHeld) {
            wl.acquire(10 * 60 * 1000L)
        } else {
            runCatching { wl.release() }
            wl.acquire(10 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        val wl = wakeLock ?: return
        if (wl.isHeld) runCatching { wl.release() }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        ensureChannel()
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or pendingIntentImmutable()
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.overlay_stop), stopIntent)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Automação BR Easy Click",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
    }

    private fun pendingIntentImmutable(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private inner class MarkerTouchListener(
        private val marker: Marker,
        private val params: WindowManager.LayoutParams,
        private val sizePx: Int
    ) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchRawX = 0f
        private var touchRawY = 0f

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchRawX = event.rawX
                    touchRawY = event.rawY
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = (startX + (event.rawX - touchRawX).toInt()).coerceAtLeast(0)
                    params.y = (startY + (event.rawY - touchRawY).toInt()).coerceAtLeast(0)
                    marker.xPx = params.x
                    marker.yPx = params.y
                    runCatching { wm.updateViewLayout(v, params) }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val dm = resources.displayMetrics
                    val centerX = params.x + sizePx / 2
                    val centerY = params.y + sizePx / 2
                    val xPct = (centerX.toFloat() / dm.widthPixels.toFloat()).coerceIn(0f, 1f)
                    val yPct = (centerY.toFloat() / dm.heightPixels.toFloat()).coerceIn(0f, 1f)
                    Timber.i("Marker pos=(%d,%d) pct=(%.3f, %.3f)", centerX, centerY, xPct, yPct)
                    if (captureMode) {
                        CaptureBus.publish(CapturedPoint(xPct, yPct))
                        toast("Ponto capturado: %.3f, %.3f".format(xPct, yPct))
                    }
                    return true
                }
            }
            return false
        }
    }

    /**
     * Arrasta o painel quando o toque se move; dispara clique curto quando não move.
     */
    private inner class TapOrDragTouchListener(
        private val target: View,
        private val params: WindowManager.LayoutParams,
        private val onTap: () -> Unit
    ) : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchRawX = 0f
        private var touchRawY = 0f
        private var dragging = false

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchRawX = event.rawX
                    touchRawY = event.rawY
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchRawX
                    val dy = event.rawY - touchRawY
                    if (!dragging && abs(dx) + abs(dy) > dp(6)) dragging = true
                    if (dragging) {
                        params.x = (startX + dx.toInt())
                        params.y = (startY + dy.toInt())
                        runCatching { wm.updateViewLayout(target, params) }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging && event.actionMasked == MotionEvent.ACTION_UP) {
                        onTap()
                    }
                    return true
                }
            }
            return false
        }
    }

    companion object {
        const val CHANNEL_ID = "breasyclick_overlay"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.breasyclick.action.STOP_OVERLAY"
        const val ACTION_CAPTURE_POINT = "com.breasyclick.action.CAPTURE_POINT"

        fun start(context: Context) {
            val intent = Intent(context, OverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun startCapture(context: Context) {
            val intent = Intent(context, OverlayService::class.java).setAction(ACTION_CAPTURE_POINT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
