package com.breasyclick.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.breasyclick.App
import com.breasyclick.R
import com.breasyclick.data.Draft
import com.breasyclick.data.SaveResult
import com.breasyclick.model.Action
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.Trigger
import com.breasyclick.overlay.OverlayService
import com.breasyclick.util.Apps
import com.breasyclick.util.MacroValidator
import com.breasyclick.util.StepDescriber
import com.breasyclick.util.StepTree
import com.breasyclick.util.applySystemBarInsets
import kotlinx.coroutines.launch

class MacroEditorActivity : AppCompatActivity() {

    private lateinit var nameInput: EditText
    private lateinit var packageInput: EditText
    private lateinit var triggerSpinner: Spinner
    private lateinit var triggerTextInput: EditText
    private lateinit var intervalButton: Button
    private lateinit var repeatButton: Button
    private lateinit var undoButton: Button
    private lateinit var stepsContainer: LinearLayout
    private lateinit var statusText: TextView

    /** Evita que o preenchimento vindo do rascunho dispare os listeners de volta. */
    private var binding = false

    /** Última lista desenhada; evita reconstruir tudo a cada letra digitada. */
    private var renderedSteps: List<Step>? = null

    /** Captura de pontos em andamento para uma regra. */
    private var captureSession: CaptureState? = null

    private data class RuleEdit(
        val stepId: String,
        val isNew: Boolean,
        val rule: Action.IfElse,
        val name: String?
    )

    private sealed class CaptureScope {
        data class Rule(val edit: RuleEdit, val target: RuleEditorDialog.CaptureTarget) : CaptureScope()
        data class LoopBody(val stepId: String, val loop: Action.Loop) : CaptureScope()
    }

    private data class CaptureState(
        val scope: CaptureScope,
        val knownIds: Set<String>
    )

