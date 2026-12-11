package com.breasyclick.overlay

import android.app.AlertDialog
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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.breasyclick.App
import com.breasyclick.R
import com.breasyclick.engine.RunState
import com.breasyclick.engine.StartResult
import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.Trigger
import com.breasyclick.service.BridgeRegistry
import java.util.UUID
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
    private var markersVisible: Boolean = true

    private data class Marker(
        val view: TextView,
        var xPx: Int,
        var yPx: Int,
        val pairEnd: Marker? = null,
        val isSwipeEnd: Boolean = false,
        var postDelayMs: Long = 400L,
        var durationMs: Long = 50L,
        var tapText: String? = null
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
        val addSwipe = view.findViewById<ImageButton>(R.id.btnAddSwipe)
        val captureText = view.findViewById<ImageButton>(R.id.btnCaptureText)
        val savedMacros = view.findViewById<ImageButton>(R.id.btnSavedMacros)
        val toggleVisibility = view.findViewById<ImageButton>(R.id.btnToggleVisibility)
        val saveMacro = view.findViewById<ImageButton>(R.id.btnSaveMacro)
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
        addSwipe.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { addSwipeAtCenter() }
        ))
        captureText.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { showCaptureTextDialog() }
        ))
        savedMacros.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { showSavedMacrosDialog() }
        ))
        toggleVisibility.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { toggleMarkersVisibility() }
        ))
        saveMacro.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { showSaveMacroDialog() }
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

        val macro = if (markers.isNotEmpty()) {
            buildMacroFromMarkers(container)
        } else {
            val selectedId = container.prefsStore.getSelectedMacroId()
            selectedId?.let { container.macroRepository.get(it) }
                ?: container.macroRepository.all().firstOrNull { it.enabled }
        }

        if (macro == null) {
            toast("Crie uma rotina no app ou adicione pontos (+) antes de iniciar.")
            return
        }
        if (!macro.enabled) {
            toast("A rotina selecionada está desativada.")
            return
        }

        when (val result = engine.startOrArm(macro)) {
            StartResult.Started -> toast(
                if (macro.startTrigger is Trigger.OnTextAppear) {
                    "Aguardando o texto aparecer..."
                } else {
                    "Rotina iniciada: ${macro.name}"
                }
            )
            is StartResult.LimitReached -> {
                val msg = if (result.canWatchReward) {
                    "Limite diário atingido. Assista um vídeo para ganhar +5 execuções."
                } else {
                    "Limite diário atingido."
                }
                toast(msg)
            }
            StartResult.ServiceNotReady -> toast("Ative o serviço de acessibilidade do BR Easy Click.")
            is StartResult.Invalid -> toast("Rotina inválida: ${result.reason}")
        }
    }

    private fun buildMacroFromMarkers(container: com.breasyclick.AppContainer): Macro {
        val w = container.screenMetrics.width().takeIf { it > 0 } ?: resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val h = container.screenMetrics.height().takeIf { it > 0 } ?: resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val pkg = BridgeRegistry.current?.foregroundPackage()?.takeIf { it.isNotBlank() } ?: packageName
        val steps = mutableListOf<Step>()
        var stepNum = 1
        for (marker in markers) {
            if (marker.isSwipeEnd) continue
            val textQueryVal = marker.tapText
            if (textQueryVal != null) {
                val q = com.breasyclick.model.TextQuery(textQueryVal)
                steps.add(
                    Step(
                        id = "marker_${stepNum++}",
                        condition = Condition.TextAppear(q),
                        action = Action.TapNode(q, pressMs = marker.durationMs.coerceAtLeast(50L)),
                        postDelayMs = marker.postDelayMs
                    )
                )
                continue
            }
            val centerX = marker.xPx + marker.view.width / 2f
            val centerY = marker.yPx + marker.view.height / 2f
            val end = marker.pairEnd
            val action = if (end != null) {
                val endX = end.xPx + end.view.width / 2f
                val endY = end.yPx + end.view.height / 2f
                Action.Swipe(
                    x1Pct = (centerX / w).coerceIn(0f, 1f),
                    y1Pct = (centerY / h).coerceIn(0f, 1f),
                    x2Pct = (endX / w).coerceIn(0f, 1f),
                    y2Pct = (endY / h).coerceIn(0f, 1f),
                    durationMs = marker.durationMs.coerceAtLeast(300L)
                )
            } else {
                Action.TapPoint(
                    xPct = (centerX / w).coerceIn(0f, 1f),
                    yPct = (centerY / h).coerceIn(0f, 1f),
                    pressMs = marker.durationMs.coerceAtLeast(50L)
                )
            }
            steps.add(
                Step(
                    id = "marker_${stepNum++}",
                    condition = Condition.None,
                    action = action,
                    postDelayMs = marker.postDelayMs
                )
            )
        }
        return Macro(
            id = "quick_${UUID.randomUUID()}",
            name = "Pontos rápidos (${markers.size})",
            targetPackage = pkg,
            steps = steps,
            repeat = RepeatPolicy.Once,
            startTrigger = Trigger.Manual
        )
    }

    private fun addSwipeAtCenter() {
        val dm = resources.displayMetrics
        val sizePx = dp(44)
        val x1 = (dm.widthPixels / 2 - sizePx / 2).coerceAtLeast(0)
        val y1 = (dm.heightPixels / 2 - sizePx / 2 + dp(60)).coerceAtLeast(0)
        val y2 = (dm.heightPixels / 2 - sizePx / 2 - dp(60)).coerceAtLeast(0)

        val stepLabel = (markers.count { !it.isSwipeEnd } + 1).toString()
        val endView = createMarkerView("${stepLabel}B")
        val endParams = overlayParams(sizePx, sizePx).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x1
            this.y = y2
        }
        val endMarker = Marker(endView, x1, y2, isSwipeEnd = true)
        endView.setOnTouchListener(MarkerTouchListener(endMarker, endParams, sizePx))
        wm.addView(endView, endParams)

        val startView = createMarkerView("${stepLabel}A")
        val startParams = overlayParams(sizePx, sizePx).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x1
            this.y = y1
        }
        val startMarker = Marker(startView, x1, y1, pairEnd = endMarker)
        startView.setOnTouchListener(MarkerTouchListener(startMarker, startParams, sizePx))
        wm.addView(startView, startParams)

        markers.add(startMarker)
        markers.add(endMarker)
        toast("Deslize ${stepLabel}A -> ${stepLabel}B adicionado. Arraste para ajustar.")
    }

    private fun createMarkerView(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(0xFFFFFFFF.toInt())
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.bg_marker)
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

    private fun toggleMarkersVisibility() {
        if (markers.isEmpty()) {
            toast("Nenhum ponto na tela.")
            return
        }
        markersVisible = !markersVisible
        val vis = if (markersVisible) View.VISIBLE else View.GONE
        markers.forEach { it.view.visibility = vis }
        toast(if (markersVisible) "Pontos visíveis" else "Pontos ocultos")
    }

    private fun showMarkerOptionsDialog(marker: Marker) {
        val target = if (marker.isSwipeEnd) markers.firstOrNull { it.pairEnd == marker } ?: marker else marker
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val delayInput = EditText(this).apply {
            hint = "Atraso após passo (ms)"
            setText(target.postDelayMs.toString())
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val durInput = EditText(this).apply {
            hint = if (target.pairEnd != null) "Duração do deslize (ms)" else "Duração do toque (ms)"
            setText((if (target.pairEnd != null) target.durationMs.coerceAtLeast(300L) else target.durationMs).toString())
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        layout.addView(delayInput)
        layout.addView(durInput)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Ponto ${target.view.text}")
            .setView(layout)
            .setPositiveButton("Salvar") { _, _ ->
                target.postDelayMs = delayInput.text.toString().toLongOrNull()?.coerceAtLeast(0L) ?: target.postDelayMs
                target.durationMs = durInput.text.toString().toLongOrNull()?.coerceAtLeast(50L) ?: target.durationMs
                toast("Tempo atualizado")
            }
            .setNeutralButton("Aplicar a todos") { _, _ ->
                val d = delayInput.text.toString().toLongOrNull()?.coerceAtLeast(0L) ?: target.postDelayMs
                val dur = durInput.text.toString().toLongOrNull()?.coerceAtLeast(50L) ?: target.durationMs
                markers.filter { !it.isSwipeEnd }.forEach {
                    it.postDelayMs = d
                    it.durationMs = dur
                }
                toast("Tempo aplicado a todos os pontos")
            }
            .setNegativeButton("Remover") { _, _ ->
                markers.remove(target)
                runCatching { wm.removeView(target.view) }
                target.pairEnd?.let { end ->
                    markers.remove(end)
                    runCatching { wm.removeView(end.view) }
                }
                renumberMarkers()
                toast("Ponto removido")
            }
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun showSavedMacrosDialog() {
        val container = (application as App).container
        val list = container.macroRepository.all()
        if (list.isEmpty()) {
            toast("Nenhuma rotina salva")
            return
        }
        val names = list.map { "${it.name} (${it.steps.size} ações)" }.toTypedArray()
        val dialog = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Executar rotina salva")
            .setItems(names) { _, which ->
                val macro = list[which]
                container.prefsStore.setSelectedMacroId(macro.id)
                container.engine.startOrArm(macro)
                toast(
                    if (macro.startTrigger is Trigger.OnTextAppear) {
                        "Aguardando texto: ${macro.name}"
                    } else {
                        "Executando: ${macro.name}"
                    }
                )
            }
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun showCaptureTextDialog() {
        val bridge = BridgeRegistry.current
        if (bridge == null || !BridgeRegistry.isConnected.value) {
            toast("Serviço de acessibilidade não conectado")
            return
        }
        val captured = bridge.captureScreenTexts()
        val input = EditText(this).apply {
            hint = "Digite ou escolha um texto da tela"
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(input)
        }
        val builder = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Capturar texto para clicar")
            .setView(layout)
            .setPositiveButton("Adicionar") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) {
                    toast("Informe um texto")
                } else {
                    addTextMarker(text)
                }
            }
            .setNegativeButton("Cancelar", null)
        if (captured.isNotEmpty()) {
            builder.setItems(captured.toTypedArray()) { _, which ->
                addTextMarker(captured[which])
            }
        } else {
            toast("Nenhum texto capturado; digite manualmente")
        }
        val dialog = builder.create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun addTextMarker(text: String) {
        val label = "T${markers.size + 1}: ${text.take(10)}"
        val markerView = createMarkerView(label)
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2 - 48
        val y = (dm.heightPixels / 2 - 48) + (markers.size * 24)
        val lp = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        val marker = Marker(view = markerView, xPx = x, yPx = y, tapText = text)
        markerView.setOnTouchListener(MarkerTouchListener(marker, lp, dp(44)))
        markers.add(marker)
        wm.addView(markerView, lp)
        toast("Texto adicionado: $text")
    }

    private fun showSaveMacroDialog() {
        if (markers.isEmpty()) {
            toast("Adicione pontos (+) ou deslize antes de salvar.")
            return
        }
        val container = (application as App).container
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val nameInput = EditText(this).apply {
            hint = "Nome da rotina"
            setText("Rotina ${container.macroRepository.all().size + 1}")
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
        }
        val group = RadioGroup(this)
        val rbManual = RadioButton(this).apply { text = "Manual (Play)"; setTextColor(0xFFFFFFFF.toInt()); id = View.generateViewId(); isChecked = true }
        val rbRepeat = RadioButton(this).apply { text = "Repetir contínuo"; setTextColor(0xFFFFFFFF.toInt()); id = View.generateViewId() }
        val rbText = RadioButton(this).apply { text = "Quando aparecer texto"; setTextColor(0xFFFFFFFF.toInt()); id = View.generateViewId() }
        group.addView(rbManual)
        group.addView(rbRepeat)
        group.addView(rbText)

        val textInput = EditText(this).apply {
            hint = "Texto gatilho (ex: Confirmar)"
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
            visibility = View.GONE
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            textInput.visibility = if (checkedId == rbText.id) View.VISIBLE else View.GONE
        }

        layout.addView(nameInput)
        layout.addView(group)
        layout.addView(textInput)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Salvar rotina")
            .setView(layout)
            .setPositiveButton("Salvar") { _, _ ->
                val base = buildMacroFromMarkers(container)
                val name = nameInput.text.toString().trim().ifEmpty { base.name }
                val trigger = if (group.checkedRadioButtonId == rbText.id) {
                    val q = textInput.text.toString().trim()
                    if (q.isEmpty()) Trigger.Manual else Trigger.OnTextAppear(com.breasyclick.model.TextQuery(value = q))
                } else Trigger.Manual
                val repeat = if (group.checkedRadioButtonId == rbRepeat.id) RepeatPolicy.Infinite else RepeatPolicy.Once
                val saved = base.copy(name = name, startTrigger = trigger, repeat = repeat)
                container.macroRepository.save(saved)
                container.prefsStore.setSelectedMacroId(saved.id)
                toast("Rotina salva: $name")
            }
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun observeEngineState() {
        val engine = (application as App).container.engine
        stateJob = serviceScope.launch {
            engine.state.collect { state ->
                updatePlayIcon(state)
                setMarkersTouchable(state !is RunState.Running)
                when (state) {
                    is RunState.Running -> {
                        acquireWakeLock()
                        val msg = when (state.phase) {
                            RunState.Running.Phase.WAITING_TARGET_FOREGROUND -> "Aguardando o aplicativo..."
                            RunState.Running.Phase.WAITING_CONDITION -> "Aguardando o texto..."
                            RunState.Running.Phase.EXECUTING_ACTION -> "Executando ação ${state.stepIndex + 1}..."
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
                        updateNotification("Rotina concluída")
                        toast("Rotina concluída")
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
                        toast("Rotina parada")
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

    private fun setMarkersTouchable(touchable: Boolean) {
        markers.forEach { marker ->
            val lp = marker.view.layoutParams as? WindowManager.LayoutParams ?: return@forEach
            val newFlags = if (touchable) {
                lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            if (lp.flags != newFlags) {
                lp.flags = newFlags
                runCatching { wm.updateViewLayout(marker.view, lp) }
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
                    val moved = abs(event.rawX - touchRawX) > 12f || abs(event.rawY - touchRawY) > 12f
                    val dm = resources.displayMetrics
                    val centerX = params.x + sizePx / 2
                    val centerY = params.y + sizePx / 2
                    val xPct = (centerX.toFloat() / dm.widthPixels.toFloat()).coerceIn(0f, 1f)
                    val yPct = (centerY.toFloat() / dm.heightPixels.toFloat()).coerceIn(0f, 1f)
                    Timber.i("Marker pos=(%d,%d) pct=(%.3f, %.3f)", centerX, centerY, xPct, yPct)
                    if (captureMode) {
                        CaptureBus.publish(
                            CapturedPoint(
                                xPct = xPct,
                                yPct = yPct,
                                packageName = BridgeRegistry.current?.foregroundPackage()
                            )
                        )
                        toast("Ponto capturado: %.3f, %.3f".format(xPct, yPct))
                    } else if (!moved) {
                        showMarkerOptionsDialog(marker)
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
