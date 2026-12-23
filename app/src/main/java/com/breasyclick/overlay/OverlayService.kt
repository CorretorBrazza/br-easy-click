package com.breasyclick.overlay

import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.breasyclick.App
import com.breasyclick.R
import com.breasyclick.data.Draft
import com.breasyclick.data.SaveResult
import com.breasyclick.engine.RunState
import com.breasyclick.engine.StartResult
import com.breasyclick.model.Action
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import com.breasyclick.model.Trigger
import com.breasyclick.service.BridgeRegistry
import com.breasyclick.util.Apps
import com.breasyclick.util.MacroValidator
import com.breasyclick.util.StepDescriber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.Locale
import kotlinx.coroutines.launch
import timber.log.Timber
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private var panelView: View? = null
    private var playStopButton: ImageButton? = null
    private var panelTitle: TextView? = null
    private var playStopLabel: TextView? = null

    /** Marcadores de tela: cada um aponta para um Step do rascunho compartilhado. */
    private val markers = mutableListOf<Marker>()
    private var wakeLock: PowerManager.WakeLock? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var draftJob: Job? = null

    private var markersVisible: Boolean = true
    private var draggingStepId: String? = null
    private var syncingMarkers: Boolean = false
    private var running: Boolean = false
    private var capturing: Boolean = false

    /** Camada transparente de "toque para marcar" (estilo autoclicker). */
    private var captureView: View? = null
    private var captureBar: View? = null
    private var captureHint: TextView? = null
    private var captureNavigateButton: Button? = null
    private var captureTargetStepId: String? = null
    private var captureNavigating: Boolean = false
    private val captureAddedStepIds = mutableListOf<String>()

    private val container get() = (application as App).container

    private class Marker(
        val stepId: String,
        val view: TextView,
        var xPx: Int,
        var yPx: Int,
        var aligned: Boolean = false,
        val isSwipeEnd: Boolean = false,
        var pairEnd: Marker? = null,
        var pairStart: Marker? = null
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Precisa ser chamado logo após o startForegroundService(), mesmo que a
        // permissão de sobreposição tenha sido revogada (evita crash do sistema).
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildNotification("Painel ativo"),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
        )
        if (!Settings.canDrawOverlays(this)) {
            Timber.w("Overlay sem permissão; encerrando serviço")
            stopSelf()
            return
        }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        showPanel()
        observeEngineState()
        observeDraft()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopEverything()
            ACTION_TAP_CAPTURE -> startTapCaptureMode(intent.getStringExtra(EXTRA_STEP_ID))
            ACTION_CAPTURE_POINT -> startTapCaptureMode(null)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stateJob?.cancel()
        draftJob?.cancel()
        serviceScope.cancel()
        captureView?.let { runCatching { wm.removeView(it) } }
        captureView = null
        captureBar?.let { runCatching { wm.removeView(it) } }
        captureBar = null
        removeAllMarkers()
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
            onTap = { startTapCaptureMode(null) }
        ))
        addSwipe.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { addSwipeStep() }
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

        val panelBody = view.findViewById<View>(R.id.panelBody)
        val floatingBubble = view.findViewById<View>(R.id.floatingBubble)
        val dragHeader = view.findViewById<View>(R.id.dragHeader)
        val btnMinimize = view.findViewById<View>(R.id.btnMinimize)
        val titleView = view.findViewById<TextView>(R.id.txtPanelTitle)

        // Permite arrastar o painel de QUALQUER área (barra, fundo, alça ou botões)
        val rootDrag = TapOrDragTouchListener(target = view, params = params, onTap = {})
        view.setOnTouchListener(rootDrag)
        panelBody.setOnTouchListener(rootDrag)
        dragHeader.setOnTouchListener(rootDrag)

        titleView.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = { showSpeedDialog() }
        ))
        btnMinimize.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = {
                panelBody.visibility = View.GONE
                floatingBubble.visibility = View.VISIBLE
                runCatching { wm.updateViewLayout(view, params) }
            }
        ))
        floatingBubble.setOnTouchListener(TapOrDragTouchListener(
            target = view,
            params = params,
            onTap = {
                floatingBubble.visibility = View.GONE
                panelBody.visibility = View.VISIBLE
                runCatching { wm.updateViewLayout(view, params) }
            }
        ))

        panelView = view
        playStopButton = playStop
        playStopLabel = view.findViewById(R.id.txtPlayStopLabel)
        panelTitle = titleView
        wm.addView(view, params)

        updatePanelTitle()
        syncMarkers()
    }

    // ---------------------------------------------------------------- rascunho

    private fun observeDraft() {
        draftJob = serviceScope.launch {
            container.draftStore.state.collect {
                syncMarkers()
                updatePanelTitle()
            }
        }
    }

    private fun updatePanelTitle() {
        val title = panelTitle ?: return
        val draft = container.draftStore.draft()
        val speed = formatInterval(draft?.intervalMs ?: com.breasyclick.model.Macro.DEFAULT_INTERVAL_MS)
        title.text = when {
            draft == null -> "⋮⋮ Toque em + • $speed"
            draft.name.isBlank() ->
                "⋮⋮ ${com.breasyclick.util.StepTree.flattenSteps(draft.steps).size} ação(ões) • $speed"
            else ->
                "⋮⋮ ${draft.name} • ${com.breasyclick.util.StepTree.flattenSteps(draft.steps).size} • $speed"
        }
    }

    private fun formatInterval(ms: Long): String =
        if (ms % 1000L == 0L) {
            "${ms / 1000} s"
        } else {
            String.format(Locale("pt", "BR"), "%.1f s", ms / 1000.0)
        }

    /** Toque no título do painel para escolher a velocidade (tempo entre toques). */
    private fun showSpeedDialog() {
        val draft = container.draftStore.draft() ?: run {
            toast("Adicione um ponto primeiro.")
            return
        }
        val presets = listOf(300L, 500L, 700L, 1000L, 1500L, 2000L, 3000L, 5000L)
        val labels = presets.map { ms ->
            val mark = if (draft.intervalMs == ms) "✓ " else ""
            "$mark${formatInterval(ms)} entre toques"
        }.toTypedArray()
        val dialog = overlayDialogBuilder()
            .setTitle("Velocidade da rotina")
            .setItems(labels) { _, which ->
                container.draftStore.setInterval(presets[which])
                updatePanelTitle()
                toast("Intervalo: ${formatInterval(presets[which])}")
            }
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun ensureDraft(): Draft {
        container.draftStore.draft()?.let { return it }
        val pkg = currentForegroundPackage().orEmpty()
        val defaultName = if (pkg.isNotBlank()) {
            "Rotina ${Apps.label(packageManager, pkg)}"
        } else {
            "Rotina ${container.macroRepository.all().size + 1}"
        }
        container.draftStore.startNew(targetPackage = pkg, name = defaultName)
        return container.draftStore.draft()!!
    }

    private fun currentForegroundPackage(): String? =
        BridgeRegistry.current?.foregroundPackage()
            ?.takeIf { it.isNotBlank() && it != packageName }

    // ------------------------------------------------------------------ ações

    // ------------------------------------------------- captura por toque (autoclicker)

    /**
     * Abre uma camada transparente: cada toque vira um ponto exatamente onde o
     * dedo encostou — sem arrastar marcador. Se [stepId] for informado, apenas
     * reposiciona aquele passo e fecha.
     *
     * A barra de comandos é uma janela separada: "Navegar" libera os toques
     * para você trocar de tela no app alvo e depois voltar a marcar.
     */
    private fun startTapCaptureMode(stepId: String?) {
        if (captureView != null || captureBar != null) return
        if (!Settings.canDrawOverlays(this)) {
            toast("Conceda a permissão de sobreposição.")
            return
        }
        captureTargetStepId = stepId
        captureAddedStepIds.clear()
        captureNavigating = false
        capturing = true
        applyMarkersVisibility()

        addCaptureTouchLayer()
        addCaptureBar()
    }

    /** Camada transparente de tela cheia que transforma cada toque em um ponto. */
    private fun addCaptureTouchLayer() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(0x14000000)
            isClickable = true
        }
        var downX = 0f
        var downY = 0f
        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (abs(event.rawX - downX) < dp(16) && abs(event.rawY - downY) < dp(16)) {
                        onCaptureTap(event.rawX, event.rawY)
                    }
                    true
                }
                else -> true
            }
        }
        val params = overlayParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT
        ).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        captureView = root
        wm.addView(root, params)
    }

    private fun addCaptureBar() {
        val hint = TextView(this).apply {
            text = captureHintText()
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
        }
        captureHint = hint

        val navigateBtn = Button(this).apply {
            text = if (captureNavigating) "Continuar" else "Navegar"
            isAllCaps = false
            textSize = 13f
            setOnClickListener { toggleCaptureNavigation() }
        }
        captureNavigateButton = navigateBtn

        val cancelBtn = Button(this).apply {
            text = "Cancelar"
            isAllCaps = false
            textSize = 13f
            setOnClickListener { cancelTapCaptureMode() }
        }
        val doneBtn = Button(this).apply {
            text = "Concluir"
            isAllCaps = false
            textSize = 13f
            setOnClickListener { finishTapCaptureMode() }
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xEE111111.toInt())
            // Espaço extra no topo para a barra não ficar embaixo do status bar/cutout.
            setPadding(dp(10), dp(40), dp(10), dp(8))
            isClickable = true
        }
        bar.addView(hint, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(navigateBtn)
        bar.addView(cancelBtn)
        bar.addView(doneBtn)

        val params = overlayParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        captureBar = bar
        wm.addView(bar, params)
    }

    private fun captureHintText(): String = when {
        captureTargetStepId != null -> "Toque no novo local do ponto"
        captureNavigating -> "Toques liberados: navegue no app e toque em Continuar"
        captureAddedStepIds.isEmpty() -> "Toque na tela para marcar cada clique"
        else -> "${captureAddedStepIds.size} ponto(s) marcado(s)"
    }

    /**
     * Libera/retoma os toques. Ao liberar, a camada de captura sai da frente
     * (a barra continua visível para voltar). Ao retomar, a camada volta e os
     * pontos já marcados são redesenhados.
     */
    private fun toggleCaptureNavigation() {
        captureNavigating = !captureNavigating
        captureView?.let { runCatching { wm.removeView(it) } }
        captureView = null

        if (captureNavigating) {
            captureHint?.text = captureHintText()
            captureNavigateButton?.text = "Continuar"
            return
        }

        captureBar?.let { bar ->
            runCatching { wm.removeView(bar) }
            addCaptureTouchLayer()
            wm.addView(bar, bar.layoutParams)
        } ?: addCaptureTouchLayer()

        captureAddedStepIds.forEachIndexed { index, id ->
            val step = container.draftStore.draft()?.steps?.firstOrNull { it.id == id }
            val tap = step?.action as? Action.TapPoint ?: return@forEachIndexed
            addCaptureDot(tap.xPct * screenWidth(), tap.yPct * screenHeight(), index + 1)
        }
        captureHint?.text = captureHintText()
        captureNavigateButton?.text = "Navegar"
    }

    private fun onCaptureTap(rawX: Float, rawY: Float) {
        val w = screenWidth().coerceAtLeast(1)
        val h = screenHeight().coerceAtLeast(1)
        val xPct = (rawX / w).coerceIn(0f, 1f)
        val yPct = (rawY / h).coerceIn(0f, 1f)

        val target = captureTargetStepId
        if (target != null) {
            container.draftStore.updateTap(target, xPct, yPct)
            finishTapCaptureMode()
            return
        }

        val draft = ensureDraft()
        val next = draft.steps.count { it.action is Action.TapPoint } + 1
        val step = Step(
            name = "Toque $next",
            action = Action.TapPoint(xPct = xPct, yPct = yPct)
        )
        container.draftStore.add(step)
        captureAddedStepIds.add(step.id)
        addCaptureDot(rawX, rawY, next)
        captureHint?.text = captureHintText()
    }

    private fun addCaptureDot(rawX: Float, rawY: Float, number: Int) {
        val root = captureView as? FrameLayout ?: return
        val size = dp(36)
        val dot = TextView(this).apply {
            text = number.toString()
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundResource(R.drawable.bg_marker)
        }
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        val lp = FrameLayout.LayoutParams(size, size).apply {
            leftMargin = (rawX - loc[0] - size / 2f).roundToInt()
            topMargin = (rawY - loc[1] - size / 2f).roundToInt()
        }
        root.addView(dot, lp)
    }

    private fun finishTapCaptureMode() {
        val count = captureAddedStepIds.size
        val repositioned = captureTargetStepId != null
        removeCaptureViews()
        toast(
            when {
                repositioned -> "Ponto atualizado."
                count > 0 -> "$count ponto(s) adicionado(s). Volte ao BR Easy Click para salvar."
                else -> "Nenhum ponto marcado."
            }
        )
        captureAddedStepIds.clear()
        syncMarkers()
        updatePanelTitle()
    }

    private fun cancelTapCaptureMode() {
        val added = captureAddedStepIds.toList()
        removeCaptureViews()
        captureAddedStepIds.clear()
        added.forEach { container.draftStore.remove(it) }
        syncMarkers()
        toast("Captura cancelada")
    }

    private fun removeCaptureViews() {
        captureView?.let { runCatching { wm.removeView(it) } }
        captureView = null
        captureBar?.let { runCatching { wm.removeView(it) } }
        captureBar = null
        captureHint = null
        captureNavigateButton = null
        captureTargetStepId = null
        captureNavigating = false
        capturing = false
        applyMarkersVisibility()
    }

    private fun addSwipeStep() {
        val draft = ensureDraft()
        val swipes = draft.steps.count { it.action is Action.Swipe }
        val offset = (swipes % 4) * 0.03f
        container.draftStore.add(
            Step(
                name = "Deslizar para cima ${swipes + 1}",
                action = Action.Swipe(
                    x1Pct = 0.5f,
                    y1Pct = (0.68f - offset).coerceIn(0.15f, 0.9f),
                    x2Pct = 0.5f,
                    y2Pct = (0.32f - offset).coerceIn(0.1f, 0.85f),
                    durationMs = 400
                )
            )
        )
        toast("Deslize adicionado. Arraste os marcadores A e B para ajustar.")
    }

    private fun addTextStep(text: String) {
        ensureDraft()
        container.draftStore.add(
            Step(
                name = "Tocar em \"$text\"",
                action = Action.TapNode(TextQuery(text))
            )
        )
        toast("Ação de texto adicionada. Veja no app.")
    }

    private fun togglePlayStop() {
        val engine = container.engine
        val state = engine.state.value
        if (state is RunState.Running || state is RunState.Armed) {
            engine.stop()
            toast("Automação parada")
            return
        }

        val draft = container.draftStore.draft()
        val macro = if (draft != null && draft.steps.isNotEmpty()) {
            if (draft.name.isBlank()) container.draftStore.setName("Rotina rápida")
            if (draft.targetPackage.isBlank()) {
                currentForegroundPackage()?.let { container.draftStore.setTarget(it) }
            }
            container.draftStore.draft()?.toMacro(currentForegroundPackage()) ?: run {
                toast("Escolha o aplicativo da rotina no app.")
                return
            }
        } else {
            selectedSavedMacro()
        }

        if (macro == null) {
            toast("Crie uma rotina no app ou adicione pontos (+) antes de iniciar.")
            return
        }
        if (!macro.enabled) {
            toast("A rotina selecionada está desativada.")
            return
        }
        startMacro(macro)
    }

    private fun selectedSavedMacro(): Macro? {
        val selectedId = container.prefsStore.getSelectedMacroId()
        return selectedId?.let { container.macroRepository.get(it) }
            ?: container.macroRepository.all().firstOrNull { it.enabled }
    }

    private fun startMacro(macro: Macro) {
        when (val result = container.engine.startOrArm(macro)) {
            StartResult.Started -> toast(
                if (macro.startTrigger is Trigger.OnTextAppear) {
                    "Aguardando o texto aparecer..."
                } else {
                    "Rotina iniciada: ${macro.name}"
                }
            )
            is StartResult.LimitReached -> {
                val msg = if (result.canWatchReward) {
                    "Limite diário atingido. Abra o BR Easy Click e assista a um vídeo para ganhar +5 execuções."
                } else {
                    "Limite diário atingido. Tente novamente amanhã."
                }
                toast(msg)
            }
            StartResult.ServiceNotReady -> toast("Ative o serviço de acessibilidade do BR Easy Click.")
            is StartResult.Invalid -> toast("Rotina inválida: ${result.reason}")
        }
    }

    // --------------------------------------------------------------- marcadores

    private fun syncMarkers() {
        if (syncingMarkers) return
        syncingMarkers = true
        try {
            val steps = container.draftStore.draft()?.steps.orEmpty()

            val groups = markers.groupBy { it.stepId }
            for ((stepId, group) in groups) {
                val step = steps.firstOrNull { it.id == stepId }
                val isSwipeGroup = group.any { it.isSwipeEnd } || group.any { it.pairEnd != null }
                val wantsSwipe = step?.action is Action.Swipe
                if (step == null || wantsSwipe != isSwipeGroup) {
                    removeMarkers(group)
                }
            }

            steps.forEachIndexed { index, step ->
                val label = (index + 1).toString()
                when (val action = step.action) {
                    is Action.TapPoint -> {
                        val existing = markers.firstOrNull { it.stepId == step.id && !it.isSwipeEnd }
                        if (existing == null) {
                            markers.add(createMarker(step.id, label, action.xPct, action.yPct, isSwipeEnd = false))
                        } else {
                            existing.view.text = label
                            if (draggingStepId != step.id) moveMarker(existing, action.xPct, action.yPct)
                        }
                    }

                    is Action.Swipe -> {
                        val start = markers.firstOrNull { it.stepId == step.id && !it.isSwipeEnd }
                        val end = markers.firstOrNull { it.stepId == step.id && it.isSwipeEnd }
                        if (start == null || end == null) {
                            removeMarkers(markers.filter { it.stepId == step.id })
                            addSwipeMarkers(step.id, action, label)
                        } else {
                            start.view.text = "${label}A"
                            end.view.text = "${label}B"
                            if (draggingStepId != step.id) {
                                moveMarker(start, action.x1Pct, action.y1Pct)
                                moveMarker(end, action.x2Pct, action.y2Pct)
                            }
                        }
                    }

                    else -> Unit
                }
            }

            applyMarkersVisibility()
        } finally {
            syncingMarkers = false
        }
    }

    private fun addSwipeMarkers(stepId: String, action: Action.Swipe, label: String) {
        val start = createMarker(stepId, "${label}A", action.x1Pct, action.y1Pct, isSwipeEnd = false)
        val end = createMarker(stepId, "${label}B", action.x2Pct, action.y2Pct, isSwipeEnd = true)
        start.pairEnd = end
        end.pairStart = start
        markers.add(start)
        markers.add(end)
    }

    private fun createMarker(
        stepId: String,
        label: String,
        xPct: Float,
        yPct: Float,
        isSwipeEnd: Boolean
    ): Marker {
        val sizePx = dp(44)
        val view = createMarkerView(label)
        val centerX = xPct * screenWidth()
        val centerY = yPct * screenHeight()
        val x = (centerX - sizePx / 2f).roundToInt()
        val y = (centerY - sizePx / 2f).roundToInt()
        val params = overlayParams(sizePx, sizePx).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        val marker = Marker(
            stepId = stepId,
            view = view,
            xPx = x,
            yPx = y,
            isSwipeEnd = isSwipeEnd
        )
        view.setOnTouchListener(MarkerTouchListener(marker, params))
        view.visibility = if (markersVisible && !running && !capturing) View.VISIBLE else View.GONE
        wm.addView(view, params)
        alignMarkerToScreen(marker, params, centerX, centerY, sizePx)
        return marker
    }

    /**
     * O sistema pode deslocar a janela do overlay por causa das barras/cutout.
     * Medimos onde o marcador realmente apareceu e corrigimos para o centro
     * ficar exatamente sobre a coordenada de tela desejada.
     */
    private fun alignMarkerToScreen(
        marker: Marker,
        params: WindowManager.LayoutParams,
        centerX: Float,
        centerY: Float,
        sizePx: Int
    ) {
        marker.view.post {
            if (marker.aligned) return@post
            val loc = IntArray(2)
            marker.view.getLocationOnScreen(loc)
            val dx = (centerX - (loc[0] + sizePx / 2f)).roundToInt()
            val dy = (centerY - (loc[1] + sizePx / 2f)).roundToInt()
            if (dx != 0 || dy != 0) {
                params.x += dx
                params.y += dy
                marker.xPx = params.x
                marker.yPx = params.y
                runCatching { wm.updateViewLayout(marker.view, params) }
            }
            marker.aligned = true
        }
    }

    private fun moveMarker(marker: Marker, xPct: Float, yPct: Float) {
        val params = marker.view.layoutParams as? WindowManager.LayoutParams ?: return
        val sizePx = dp(44)
        val centerX = xPct * screenWidth()
        val centerY = yPct * screenHeight()
        val x = (centerX - sizePx / 2f).roundToInt()
        val y = (centerY - sizePx / 2f).roundToInt()
        if (params.x == x && params.y == y) return
        params.x = x
        params.y = y
        marker.xPx = x
        marker.yPx = y
        runCatching { wm.updateViewLayout(marker.view, params) }
        marker.aligned = false
        alignMarkerToScreen(marker, params, centerX, centerY, sizePx)
    }

    private fun removeMarkers(list: List<Marker>) {
        list.forEach { runCatching { wm.removeView(it.view) } }
        markers.removeAll(list)
    }

    private fun removeAllMarkers() {
        markers.forEach { runCatching { wm.removeView(it.view) } }
        markers.clear()
    }

    private fun toggleMarkersVisibility() {
        if (markers.isEmpty()) {
            toast("Nenhum ponto na tela.")
            return
        }
        markersVisible = !markersVisible
        syncMarkers()
        toast(if (markersVisible) "Pontos visíveis" else "Pontos ocultos")
    }

    private fun createMarkerView(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(0xFFFFFFFF.toInt())
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.bg_marker)
    }

    private fun screenWidth(): Int =
        container.screenMetrics.width().takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels.coerceAtLeast(1)

    private fun screenHeight(): Int =
        container.screenMetrics.height().takeIf { it > 0 }
            ?: resources.displayMetrics.heightPixels.coerceAtLeast(1)

    private fun overlayDialogBuilder(): AlertDialog.Builder =
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun overlayLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(0xFFD1D5DB.toInt())
        textSize = 13f
        setPadding(0, dp(10), 0, dp(4))
    }

    private fun overlayInput(hint: String, initial: String): EditText = EditText(this).apply {
        this.hint = hint
        setText(initial)
        setTextColor(0xFFFFFFFF.toInt())
        setHintTextColor(0xFF9CA3AF.toInt())
        textSize = 15f
        setBackgroundResource(R.drawable.bg_overlay_input)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun showMarkerOptionsDialog(marker: Marker) {
        val draft = container.draftStore.draft() ?: return
        val step = draft.steps.firstOrNull { it.id == marker.stepId } ?: return
        val action = step.action
        val isSwipe = action is Action.Swipe
        val currentDelay = draft.intervalMs
        val currentDuration = when (action) {
            is Action.TapPoint -> action.pressMs
            is Action.Swipe -> action.durationMs.coerceAtLeast(300L)
            else -> 50L
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val note = TextView(this).apply {
            text = "Tempo entre toques (vale para toda a rotina). Abaixo de 300 ms alguns apps ignoram."
            setTextColor(0xFFD1D5DB.toInt())
            textSize = 13f
        }
        val delayInput = overlayInput("Ex.: 700", currentDelay.toString()).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val presets = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(4))
        }
        listOf(300L to "0,3s", 500L to "0,5s", 1000L to "1s", 2000L to "2s").forEach { (ms, label) ->
            presets.addView(
                Button(this).apply {
                    text = label
                    isAllCaps = false
                    textSize = 12.5f
                    setTextColor(0xFFFFFFFF.toInt())
                    setBackgroundResource(R.drawable.bg_overlay_input)
                    setOnClickListener { delayInput.setText(ms.toString()) }
                },
                LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    marginEnd = dp(4)
                }
            )
        }
        val durInput = overlayInput(
            if (isSwipe) "Ex.: 400" else "Ex.: 50",
            currentDuration.toString()
        ).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        layout.addView(note)
        layout.addView(overlayLabel("Intervalo entre toques (ms)"))
        layout.addView(delayInput)
        layout.addView(presets)
        layout.addView(overlayLabel(if (isSwipe) "Duração do deslize (ms)" else "Duração do toque (ms)"))
        layout.addView(durInput)

        val dialog = overlayDialogBuilder()
            .setTitle("Opções do ponto ${marker.view.text}")
            .setView(android.widget.ScrollView(this).apply { addView(layout) })
            .setPositiveButton("Salvar") { _, _ ->
                val delay = delayInput.text.toString().toLongOrNull() ?: currentDelay
                val duration = durInput.text.toString().toLongOrNull()?.coerceAtLeast(50L) ?: currentDuration
                container.draftStore.setInterval(delay)
                container.draftStore.update(step.id) { s ->
                    s.copy(
                        postDelayMs = null,
                        action = when (val a = s.action) {
                            is Action.TapPoint -> a.copy(pressMs = duration)
                            is Action.Swipe -> a.copy(durationMs = duration.coerceAtLeast(300L))
                            else -> a
                        }
                    )
                }
                updatePanelTitle()
                toast("Tempo atualizado")
            }
            .setNegativeButton("Remover") { _, _ ->
                container.draftStore.remove(step.id)
                toast("Ponto removido")
            }
            .setNeutralButton("Fechar", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    // ------------------------------------------------------------- diálogos app

    private fun showSavedMacrosDialog() {
        val list = container.macroRepository.all()
        if (list.isEmpty()) {
            toast("Nenhuma rotina salva")
            return
        }
        val names = list.map {
            "${it.name} (${com.breasyclick.util.StepTree.flattenSteps(it.steps).size} ações)"
        }.toTypedArray()
        val dialog = overlayDialogBuilder()
            .setTitle("Executar rotina salva")
            .setItems(names) { _, which ->
                val macro = list[which]
                container.prefsStore.setSelectedMacroId(macro.id)
                startMacro(macro)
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
        val input = overlayInput("Digite ou toque em um texto abaixo", "")
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(overlayLabel("Texto para tocar"))
            addView(input)
        }
        lateinit var dialog: AlertDialog
        if (captured.isNotEmpty()) {
            layout.addView(overlayLabel("Textos encontrados na tela (${captured.size})"))
            captured.take(25).forEach { itemText ->
                val row = TextView(this).apply {
                    text = itemText
                    textSize = 14f
                    setTextColor(0xFFF9FAFB.toInt())
                    setBackgroundResource(R.drawable.bg_overlay_input)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setOnClickListener {
                        dialog.dismiss()
                        addTextStep(itemText)
                    }
                }
                layout.addView(
                    row,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6) }
                )
            }
        } else {
            layout.addView(overlayLabel("Nenhum texto encontrado agora; digite manualmente acima."))
        }
        dialog = overlayDialogBuilder()
            .setTitle("Capturar texto para tocar")
            .setView(android.widget.ScrollView(this).apply { addView(layout) })
            .setPositiveButton("Adicionar") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) {
                    toast("Informe um texto")
                } else {
                    addTextStep(text)
                }
            }
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun showSaveMacroDialog() {
        val draft = ensureDraft()
        if (draft.steps.isEmpty()) {
            toast("Adicione pontos (+) ou deslize antes de salvar.")
            return
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val defaultName = draft.name.ifBlank { "Rotina ${container.macroRepository.all().size + 1}" }
        val nameInput = overlayInput("Nome da rotina", defaultName)
        val group = RadioGroup(this)
        val rbManual = RadioButton(this).apply { text = "Manual (ao apertar Iniciar)"; setTextColor(0xFFFFFFFF.toInt()); id = View.generateViewId() }
        val rbText = RadioButton(this).apply { text = "Quando aparecer um texto"; setTextColor(0xFFFFFFFF.toInt()); id = View.generateViewId() }
        group.addView(rbManual)
        group.addView(rbText)

        var repeatPolicy = draft.repeat
        val repeatButton = Button(this).apply {
            text = "Repetição: ${StepDescriber.repeatLabel(repeatPolicy)}"
            setTextColor(0xFFFFFFFF.toInt())
            isAllCaps = false
            setBackgroundResource(R.drawable.bg_overlay_input)
            setOnClickListener {
                showRepeatPicker(repeatPolicy) { picked ->
                    repeatPolicy = picked
                    text = "Repetição: ${StepDescriber.repeatLabel(picked)}"
                }
            }
        }

        val textInput = overlayInput("Texto gatilho (ex.: Confirmar)", "")

        val trigger = draft.startTrigger
        when {
            trigger is Trigger.OnTextAppear -> rbText.isChecked = true
            else -> rbManual.isChecked = true
        }
        if (trigger is Trigger.OnTextAppear) textInput.setText(trigger.query.value)
        textInput.visibility = if (rbText.isChecked) View.VISIBLE else View.GONE
        group.setOnCheckedChangeListener { _, checkedId ->
            textInput.visibility = if (checkedId == rbText.id) View.VISIBLE else View.GONE
        }

        layout.addView(overlayLabel("Nome da rotina"))
        layout.addView(nameInput)
        layout.addView(overlayLabel("Quando começar"))
        layout.addView(group)
        layout.addView(textInput)
        layout.addView(overlayLabel("Repetição"))
        layout.addView(repeatButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))

        val dialog = overlayDialogBuilder()
            .setTitle("Salvar rotina")
            .setView(android.widget.ScrollView(this).apply { addView(layout) })
            .setPositiveButton("Salvar", null)
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameInput.text.toString().trim().ifEmpty { defaultName }
                val newTrigger = if (group.checkedRadioButtonId == rbText.id) {
                    val q = textInput.text.toString().trim()
                    if (q.isEmpty()) Trigger.Manual else Trigger.OnTextAppear(TextQuery(q))
                } else {
                    Trigger.Manual
                }

                container.draftStore.setName(name)
                container.draftStore.setTrigger(newTrigger)
                container.draftStore.setRepeat(repeatPolicy)

                when (val result = container.draftStore.save()) {
                    SaveResult.Ok -> {
                        toast("Rotina salva: $name")
                        dialog.dismiss()
                    }
                    is SaveResult.WarnButSaved -> {
                        toast("Salva com aviso: ${result.warning}")
                        dialog.dismiss()
                    }
                    is SaveResult.LimitReached -> toast("Limite de rotinas atingido (${result.max}).")
                    is SaveResult.Invalid -> toast("Não foi possível salvar: ${result.reason}")
                }
            }
        }
        dialog.show()
    }

    /** Escolha da repetição no painel flutuante (os diálogos viram overlay). */
    private fun showRepeatPicker(current: RepeatPolicy, onPicked: (RepeatPolicy) -> Unit) {
        val options = arrayOf("Uma vez", "Várias vezes...", "Por um tempo...", "Repetir até parar")
        val dialog = overlayDialogBuilder()
            .setTitle("Repetição da rotina")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> onPicked(RepeatPolicy.Once)
                    1 -> {
                        val initial = (current as? RepeatPolicy.N)?.count?.toLong() ?: 5L
                        promptOverlayNumber("Quantas vezes repetir?", "Ex.: 10", initial) { value ->
                            onPicked(RepeatPolicy.N(value.coerceAtMost(10_000L).toInt()))
                        }
                    }
                    2 -> {
                        val initial = ((current as? RepeatPolicy.ForDuration)?.ms ?: 60_000L) / 1000L
                        promptOverlayNumber(
                            "Tempo total (segundos)",
                            "Ex.: 300 = 5 minutos",
                            initial.coerceAtLeast(1L)
                        ) { value ->
                            val ms = (value * 1000L).coerceIn(
                                MacroValidator.MIN_DURATION_MS,
                                MacroValidator.MAX_DURATION_MS
                            )
                            onPicked(RepeatPolicy.ForDuration(ms))
                        }
                    }
                    else -> onPicked(RepeatPolicy.Infinite)
                }
            }
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    private fun promptOverlayNumber(
        title: String,
        hint: String,
        initial: Long,
        onOk: (Long) -> Unit
    ) {
        val input = overlayInput(hint, initial.toString()).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
            addView(input)
        }
        val dialog = overlayDialogBuilder()
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString().trim().toLongOrNull()
                if (value == null || value <= 0L) {
                    input.error = "Digite um número maior que zero"
                    return@setOnClickListener
                }
                dialog.dismiss()
                onOk(value)
            }
        }
        dialog.show()
    }

    // ---------------------------------------------------------------- engine UI

    private fun observeEngineState() {
        val engine = container.engine
        stateJob = serviceScope.launch {
            engine.state.collect { state ->
                updatePlayIcon(state)
                running = state is RunState.Running
                applyMarkersVisibility()
                when (state) {
                    is RunState.Running -> {
                        acquireWakeLock()
                        val msg = when (state.phase) {
                            RunState.Running.Phase.WAITING_TARGET_FOREGROUND -> "Aguardando o aplicativo..."
                            RunState.Running.Phase.WAITING_CONDITION -> "Aguardando condição: ${state.stepLabel.ifBlank { "ação ${state.stepIndex + 1}" }}"
                            RunState.Running.Phase.EXECUTING_ACTION -> "Executando ${state.stepLabel.ifBlank { "ação ${state.stepIndex + 1}" }}..."
                            RunState.Running.Phase.POST_DELAY -> "Pausa após: ${state.stepLabel.ifBlank { "ação ${state.stepIndex + 1}" }}"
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
                            is RunState.Error.Timeout ->
                                "tempo esgotado em ${state.stepLabel.ifBlank { "passo ${state.stepIndex + 1}" }}"
                            is RunState.Error.GestureFailed ->
                                "falha em ${state.stepLabel.ifBlank { "passo ${state.stepIndex + 1}" }}: ${state.reason}"
                            is RunState.Error.AccessibilityLost -> "serviço de acessibilidade perdido"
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

    /**
     * Esconde os marcadores enquanto a rotina roda: eles ficam exatamente sobre
     * os pontos de clique e, se continuarem tocáveis, "engolem" o toque injetado.
     */
    private fun applyMarkersVisibility() {
        val visible = markersVisible && !running && !capturing
        markers.forEach { marker ->
            marker.view.visibility = if (visible) View.VISIBLE else View.GONE
            val lp = marker.view.layoutParams as? WindowManager.LayoutParams ?: return@forEach
            val newFlags = if (visible) {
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
            is RunState.Running, is RunState.Armed -> R.drawable.ic_ov_pause
            else -> R.drawable.ic_ov_play
        }
        playStopButton?.setImageResource(icon)
        playStopLabel?.text = if (state is RunState.Running || state is RunState.Armed) "Parar" else "Iniciar"
    }

    private fun stopEverything() {
        runCatching { container.engine.stop() }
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
            .setSmallIcon(R.drawable.ic_stat_breasyclick)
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
        private val params: WindowManager.LayoutParams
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
                    draggingStepId = marker.stepId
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
                    // getLocationOnScreen é a posição real, já considerando barras/cutout.
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    val centerX = loc[0] + v.width / 2f
                    val centerY = loc[1] + v.height / 2f
                    val xPct = (centerX / screenWidth()).coerceIn(0f, 1f)
                    val yPct = (centerY / screenHeight()).coerceIn(0f, 1f)
                    Timber.i("Marker pos=(%d,%d) pct=(%.3f, %.3f)", centerX.toInt(), centerY.toInt(), xPct, yPct)

                    val step = container.draftStore.draft()?.steps?.firstOrNull { it.id == marker.stepId }
                    when (val action = step?.action) {
                        is Action.Swipe -> container.draftStore.updateSwipe(
                            marker.stepId,
                            isEnd = marker.isSwipeEnd,
                            xPct = xPct,
                            yPct = yPct
                        )
                        is Action.TapPoint -> container.draftStore.updateTap(marker.stepId, xPct, yPct)
                        else -> Unit
                    }

                    val pending = container.draftStore.draft()?.pendingCaptureStepId
                    if (pending == marker.stepId) {
                        container.draftStore.clearPendingCapture()
                        toast("Ponto marcado: %.0f%%, %.0f%%".format(xPct * 100, yPct * 100))
                    } else if (!moved) {
                        showMarkerOptionsDialog(marker)
                    }
                    draggingStepId = null
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    draggingStepId = null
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
                        val maxX = (screenWidth() - target.width).coerceAtLeast(0)
                        val maxY = (screenHeight() - target.height).coerceAtLeast(0)
                        params.x = (startX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (startY + dy.toInt()).coerceIn(0, maxY)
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
        const val ACTION_TAP_CAPTURE = "com.breasyclick.action.TAP_CAPTURE"
        const val EXTRA_STEP_ID = "extra_step_id"

        fun start(context: Context) {
            startWith(context, null)
        }

        /**
         * Abre o modo "toque para marcar": cada toque na tela vira um ponto.
         * Com [stepId], reposiciona apenas aquele passo.
         */
        fun startTapCapture(context: Context, stepId: String? = null) {
            val extra = Intent(context, OverlayService::class.java)
                .setAction(ACTION_TAP_CAPTURE)
                .putExtra(EXTRA_STEP_ID, stepId)
            startWith(context, extra)
        }

        fun startCapture(context: Context) {
            startWith(context, Intent(context, OverlayService::class.java).setAction(ACTION_CAPTURE_POINT))
        }

        private fun startWith(context: Context, intent: Intent?) {
            val target = intent ?: Intent(context, OverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(target)
            } else {
                context.startService(target)
            }
        }
    }
}