    private val container get() = (application as App).container
    private val draftStore get() = container.draftStore

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_macro_editor)
        applySystemBarInsets(findViewById(R.id.editorRoot))

        nameInput = findViewById(R.id.inputMacroName)
        packageInput = findViewById(R.id.inputTargetPackage)
        triggerSpinner = findViewById(R.id.spinnerTrigger)
        triggerTextInput = findViewById(R.id.inputTriggerText)
        intervalButton = findViewById(R.id.btnInterval)
        repeatButton = findViewById(R.id.btnRepeat)
        undoButton = findViewById(R.id.btnUndo)
        stepsContainer = findViewById(R.id.stepsContainer)
        statusText = findViewById(R.id.textEditorStatus)

        triggerSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Quando eu apertar Iniciar", "Quando aparecer um texto")
        )
        intervalButton.setOnClickListener { showIntervalDialog() }
        repeatButton.setOnClickListener { showRepeatDialog() }
        undoButton.setOnClickListener { undoLastChange() }

        triggerSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                triggerTextInput.visibility = if (position == 1) View.VISIBLE else View.GONE
                if (binding) return
                draftStore.setTrigger(
                    if (position == 1) {
                        Trigger.OnTextAppear(StepDescriber.query(triggerTextInput.text?.toString().orEmpty()))
                    } else {
                        Trigger.Manual
                    }
                )
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        nameInput.addTextChangedListener(simpleWatcher { text ->
            if (!binding) draftStore.setName(text)
        })
        packageInput.addTextChangedListener(simpleWatcher { text ->
            if (!binding) draftStore.setTarget(text)
        })
        triggerTextInput.addTextChangedListener(simpleWatcher { text ->
            if (!binding && triggerSpinner.selectedItemPosition == 1) {
                draftStore.setTrigger(Trigger.OnTextAppear(StepDescriber.query(text)))
            }
        })

        findViewById<Button>(R.id.btnPickApp).setOnClickListener { showAppPicker() }
        findViewById<Button>(R.id.btnAddStep).setOnClickListener { showAddStepDialog() }
        findViewById<Button>(R.id.btnSaveMacro).setOnClickListener { saveMacro() }
        findViewById<Button>(R.id.btnStartOverlay).setOnClickListener { openOverlayPanel() }

        val existingId = intent.getStringExtra(EXTRA_MACRO_ID)
        if (existingId != null) {
            if (draftStore.draft()?.id != existingId) {
                if (!draftStore.load(existingId)) {
                    BigDialogs.toast(this, "Esta rotina não existe mais.")
                    finish()
                    return
                }
            }
        } else if (draftStore.draft() == null) {
            draftStore.startNew(targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE))
        }

        onBackPressedDispatcher.addCallback(this) { confirmExit() }

        observeDraft()
    }

    private fun simpleWatcher(onChanged: (String) -> Unit): TextWatcher =
        object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = onChanged(s?.toString().orEmpty())
        }

    private fun observeDraft() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { draftStore.state.collect { draft -> renderDraft(draft) } }
                launch {
                    draftStore.undoDepth.collect { depth -> undoButton.isEnabled = depth > 0 }
                }
            }
        }
    }

    private fun renderDraft(draft: Draft?) {
        if (draft == null) {
            // Salva ou descartada em outro lugar (ex.: painel flutuante).
            if (!isFinishing) finish()
            return
        }

        binding = true
        if (nameInput.text.toString() != draft.name) {
            nameInput.setText(draft.name)
            nameInput.setSelection(nameInput.text.length)
        }
        if (packageInput.text.toString() != draft.targetPackage) {
            packageInput.setText(draft.targetPackage)
            packageInput.setSelection(packageInput.text.length)
        }
        intervalButton.text = "Tempo entre ações: ${intervalLabel(draft.intervalMs)}"
        repeatButton.text = "Repetir: ${StepDescriber.repeatLabel(draft.repeat)}"
        val wantedPosition = if (draft.startTrigger is Trigger.OnTextAppear) 1 else 0
        if (triggerSpinner.selectedItemPosition != wantedPosition) {
            triggerSpinner.setSelection(wantedPosition)
        }
        val triggerText = (draft.startTrigger as? Trigger.OnTextAppear)?.query?.value.orEmpty()
        if (triggerTextInput.text.toString() != triggerText) {
            triggerTextInput.setText(triggerText)
        }
        triggerTextInput.visibility = if (wantedPosition == 1) View.VISIBLE else View.GONE
        binding = false

        if (renderedSteps != draft.steps) {
            renderedSteps = draft.steps
            renderSteps(draft.steps)
        }

        val total = StepTree.flattenSteps(draft.steps).size
        statusText.text = when {
            total == 0 -> "Nenhuma ação ainda."
            else -> "$total ação(ões) • ${intervalLabel(draft.intervalMs)} entre toques • " +
                StepDescriber.repeatLabel(draft.repeat) + "."
        }
    }

    // ------------------------------------------------------------ lista

    private fun renderSteps(steps: List<Step>) {
        stepsContainer.removeAllViews()
        if (steps.isEmpty()) {
            stepsContainer.addView(
                TextView(this).apply {
                    text = "Nenhuma ação ainda. Toque em \"Adicionar ação\"."
                    textSize = 16f
                    setPadding(0, BigDialogs.dp(this@MacroEditorActivity, 8), 0, 0)
                }
            )
            return
        }

        val rows = StepTree.rows(steps)
        // Quantos passos existem em cada lista (para saber se dá para mover).
        val siblings = StepTree.paths(steps).groupingBy { it.owner }.eachCount()
        val inflater = LayoutInflater.from(this)
        var topNumber = 0

        rows.forEachIndexed { rowIdx, row ->
            when (row) {
                is StepTree.Row.Header -> {
                    val isElse = row.branchIndex == null
                    val isLoop = row.branchIndex == -1
                    val badge = TextView(this).apply {
                        text = when {
                            isElse -> "✕ SENÃO"
                            isLoop -> "↻ ${row.label.uppercase()}"
                            else -> "✓ ${row.label.uppercase()}"
                        }
                        textSize = 11.5f
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(
                            androidx.core.content.ContextCompat.getColor(
                                this@MacroEditorActivity,
                                if (isElse) R.color.danger else R.color.success_text
                            )
                        )
                        setBackgroundResource(
                            if (isElse) R.drawable.bg_banner_warning else R.drawable.bg_pill_green
                        )
                        val padH = BigDialogs.dp(this@MacroEditorActivity, 10)
                        val padV = BigDialogs.dp(this@MacroEditorActivity, 4)
                        setPadding(padH, padV, padH, padV)
                    }
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = BigDialogs.dp(this@MacroEditorActivity, 14 * row.depth)
                        topMargin = BigDialogs.dp(this@MacroEditorActivity, 6)
                        bottomMargin = BigDialogs.dp(this@MacroEditorActivity, 4)
                    }
                    stepsContainer.addView(badge, lp)
                }

                is StepTree.Row.Action -> {
                    val step = row.step
                    val item = inflater.inflate(R.layout.item_step, stepsContainer, false)
                    val indentPx = BigDialogs.dp(this, 16 * (row.path.depth - 1))
                    (item.layoutParams as? LinearLayout.LayoutParams)?.let {
                        it.marginStart = indentPx
                        it.bottomMargin = BigDialogs.dp(this, if (row.path.depth > 1) 6 else 2)
                        item.layoutParams = it
                    }

                    val connector = item.findViewById<TextView>(R.id.txtFlowConnector)
                    if (row.path.depth == 1 && topNumber > 0) {
                        connector.visibility = View.VISIBLE
                    }

                    val (typeLabel, badgeBg, badgeColor) = stepTypeBadge(step.action)
                    item.findViewById<TextView>(R.id.txtStepTypeBadge).apply {
                        text = typeLabel
                        setBackgroundResource(badgeBg)
                        setTextColor(androidx.core.content.ContextCompat.getColor(this@MacroEditorActivity, badgeColor))
                    }

                    val title = if (row.path.depth == 1) {
                        topNumber += 1
                        "Passo $topNumber · ${ActionPicker.stepTitle(step)}"
                    } else {
                        "↳ ${ActionPicker.stepTitle(step)}"
                    }
                    item.findViewById<TextView>(R.id.txtStepTitle).text = title
                    item.findViewById<TextView>(R.id.txtStepDetail).text = StepDescriber.describe(step)

                    val edit = item.findViewById<Button>(R.id.btnEditStep)
                    edit.text = when (step.action) {
                        is Action.IfElse -> "Editar regra"
                        is Action.Loop -> "Editar repetição"
                        else -> "Editar"
                    }
                    edit.setOnClickListener {
                        openStepMenu(row.path, step)
                    }

                    val count = siblings[row.path.owner] ?: 1
                    item.findViewById<Button>(R.id.btnMoveUp).apply {
                        isEnabled = row.path.index > 0
                        setOnClickListener { draftStore.moveAt(row.path, -1) }
                    }
                    item.findViewById<Button>(R.id.btnMoveDown).apply {
                        isEnabled = row.path.index < count - 1
                        setOnClickListener { draftStore.moveAt(row.path, 1) }
                    }
                    item.findViewById<Button>(R.id.btnDeleteStep).setOnClickListener {
                        confirmRemoveStep(row.path, step)
                    }

                    stepsContainer.addView(item)
                }
            }
        }
    }

    private fun stepTypeBadge(action: Action): Triple<String, Int, Int> = when (action) {
        is Action.TapPoint -> Triple("TOQUE", R.drawable.bg_pill_blue, R.color.brand_primary_dark)
        is Action.TapNode -> Triple("TEXTO", R.drawable.bg_pill_blue, R.color.brand_primary_dark)
        is Action.Swipe -> Triple("DESLIZE", R.drawable.bg_pill_blue, R.color.brand_primary_dark)
        is Action.Global -> Triple("BOTÃO", R.drawable.bg_pill_blue, R.color.brand_primary_dark)
        is Action.Wait, is Action.WaitText -> Triple("ESPERA", R.drawable.bg_banner_warning, R.color.warning_text)
        is Action.IfElse -> Triple("SE / SENÃO", R.drawable.bg_pill_green, R.color.success_text)
        is Action.Loop -> Triple("REPETIR", R.drawable.bg_pill_green, R.color.success_text)
        Action.BreakLoop, Action.ContinueLoop -> Triple("LOOP", R.drawable.bg_banner_warning, R.color.warning_text)
        is Action.GetText -> Triple("LER TELA", R.drawable.bg_pill_green, R.color.success_text)
        is Action.SetVariable -> Triple("VARIÁVEL", R.drawable.bg_pill_green, R.color.success_text)
        is Action.GoToStep -> Triple("IR P/ PASSO", R.drawable.bg_banner_warning, R.color.warning_text)
        Action.GoToStart -> Triple("INÍCIO ↺", R.drawable.bg_banner_warning, R.color.warning_text)
        Action.Stop -> Triple("PARAR", R.drawable.bg_banner_warning, R.color.danger)
        is Action.Notify -> Triple("ALERTA", R.drawable.bg_pill_blue, R.color.brand_primary_dark)
        is Action.LaunchApp -> Triple("ABRIR APP", R.drawable.bg_pill_blue, R.color.brand_primary_dark)
        is Action.HttpRequest -> Triple("WEBHOOK", R.drawable.bg_pill_green, R.color.success_text)
        is Action.StartRoutine -> Triple("ROTINA", R.drawable.bg_pill_blue, R.color.brand_primary_dark)
    }

    private fun openStepMenu(path: StepTree.Path, step: Step) {
        val steps = draftStore.draft()?.steps.orEmpty()
        val count = StepTree.paths(steps).count { it.owner == path.owner }
        ActionPicker.editStep(
            this,
            step,
            ActionPicker.Options(
                canCapture = path.depth == 1,
                canMoveUp = path.index > 0,
                canMoveDown = path.index < count - 1,
                inLoop = path.locations.any { it.owner is StepTree.Owner.LoopBody }
            )
        ) { result ->
            when (result) {
                is StepEdit.Changed ->
                    draftStore.updateAt(path) { result.step.copy(id = it.id) }

                is StepEdit.Capture -> captureForStep(step.id)

                StepEdit.OpenRule -> openRuleEditor(step.id)
                StepEdit.OpenLoop -> openLoopEditor(step.id)

                StepEdit.MoveUp -> draftStore.moveAt(path, -1)
                StepEdit.MoveDown -> draftStore.moveAt(path, 1)
                StepEdit.Remove -> confirmRemoveStep(path, step)
            }
        }
    }

    private fun confirmRemoveStep(path: StepTree.Path, step: Step) {
        val isBlock = step.action is Action.IfElse || step.action is Action.Loop
        val nested = if (isBlock) StepTree.flattenSteps(listOf(step)).size - 1 else 0
        val message = if (nested > 0) {
            "${StepDescriber.describe(step)}\n\nTambém remove as $nested ação(ões) de dentro do bloco."
        } else {
            StepDescriber.describe(step)
        }
        BigDialogs.confirm(this, "Remover esta ação?", message, "Remover") {
            draftStore.removeAt(path)
        }.show()
    }

    // ------------------------------------------------------------ regra

    private fun openRuleEditor(stepId: String) {
        val steps = draftStore.draft()?.steps.orEmpty()
        val step = StepTree.findById(steps, stepId) ?: return
        val rule = step.action as? Action.IfElse ?: return
        showRuleEditor(RuleEdit(stepId = step.id, isNew = false, rule = rule, name = step.name))
    }

    private fun createRule() {
        // 15 s de espera padrão: evita que o "senão" dispare antes do texto aparecer.
        val initialRule = Action.IfElse(waitMs = 15_000L)
        showRuleEditor(RuleEdit(stepId = java.util.UUID.randomUUID().toString(), isNew = true, rule = initialRule, name = null))
    }

    private fun openLoopEditor(stepId: String) {
        val step = StepTree.findById(draftStore.draft()?.steps.orEmpty(), stepId) ?: return
        val loop = step.action as? Action.Loop ?: return
        showLoopWizard(stepId, loop, isNew = false)
    }

    private fun createLoop() {
        showLoopWizard(java.util.UUID.randomUUID().toString(), Action.Loop(), isNew = true)
    }

    /** Assistente de loop com captura de ponto suportada dentro do corpo. */
    private fun showLoopWizard(stepId: String, initial: Action.Loop, isNew: Boolean) {
        fun save(loop: Action.Loop) {
            val step = Step(id = stepId, name = StepDescriber.defaultName(loop), action = loop)
            val exists = StepTree.pathOf(draftStore.draft()?.steps.orEmpty(), stepId) != null
            if (exists) draftStore.update(stepId) { step } else draftStore.add(step)
        }
        LoopWizard.show(
            activity = this,
            canCapture = true,
            initial = initial,
            onCaptureRequested = { partial ->
                save(partial)
                captureSession = CaptureState(
                    scope = CaptureScope.LoopBody(stepId, partial),
                    knownIds = draftStore.draft()?.steps?.map { it.id }?.toSet().orEmpty()
                )
                startCaptureForRule()
            }
        ) { updated ->
            save(updated)
            BigDialogs.toast(this, if (isNew) "Repetição adicionada." else "Repetição salva.")
        }
    }

    private fun showRuleEditor(edit: RuleEdit) {
        // Aplica a regra no rascunho na hora: nenhuma edição se perde ao girar a
        // tela, ir para a captura ou fechar o diálogo. O editor tem "Desfazer".
        fun apply(rule: Action.IfElse, name: String?) = applyRule(edit.stepId, rule, name)

        RuleEditorDialog(
            activity = this,
            initial = edit.rule,
            initialName = edit.name,
            allowCapture = true,
            onCaptureRequested = { rule, name, target ->
                apply(rule, name)
                captureSession = CaptureState(
                    scope = CaptureScope.Rule(edit.copy(rule = rule, name = name), target),
                    knownIds = draftStore.draft()?.steps?.map { it.id }?.toSet().orEmpty()
                )
                startCaptureForRule()
            },
            onChanged = { rule, name ->
                apply(rule, name)
            },
            onSave = { rule, name ->
                apply(rule, name)
                BigDialogs.toast(this, "Regra salva.")
            },
            onClosed = {
                // Regra nova que ficou vazia não deve ocupar espaço na rotina.
                val step = StepTree.findById(draftStore.draft()?.steps.orEmpty(), edit.stepId)
                val current = step?.action as? Action.IfElse
                val empty = current == null ||
                    (current.branches.isEmpty() && current.elseSteps.isEmpty())
                if (edit.isNew && empty) {
                    draftStore.remove(edit.stepId)
                }
            }
        ).show()
    }

    /** Aplica a regra no rascunho, no lugar onde ela estava (ou no fim, se sumiu). */
    private fun applyRule(stepId: String, rule: Action.IfElse, name: String?) {
        val path = StepTree.pathOf(draftStore.draft()?.steps.orEmpty(), stepId)
        if (path != null) {
            draftStore.updateAt(path) { it.copy(name = name, action = rule) }
        } else {
            draftStore.add(Step(id = stepId, name = name, action = rule))
        }
    }

    private fun startCaptureForRule() {
        if (!Settings.canDrawOverlays(this)) {
            // Mantém a captura pendente: ao voltar do onboarding o editor
            // reabre a regra com tudo o que já foi feito.
            BigDialogs.toast(this, "Conceda a permissão de sobreposição para marcar o ponto.")
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            return
        }
        val pkg = draftStore.draft()?.targetPackage.orEmpty()
        val launch = if (pkg.isNotBlank()) {
            packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            null
        }
        OverlayService.startTapCapture(this, null)
        if (launch != null) {
            startActivity(launch)
        } else {
            moveTaskToBack(true)
        }
    }

    override fun onResume() {
        super.onResume()
        if (captureSession != null) {
            // Deixa o painel gravar o rascunho antes de recolher os pontos.
            window.decorView.postDelayed({ resumeRuleAfterCapture() }, 350)
        }
    }

    /** Junta os pontos marcados na tela com a regra que estava aberta. */
    private fun resumeRuleAfterCapture() {
        val capture = captureSession ?: return
        captureSession = null
        if (isFinishing) return

        val draft = draftStore.draft()
        val added = draft?.steps.orEmpty().filter { it.id !in capture.knownIds }
        // Os pontos novos nascem no topo; eles pertencem à regra.
        added.forEach { draftStore.remove(it.id) }

        val taps = added.map { step ->
            step.copy(name = step.name ?: StepDescriber.defaultName(step.action))
        }

        when (val scope = capture.scope) {
            is CaptureScope.LoopBody -> {
                val updated = scope.loop.copy(body = scope.loop.body + taps)
                val exists = StepTree.pathOf(draft?.steps.orEmpty(), scope.stepId) != null
                val step = Step(id = scope.stepId, name = StepDescriber.defaultName(updated), action = updated)
                if (exists) draftStore.update(scope.stepId) { step } else draftStore.add(step)
                if (taps.isEmpty()) {
                    BigDialogs.toast(this, "Nenhum ponto marcado. A repetição continua como estava.")
                }
                showLoopWizard(scope.stepId, updated, isNew = false)
            }

            is CaptureScope.Rule -> {
                var rule = scope.edit.rule
                when (val target = scope.target) {
                    is RuleEditorDialog.CaptureTarget.NewActions -> {
                        if (taps.isNotEmpty()) {
                            rule = target.section.replaceActions(
                                rule,
                                target.section.actions(rule) + taps
                            )
                        }
                    }

                    is RuleEditorDialog.CaptureTarget.MovePoint -> {
                        val tap = taps.firstOrNull()?.action as? Action.TapPoint
                        if (taps.size > 1) {
                            BigDialogs.toast(this, "Usei o primeiro ponto marcado para reposicionar.")
                        }
                        if (tap != null) {
                            rule = target.section.replaceActions(
                                rule,
                                target.section.actions(rule).map {
                                    if (it.id == target.stepId) {
                                        val current = it.action as? Action.TapPoint
                                        if (current != null) {
                                            it.copy(action = current.copy(xPct = tap.xPct, yPct = tap.yPct))
                                        } else {
                                            it
                                        }
                                    } else {
                                        it
                                    }
                                }
                            )
                        }
                    }
                }

                val reopened = scope.edit.copy(rule = rule)
                // Grava já a versão com o ponto capturado: fechar o diálogo não perde nada.
                applyRule(reopened.stepId, rule, reopened.name)
                showRuleEditor(reopened)
                if (taps.isEmpty()) {
                    BigDialogs.toast(this, "Nenhum ponto marcado. A regra continua como estava.")
                }
            }
        }
    }

    // ------------------------------------------------------------ adicionar

    private fun showAddStepDialog() {
        BigDialogs.choices(
            this,
            "O que a rotina deve fazer?",
            listOf(
                BigDialogs.Choice("Tocar na tela", "Marque um ponto no aplicativo") { addTapPointStep() },
                BigDialogs.Choice("Tocar em um texto", "Ex.: botão \"Aceitar\"") {
                    ActionPicker.promptTapNode(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Esperar um tempo", "Pausa antes da próxima ação") {
                    ActionPicker.promptWait(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Deslizar a tela", "Rolar para cima, baixo ou para os lados") {
                    ActionPicker.chooseSwipe(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Repetir até uma condição...", "Loop até aparecer/sumir texto ou N vezes") {
                    createLoop()
                },
                BigDialogs.Choice("Quando acontecer algo...", "Se/Senão: só fazer se um texto aparecer (ou sumir)") {
                    createRule()
                },
                BigDialogs.Choice("Mais opções", "Esperar texto, botão do celular, parar...") {
                    showMoreActionsDialog()
                }
            )
        ).show()
    }

    private fun showMoreActionsDialog() {
        BigDialogs.choices(
            this,
            "Mais opções",
            listOf(
                BigDialogs.Choice("Esperar um texto", "Continua quando o texto aparecer ou sumir") {
                    ActionPicker.chooseWaitText(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Botão do celular", "Voltar, tela inicial ou notificações") {
                    ActionPicker.chooseGlobal(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Parar a rotina", "Termina tudo na hora") {
                    addNewAction(Action.Stop)
                },
                BigDialogs.Choice("Ações Plus (Variáveis, Apps, Webhook)", "Ler tela, variáveis, abrir app, notificar...") {
                    showPlusActionsDialog()
                }
            )
        ).show()
    }

    private fun showPlusActionsDialog() {
        BigDialogs.choices(
            this,
            "Ações Plus",
            listOf(
                BigDialogs.Choice("Ler texto da tela", "Extrai texto/número (ex.: \"X de Y\") para variáveis") {
                    PlusActionDialogs.promptGetText(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Definir variável", "Guarda valor em memória ou persistente") {
                    PlusActionDialogs.promptSetVariable(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Abrir aplicativo", "Abre outro app no celular") {
                    PlusActionDialogs.promptLaunchApp(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Enviar notificação", "Alerta com {variavel} no texto") {
                    PlusActionDialogs.promptNotify(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Enviar Webhook (HTTP)", "POST/GET com JSON e {variavel}") {
                    PlusActionDialogs.promptHttpRequest(this) { addNewAction(it) }
                },
                BigDialogs.Choice("Executar outra rotina", "Encadeia uma rotina salva") {
                    PlusActionDialogs.promptStartRoutine(this) { addNewAction(it) }
                }
            )
        ).show()
    }

    private fun addNewAction(action: Action) {
        draftStore.add(Step(name = StepDescriber.defaultName(action), action = action))
    }

    private fun addTapPointStep() {
        if (!Settings.canDrawOverlays(this)) {
            BigDialogs.toast(this, "Conceda a permissão de sobreposição.")
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            return
        }
        // Estilo autoclicker: abre o app alvo e cada toque vira um ponto.
        startCaptureOnTarget(null)
    }

    private fun undoLastChange() {
        if (draftStore.undo()) {
            BigDialogs.toast(this, "Alteração desfeita.")
        } else {
            BigDialogs.toast(this, "Nada para desfazer.")
        }
    }

    // ------------------------------------------------------------ demais telas

    /** Lista simples de velocidades, como nos autoclickers. */
    private fun showIntervalDialog() {
        val current = draftStore.draft()?.intervalMs ?: Macro.DEFAULT_INTERVAL_MS
        val choices = INTERVAL_VALUES.toList().zip(INTERVAL_LABELS.toList()) { ms, label ->
            BigDialogs.Choice(
                title = if (ms == nearestInterval(current)) "✓ $label" else label,
                subtitle = if (ms == 700L) "Bom para a maioria dos casos" else null
            ) {
                draftStore.setInterval(ms)
                BigDialogs.toast(this, "Tempo entre ações: ${intervalLabel(ms)}")
            }
        }
        BigDialogs.choices(this, "Tempo entre ações", choices).show()
    }

    private fun nearestInterval(ms: Long): Long =
        INTERVAL_VALUES.minByOrNull { kotlin.math.abs(it - ms) } ?: Macro.DEFAULT_INTERVAL_MS

    private fun intervalLabel(ms: Long): String =
        if (ms % 1000L == 0L) "${ms / 1000} s"
        else String.format(java.util.Locale("pt", "BR"), "%.1f s", ms / 1000.0)

    private fun showRepeatDialog() {
        val current = draftStore.draft()?.repeat ?: RepeatPolicy.Once
        val countTitle = (current as? RepeatPolicy.N)?.let { "✓ Várias vezes (${it.count}x)" } ?: "Várias vezes"
        val durationTitle = (current as? RepeatPolicy.ForDuration)?.let { "✓ ${StepDescriber.repeatLabel(it)}" } ?: "Por um tempo"
        val choices = listOf(
            BigDialogs.Choice(
                if (current == RepeatPolicy.Once) "✓ Uma vez" else "Uma vez",
                "Executa a rotina uma única vez"
            ) { draftStore.setRepeat(RepeatPolicy.Once) },
            BigDialogs.Choice(countTitle, "Escolha quantas vezes (ex.: 10)") { promptRepeatCount() },
            BigDialogs.Choice(durationTitle, "Repete até o tempo acabar") { promptRepeatDuration() },
            BigDialogs.Choice(
                if (current == RepeatPolicy.Infinite) "✓ Repetir até parar" else "Repetir até parar",
                "Fica repetindo até você apertar parar"
            ) { draftStore.setRepeat(RepeatPolicy.Infinite) }
        )
        BigDialogs.choices(this, "Repetição da rotina", choices).show()
    }

    private fun promptRepeatCount() {
        val initial = (draftStore.draft()?.repeat as? RepeatPolicy.N)?.count?.toLong() ?: 5L
        BigDialogs.promptNumber(this, "Quantas vezes repetir?", "Ex.: 10", initial) { count ->
            val safe = count.coerceIn(1L, 10_000L)
            val policy = RepeatPolicy.N(safe.toInt())
            draftStore.setRepeat(policy)
            BigDialogs.toast(this, "Repetição: ${StepDescriber.repeatLabel(policy)}")
        }.show()
    }

    private fun promptRepeatDuration() {
        val presets = listOf(
            30_000L to "30 segundos",
            60_000L to "1 minuto",
            5 * 60_000L to "5 minutos",
            10 * 60_000L to "10 minutos",
            30 * 60_000L to "30 minutos",
            60 * 60_000L to "1 hora"
        )
        val choices = presets.map { (ms, label) ->
            BigDialogs.Choice(label) { setRepeatDuration(ms) }
        } + BigDialogs.Choice("Outro tempo", "Digitar em segundos") {
            BigDialogs.promptNumber(this, "Tempo total (segundos)", "Ex.: 45", 45L) { seconds ->
                setRepeatDuration(seconds * 1000L)
            }.show()
        }
        BigDialogs.choices(this, "Repetir por quanto tempo?", choices).show()
    }

    private fun setRepeatDuration(ms: Long) {
        val safe = ms.coerceIn(MacroValidator.MIN_DURATION_MS, MacroValidator.MAX_DURATION_MS)
        val policy = RepeatPolicy.ForDuration(safe)
        draftStore.setRepeat(policy)
        BigDialogs.toast(this, "Repetição: ${StepDescriber.repeatLabel(policy)}")
    }

    override fun onDestroy() {
        val draft = draftStore.draft()
        if (isFinishing && draft != null && draft.isNew && draft.steps.isEmpty() &&
            draft.name.isBlank() && draft.targetPackage.isBlank()
        ) {
            draftStore.discard()
        }
        super.onDestroy()
    }

    private fun showAppPicker() {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            .sortedBy { Apps.label(pm, it.packageName).lowercase() }

        if (apps.isEmpty()) {
            BigDialogs.toast(this, "Nenhum aplicativo encontrado.")
            return
        }

        val choices = apps.map { app ->
            BigDialogs.Choice(
                title = Apps.label(pm, app.packageName),
                subtitle = app.packageName
            ) {
                if (app.category == ApplicationInfo.CATEGORY_GAME) {
                    BigDialogs.toast(this, "O BR Easy Click não é destinado a jogos.")
                } else {
                    if (app.category == ApplicationInfo.CATEGORY_UNDEFINED) {
                        BigDialogs.toast(this, "Aviso: não foi possível confirmar a categoria deste app.")
                    }
                    packageInput.setText(app.packageName)
                    if (nameInput.text.isNullOrBlank()) {
                        nameInput.setText("Rotina ${Apps.label(pm, app.packageName)}")
                    }
                }
            }
        }
        BigDialogs.choices(this, "Escolha o aplicativo", choices).show()
    }

    /**
     * Abre o app da rotina (se já escolhido) e liga a camada de captura por
     * toque. Sem abrir o app antes, a camada cobriria o launcher e o usuário
     * teria que usar "Navegar" para chegar no app.
     */
    private fun startCaptureOnTarget(stepId: String?) {
        val pkg = draftStore.draft()?.targetPackage.orEmpty()
        val launch = if (pkg.isNotBlank()) {
            packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            null
        }
        OverlayService.startTapCapture(this, stepId)
        if (launch != null) {
            startActivity(launch)
        } else {
            moveTaskToBack(true)
        }
    }

    private fun captureForStep(stepId: String) {
        if (!Settings.canDrawOverlays(this)) {
            BigDialogs.toast(this, "Conceda a permissão de sobreposição.")
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            return
        }
        statusText.text = "Toque no novo local do ponto na tela."
        startCaptureOnTarget(stepId)
    }

    private fun openOverlayPanel() {
        if (!Settings.canDrawOverlays(this)) {
            BigDialogs.toast(this, "Conceda a permissão de sobreposição.")
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            return
        }
        draftStore.clearPendingCapture()
        OverlayService.start(this)
        Toast.makeText(this, "Painel aberto com a rotina em edição.", Toast.LENGTH_SHORT).show()
        // O painel flutuante serve para trabalhar no app alvo; minimiza o editor.
        moveTaskToBack(true)
    }

    // ------------------------------------------------------------ sair/salvar

    private fun confirmExit() {
        val draft = draftStore.draft()
        if (draft == null) {
            finish()
            return
        }
        val emptyNew = draft.isNew && draft.steps.isEmpty() &&
            draft.name.isBlank() && draft.targetPackage.isBlank()
        if (!emptyNew && !draftStore.isDirty()) {
            finish()
            return
        }
        if (emptyNew) {
            draftStore.discard()
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Salvar alterações?")
            .setMessage("Você mudou a rotina e ainda não salvou.")
            .setPositiveButton("Salvar") { _, _ -> saveMacro() }
            .setNegativeButton("Sair sem salvar") { _, _ ->
                draftStore.discard()
                finish()
            }
            .setNeutralButton("Continuar editando", null)
            .create()
            .show()
    }

    private fun saveMacro() {
        val name = nameInput.text?.toString()?.trim().orEmpty()
        val pkg = packageInput.text?.toString()?.trim().orEmpty()
        val trigger = if (triggerSpinner.selectedItemPosition == 1) {
            val text = triggerTextInput.text?.toString()?.trim().orEmpty()
            Trigger.OnTextAppear(StepDescriber.query(text))
        } else {
            Trigger.Manual
        }

        if (draftStore.draft() == null) {
            finish()
            return
        }
        draftStore.setName(name)
        draftStore.setTarget(pkg)
        draftStore.setTrigger(trigger)

        when (val result = draftStore.save()) {
            SaveResult.Ok -> {
                Toast.makeText(this, "Rotina salva.", Toast.LENGTH_SHORT).show()
                finish()
            }
            is SaveResult.WarnButSaved -> {
                Toast.makeText(this, "Salva com aviso: ${result.warning}", Toast.LENGTH_LONG).show()
                finish()
            }
            is SaveResult.LimitReached ->
                Toast.makeText(this, "Limite de rotinas atingido (${result.max}).", Toast.LENGTH_LONG).show()
            is SaveResult.Invalid ->
                Toast.makeText(this, "Não foi possível salvar: ${result.reason}", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_MACRO_ID = "macro_id"
        const val EXTRA_TARGET_PACKAGE = "target_package"

        private val INTERVAL_VALUES = longArrayOf(300L, 500L, 700L, 1000L, 1500L, 2000L, 3000L, 5000L)
        private val INTERVAL_LABELS = arrayOf(
            "0,3 s (muito rápido)",
            "0,5 s",
            "0,7 s (recomendado)",
            "1 s",
            "1,5 s",
            "2 s",
            "3 s",
            "5 s (lento)"
        )
    }
}
