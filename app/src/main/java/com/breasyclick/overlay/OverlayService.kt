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
    private var panelTitle: TextView? = null

    /** Marcadores de tela: cada um aponta para um Step do rascunho compartilhado. */
    private val markers = mutableListOf<Marker>()
    private var wakeLock: PowerManager.WakeLock? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var draftJob: Job? = null

    private var markersVisible: Boolean = true
    private var draggingStepId: String? = null
    private var syncingMarkers: Boolean = false

    private val container get() = (application as App).container

    private class Marker(
        val stepId: String,
        val view: TextView,
        var xPx: Int,
        var yPx: Int,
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
            ACTION_CAPTURE_POINT -> {
                val pending = container.draftStore.draft()?.pendingCaptureStepId
                toast(
                    if (pending != null) {
                        "Modo captura: arraste o marcador escolhido e solte."
                    } else {
                        "Painel pronto para editar a rotina atual."
                    }
                )
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stateJob?.cancel()
        draftJob?.cancel()
        serviceScope.cancel()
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
            onTap = { addTapStep() }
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

        panelView = view
        playStopButton = playStop
        panelTitle = view.findViewById(R.id.txtPanelTitle)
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
        title.text = when {
            draft == null -> "Rotina: toque + para montar"
            draft.name.isBlank() -> "${draft.steps.size} ação(ões)"
            else -> "${draft.name} • ${draft.steps.size} ação(ões)"
        }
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

    private fun addTapStep() {
        val draft = ensureDraft()
        val taps = draft.steps.count { it.action is Action.TapPoint }
        val offset = (taps % 8) * 0.04f
        val y = (0.5f - offset).coerceIn(0.12f, 0.88f)
        container.draftStore.add(
            Step(
                name = "Toque ${draft.steps.size + 1}",
                action = Action.TapPoint(xPct = 0.5f, yPct = y)
            )
        )
        toast("Ponto adicionado. Arraste o marcador para ajustar.")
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
        val draft = ensureDraft()
        container.draftStore.add(
            Step(
                name = "Tocar em \"$text\"",
                action = Action.TapNode(TextQuery(text))
            )
        )
        toast("Ação de texto adicionada (${draft.steps.size + 1}). Veja no app.")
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

            val visibility = if (markersVisible) View.VISIBLE else View.GONE
            markers.forEach { it.view.visibility = visibility }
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
        val x = (xPct * screenWidth() - sizePx / 2f).toInt().coerceAtLeast(0)
        val y = (yPct * screenHeight() - sizePx / 2f).toInt().coerceAtLeast(0)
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
        view.visibility = if (markersVisible) View.VISIBLE else View.GONE
        wm.addView(view, params)
        return marker
    }

    private fun moveMarker(marker: Marker, xPct: Float, yPct: Float) {
        val params = marker.view.layoutParams as? WindowManager.LayoutParams ?: return
        val sizePx = dp(44)
        val x = (xPct * screenWidth() - sizePx / 2f).toInt().coerceAtLeast(0)
        val y = (yPct * screenHeight() - sizePx / 2f).toInt().coerceAtLeast(0)
        if (params.x == x && params.y == y) return
        params.x = x
        params.y = y
        marker.xPx = x
        marker.yPx = y
        runCatching { wm.updateViewLayout(marker.view, params) }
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

    private fun showMarkerOptionsDialog(marker: Marker) {
        val step = container.draftStore.draft()?.steps?.firstOrNull { it.id == marker.stepId } ?: return
        val action = step.action
        val isSwipe = action is Action.Swipe
        val currentDelay = step.postDelayMs ?: 400L
        val currentDuration = when (action) {
            is Action.TapPoint -> action.pressMs
            is Action.Swipe -> action.durationMs.coerceAtLeast(300L)
            else -> 50L
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val delayInput = EditText(this).apply {
            hint = "Atraso após passo (ms)"
            setText(currentDelay.toString())
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val durInput = EditText(this).apply {
            hint = if (isSwipe) "Duração do deslize (ms)" else "Duração do toque (ms)"
            setText(currentDuration.toString())
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        layout.addView(delayInput)
        layout.addView(durInput)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Ponto ${marker.view.text}")
            .setView(layout)
            .setPositiveButton("Salvar") { _, _ ->
                val delay = delayInput.text.toString().toLongOrNull()?.coerceAtLeast(0L) ?: currentDelay
                val duration = durInput.text.toString().toLongOrNull()?.coerceAtLeast(50L) ?: currentDuration
                container.draftStore.update(step.id) { s ->
                    s.copy(
                        postDelayMs = delay,
                        action = when (val a = s.action) {
                            is Action.TapPoint -> a.copy(pressMs = duration)
                            is Action.Swipe -> a.copy(durationMs = duration.coerceAtLeast(300L))
                            else -> a
                        }
                    )
                }
                toast("Tempo atualizado")
            }
            .setNeutralButton("Aplicar a todos") { _, _ ->
                val delay = delayInput.text.toString().toLongOrNull()?.coerceAtLeast(0L) ?: currentDelay
                val duration = durInput.text.toString().toLongOrNull()?.coerceAtLeast(50L) ?: currentDuration
                container.draftStore.applyTimingToAll(delay, duration)
                toast("Tempo aplicado a todos os pontos")
            }
            .setNegativeButton("Remover") { _, _ ->
                container.draftStore.remove(step.id)
                toast("Ponto removido")
            }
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
        val names = list.map { "${it.name} (${it.steps.size} ações)" }.toTypedArray()
        val dialog = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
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
                    addTextStep(text)
                }
            }
            .setNegativeButton("Cancelar", null)
        if (captured.isNotEmpty()) {
            builder.setItems(captured.toTypedArray()) { _, which ->
                addTextStep(captured[which])
            }
        } else {
            toast("Nenhum texto capturado; digite manualmente")
        }
        val dialog = builder.create()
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
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        val defaultName = draft.name.ifBlank { "Rotina ${container.macroRepository.all().size + 1}" }
        val nameInput = EditText(this).apply {
            hint = "Nome da rotina"
            setText(defaultName)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
        }
        val group = RadioGroup(this)
        val rbManual = RadioButton(this).apply { text = "Manual (Play)"; setTextColor(0xFFFFFFFF.toInt()); id = View.generateViewId() }
        val rbRepeat = RadioButton(this).apply { text = "Repetir contínuo"; setTextColor(0xFFFFFFFF.toInt()); id = View.generateViewId() }
        val rbText = RadioButton(this).apply { text = "Quando aparecer texto"; setTextColor(0xFFFFFFFF.toInt()); id = View.generateViewId() }
        group.addView(rbManual)
        group.addView(rbRepeat)
        group.addView(rbText)

        val textInput = EditText(this).apply {
            hint = "Texto gatilho (ex: Confirmar)"
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
        }

        val trigger = draft.startTrigger
        when {
            draft.repeat is RepeatPolicy.Infinite -> rbRepeat.isChecked = true
            trigger is Trigger.OnTextAppear -> rbText.isChecked = true
            else -> rbManual.isChecked = true
        }
        if (trigger is Trigger.OnTextAppear) textInput.setText(trigger.query.value)
        textInput.visibility = if (rbText.isChecked) View.VISIBLE else View.GONE
        group.setOnCheckedChangeListener { _, checkedId ->
            textInput.visibility = if (checkedId == rbText.id) View.VISIBLE else View.GONE
        }

        layout.addView(nameInput)
        layout.addView(group)
        layout.addView(textInput)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Salvar rotina")
            .setView(layout)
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
                val repeat = if (group.checkedRadioButtonId == rbRepeat.id) {
                    RepeatPolicy.Infinite
                } else {
                    RepeatPolicy.Once
                }

                container.draftStore.setName(name)
                container.draftStore.setTrigger(newTrigger)
                container.draftStore.setRepeat(repeat)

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

    // ---------------------------------------------------------------- engine UI

    private fun observeEngineState() {
        val engine = container.engine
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
                    val sizePx = dp(44)
                    val centerX = params.x + sizePx / 2f
                    val centerY = params.y + sizePx / 2f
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
