package com.breasyclick.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.provider.Settings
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.breasyclick.App
import com.breasyclick.R
import com.breasyclick.data.SaveResult
import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.GlobalKind
import com.breasyclick.model.Macro
import com.breasyclick.model.Step
import com.breasyclick.model.Trigger
import com.breasyclick.overlay.CaptureBus
import com.breasyclick.overlay.OverlayService
import com.breasyclick.util.Apps
import com.breasyclick.util.StepDescriber
import kotlinx.coroutines.launch
import java.util.UUID

class MacroEditorActivity : AppCompatActivity() {

    private lateinit var nameInput: EditText
    private lateinit var packageInput: EditText
    private lateinit var triggerSpinner: Spinner
    private lateinit var triggerTextInput: EditText
    private lateinit var stepsContainer: LinearLayout
    private lateinit var statusText: TextView

    private var macroId: String = UUID.randomUUID().toString()
    private val steps = mutableListOf<Step>()
    private var pendingCaptureStepIndex: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_macro_editor)

        nameInput = findViewById(R.id.inputMacroName)
        packageInput = findViewById(R.id.inputTargetPackage)
        triggerSpinner = findViewById(R.id.spinnerTrigger)
        triggerTextInput = findViewById(R.id.inputTriggerText)
        stepsContainer = findViewById(R.id.stepsContainer)
        statusText = findViewById(R.id.textEditorStatus)

        triggerSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Quando eu apertar ▶", "Quando aparecer um texto")
        )
        triggerSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                triggerTextInput.visibility = if (position == 1) View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        findViewById<Button>(R.id.btnPickApp).setOnClickListener { showAppPicker() }
        findViewById<Button>(R.id.btnAddStep).setOnClickListener { showAddStepDialog() }
        findViewById<Button>(R.id.btnSaveMacro).setOnClickListener { saveMacro() }
        findViewById<Button>(R.id.btnStartOverlay).setOnClickListener { startOverlayForCapture() }

        val existingId = intent.getStringExtra(EXTRA_MACRO_ID)
        if (existingId != null) {
            loadMacro(existingId)
        } else {
            val pkg = intent.getStringExtra(EXTRA_TARGET_PACKAGE)
            if (!pkg.isNullOrBlank()) packageInput.setText(pkg)
            renderSteps()
        }

        observeCapture()
    }

    private fun loadMacro(id: String) {
        val macro = (application as App).container.macroRepository.get(id) ?: return
        macroId = macro.id
        nameInput.setText(macro.name)
        packageInput.setText(macro.targetPackage)
        when (val t = macro.startTrigger) {
            Trigger.Manual -> {
                triggerSpinner.setSelection(0)
                triggerTextInput.setText("")
            }
            is Trigger.OnTextAppear -> {
                triggerSpinner.setSelection(1)
                triggerTextInput.setText(t.query.value)
            }
        }
        steps.clear()
        steps.addAll(macro.steps)
        renderSteps()
    }

    private fun observeCapture() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                CaptureBus.capture.collect { point ->
                    if (point == null) return@collect

                    val capturedPkg = point.packageName
                    if (capturedPkg != null && capturedPkg.isNotBlank()) {
                        if (packageInput.text.isNullOrBlank()) {
                            packageInput.setText(capturedPkg)
                            if (nameInput.text.isNullOrBlank()) {
                                nameInput.setText("Rotina ${Apps.label(packageManager, capturedPkg)}")
                            }
                        }
                    }

                    val idx = pendingCaptureStepIndex
                    if (idx != null && idx in steps.indices) {
                        val step = steps[idx]
                        val action = step.action
                        if (action is Action.TapPoint) {
                            steps[idx] = step.copy(action = action.copy(xPct = point.xPct, yPct = point.yPct))
                            statusText.text = "Ponto marcado!"
                            renderSteps()
                        }
                    } else {
                        // Sem passo pendente: cria uma nova ação de toque no ponto capturado.
                        steps.add(
                            Step(
                                name = "Toque ${steps.size + 1}",
                                action = Action.TapPoint(xPct = point.xPct, yPct = point.yPct)
                            )
                        )
                        statusText.text = "Ação de toque criada."
                        renderSteps()
                    }
                    pendingCaptureStepIndex = null
                    CaptureBus.consume()
                }
            }
        }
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

    private fun showAddStepDialog() {
        BigDialogs.choices(
            this,
            "O que a rotina deve fazer?",
            listOf(
                BigDialogs.Choice("Tocar na tela", "Marque um ponto no aplicativo") { addTapPointStep() },
                BigDialogs.Choice("Tocar em um texto", "Ex.: botão \"Aceitar\"") { promptTapNode() },
                BigDialogs.Choice("Esperar um tempo", "Pausa antes da próxima ação") { promptWait() },
                BigDialogs.Choice("Esperar um texto", "Continua quando o texto aparecer ou sumir") { chooseWaitText() },
                BigDialogs.Choice("Deslizar na tela", "Rolar para cima, baixo ou para os lados") { chooseSwipe() },
                BigDialogs.Choice("Botão do celular", "Voltar, tela inicial ou notificações") { chooseGlobal() },
                BigDialogs.Choice("Regra \"Se...\"", "Fazer algo só se um texto aparecer") { showIfElseBuilderDialog() }
            )
        ).show()
    }

    private fun addTapPointStep() {
        val step = Step(
            name = "Toque ${steps.size + 1}",
            action = Action.TapPoint(xPct = 0.5f, yPct = 0.5f)
        )
        steps.add(step)
        renderSteps()
        BigDialogs.confirm(
            this,
            "Marcar o ponto agora?",
            "O painel flutuante vai abrir. Arraste o marcador até o lugar do toque e solte.",
            "Marcar agora"
        ) {
            captureForStep(steps.indexOfFirst { it.id == step.id })
        }.show()
    }

    private fun promptTapNode() {
        BigDialogs.promptText(this, "Texto para tocar", "Ex.: Aceitar", "") { text ->
            addStep(
                Step(
                    name = "Tocar em \"$text\"",
                    action = Action.TapNode(StepDescriber.query(text))
                )
            )
        }.show()
    }

    private fun promptWait() {
        BigDialogs.promptNumber(this, "Quanto tempo esperar?", "Segundos (ex.: 2)", 2L) { seconds ->
            val ms = (seconds * 1000L).coerceAtLeast(100L)
            addStep(Step(name = "Esperar ${seconds}s", action = Action.Wait(ms)))
        }.show()
    }

    private fun chooseWaitText() {
        BigDialogs.choices(
            this,
            "Esperar o texto...",
            listOf(
                BigDialogs.Choice("Aparecer na tela") { promptWaitText(absent = false) },
                BigDialogs.Choice("Sumir da tela") { promptWaitText(absent = true) }
            )
        ).show()
    }

    private fun promptWaitText(absent: Boolean) {
        val verb = if (absent) "sumir" else "aparecer"
        BigDialogs.promptText(this, "Texto que deve $verb", "Ex.: Carregando", "") { text ->
            BigDialogs.promptNumber(this, "Tempo máximo (segundos)", "Ex.: 15", 15L) { seconds ->
                val timeout = (seconds * 1000L).coerceAtLeast(1000L)
                addStep(
                    Step(
                        name = "Esperar \"$text\" $verb",
                        action = Action.WaitText(
                            query = StepDescriber.query(text),
                            timeoutMs = timeout,
                            absent = absent
                        )
                    )
                )
            }.show()
        }.show()
    }

    private fun chooseSwipe() {
        showSwipePicker { label, x1, y1, x2, y2 ->
            addStep(
                Step(
                    name = "Deslizar para $label",
                    action = Action.Swipe(x1, y1, x2, y2, durationMs = 400)
                )
            )
        }
    }

    private fun showSwipePicker(onPick: (String, Float, Float, Float, Float) -> Unit) {
        BigDialogs.choices(
            this,
            "Deslizar para...",
            listOf(
                BigDialogs.Choice("Cima", "Rolar a tela para cima") { onPick("cima", 0.5f, 0.7f, 0.5f, 0.3f) },
                BigDialogs.Choice("Baixo", "Rolar a tela para baixo") { onPick("baixo", 0.5f, 0.3f, 0.5f, 0.7f) },
                BigDialogs.Choice("Esquerda") { onPick("esquerda", 0.8f, 0.5f, 0.2f, 0.5f) },
                BigDialogs.Choice("Direita") { onPick("direita", 0.2f, 0.5f, 0.8f, 0.5f) }
            )
        ).show()
    }

    private fun chooseGlobal() {
        showGlobalPicker { kind, label ->
            addStep(Step(name = label, action = Action.Global(kind)))
        }
    }

    private fun showGlobalPicker(onPick: (GlobalKind, String) -> Unit) {
        BigDialogs.choices(
            this,
            "Qual botão do celular?",
            listOf(
                BigDialogs.Choice("Voltar", "Volta para a tela anterior") { onPick(GlobalKind.BACK, "Voltar") },
                BigDialogs.Choice("Tela inicial", "Vai para a tela inicial") { onPick(GlobalKind.HOME, "Ir para a tela inicial") },
                BigDialogs.Choice("Notificações", "Abre as notificações") { onPick(GlobalKind.NOTIFICATIONS, "Abrir notificações") }
            )
        ).show()
    }

    private fun showIfElseBuilderDialog() {
        val branches = mutableListOf<Branch>()
        val elseSteps = mutableListOf<Step>()

        fun promptBranch() {
            val condSpinner = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MacroEditorActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    arrayOf("Texto aparece", "Texto NÃO aparece")
                )
            }
            val condInput = EditText(this).apply { hint = "Texto da condição (ex: Aceitar)" }
            val actionSpinner = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@MacroEditorActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    arrayOf("Tocar no texto", "Voltar", "Tela inicial", "Esperar 1 segundo")
                )
            }
            val clickInput = EditText(this).apply { hint = "Texto para tocar (vazio = mesmo da condição)" }
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 24, 48, 8)
                addView(condSpinner)
                addView(condInput)
                addView(actionSpinner)
                addView(clickInput)
            }

            fun buildBranch(): Branch? {
                val condText = condInput.text.toString().trim()
                if (condText.isEmpty()) return null
                val cond = if (condSpinner.selectedItemPosition == 1) {
                    Condition.TextDisappear(StepDescriber.query(condText))
                } else {
                    Condition.TextAppear(StepDescriber.query(condText))
                }
                val action = when (actionSpinner.selectedItemPosition) {
                    1 -> Action.Global(GlobalKind.BACK)
                    2 -> Action.Global(GlobalKind.HOME)
                    3 -> Action.Wait(1000)
                    else -> {
                        val target = clickInput.text.toString().trim().ifEmpty { condText }
                        Action.TapNode(StepDescriber.query(target))
                    }
                }
                return Branch(
                    condition = cond,
                    steps = listOf(Step(name = "Regra", action = action))
                )
            }

            val title = if (branches.isEmpty()) "Quando..." else "Senão, quando..."
            AlertDialog.Builder(this)
                .setTitle(title)
                .setView(layout)
                .setPositiveButton("Adicionar outra regra") { _, _ ->
                    buildBranch()?.let { branches.add(it) }
                    promptBranch()
                }
                .setNeutralButton("Concluir") { _, _ ->
                    buildBranch()?.let { branches.add(it) }
                    if (branches.isEmpty()) {
                        BigDialogs.toast(this, "Preencha o texto da condição.")
                        return@setNeutralButton
                    }
                    askIfElseFallback(branches, elseSteps)
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        promptBranch()
    }

    private fun askIfElseFallback(branches: MutableList<Branch>, elseSteps: MutableList<Step>) {
        BigDialogs.choices(
            this,
            "Se nenhuma regra acontecer...",
            listOf(
                BigDialogs.Choice("Não fazer nada") { commitIfElse(branches, elseSteps) },
                BigDialogs.Choice("Tocar em um texto", "Ex.: botão Cancelar") {
                    BigDialogs.promptText(this, "Texto para tocar no \"senão\"", "Ex.: Cancelar", "") { text ->
                        elseSteps.add(
                            Step(
                                name = "Senão: tocar em \"$text\"",
                                action = Action.TapNode(StepDescriber.query(text))
                            )
                        )
                        commitIfElse(branches, elseSteps)
                    }.show()
                }
            )
        ).show()
    }

    private fun commitIfElse(branches: List<Branch>, elseSteps: List<Step>) {
        val extra = if (elseSteps.isEmpty()) "" else " + senão"
        addStep(
            Step(
                name = "Regra (${branches.size} condição(ões)$extra)",
                action = Action.IfElse(branches = branches.toList(), elseSteps = elseSteps.toList())
            )
        )
    }

    private fun showEditStepDialog(index: Int) {
        val step = steps.getOrNull(index) ?: return
        val choices = mutableListOf<BigDialogs.Choice>()

        when (val current = step.action) {
            is Action.TapPoint -> choices += BigDialogs.Choice("Marcar um novo ponto", "Abre o marcador na tela") {
                captureForStep(steps.indexOfFirst { it.id == step.id })
            }

            is Action.TapNode -> choices += BigDialogs.Choice("Trocar o texto", "Hoje: \"${current.query.value}\"") {
                BigDialogs.promptText(this, "Texto para tocar", "Ex.: Aceitar", current.query.value) { text ->
                    updateStep(step) {
                        it.copy(name = "Tocar em \"$text\"", action = Action.TapNode(StepDescriber.query(text)))
                    }
                }.show()
            }

            is Action.Wait -> choices += BigDialogs.Choice(
                "Mudar o tempo",
                "Hoje: ${StepDescriber.describeAction(current)}"
            ) {
                BigDialogs.promptNumber(
                    this,
                    "Segundos de espera",
                    "Ex.: 2",
                    (current.ms / 1000L).coerceAtLeast(1L)
                ) { seconds ->
                    val ms = (seconds * 1000L).coerceAtLeast(100L)
                    updateStep(step) { it.copy(name = "Esperar ${seconds}s", action = Action.Wait(ms)) }
                }.show()
            }

            is Action.WaitText -> {
                val verb = if (current.absent) "sumir" else "aparecer"
                choices += BigDialogs.Choice("Trocar o texto", "Hoje: \"${current.query.value}\"") {
                    BigDialogs.promptText(this, "Texto que deve $verb", "Ex.: Carregando", current.query.value) { text ->
                        updateStep(step) {
                            it.copy(
                                name = "Esperar \"$text\" $verb",
                                action = current.copy(query = StepDescriber.query(text))
                            )
                        }
                    }.show()
                }
                choices += BigDialogs.Choice("Mudar o tempo máximo", "Hoje: ${current.timeoutMs / 1000L}s") {
                    BigDialogs.promptNumber(
                        this,
                        "Tempo máximo (segundos)",
                        "Ex.: 15",
                        (current.timeoutMs / 1000L).coerceAtLeast(1L)
                    ) { seconds ->
                        val timeout = (seconds * 1000L).coerceAtLeast(1000L)
                        updateStep(step) { it.copy(action = current.copy(timeoutMs = timeout)) }
                    }.show()
                }
            }

            is Action.Swipe -> choices += BigDialogs.Choice(
                "Mudar a direção",
                "Hoje: ${StepDescriber.describeAction(current)}"
            ) {
                showSwipePicker { label, x1, y1, x2, y2 ->
                    updateStep(step) {
                        it.copy(
                            name = "Deslizar para $label",
                            action = Action.Swipe(x1, y1, x2, y2, durationMs = 400)
                        )
                    }
                }
            }

            is Action.Global -> choices += BigDialogs.Choice(
                "Trocar o botão",
                "Hoje: ${StepDescriber.describeAction(current)}"
            ) {
                showGlobalPicker { kind, label ->
                    updateStep(step) { it.copy(name = label, action = Action.Global(kind)) }
                }
            }

            is Action.IfElse -> choices += BigDialogs.Choice("Recriar a regra", "Apaga esta regra e cria outra") {
                removeStep(step)
                showIfElseBuilderDialog()
            }
        }

        if (choices.isEmpty()) {
            BigDialogs.toast(this, "Esta ação não pode ser editada aqui.")
            return
        }
        BigDialogs.choices(this, "Editar ação ${index + 1}", choices).show()
    }

    private fun addStep(step: Step) {
        steps.add(step)
        renderSteps()
    }

    private fun updateStep(original: Step, transform: (Step) -> Step) {
        val i = steps.indexOfFirst { it.id == original.id }
        if (i < 0) return
        steps[i] = transform(steps[i])
        renderSteps()
    }

    private fun removeStep(step: Step) {
        steps.removeAll { it.id == step.id }
        renderSteps()
    }

    private fun renderSteps() {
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

        val inflater = LayoutInflater.from(this)
        steps.forEachIndexed { index, step ->
            val item = inflater.inflate(R.layout.item_step, stepsContainer, false)
            item.findViewById<TextView>(R.id.txtStepTitle).text = "${index + 1}. ${stepTitle(step)}"
            item.findViewById<TextView>(R.id.txtStepDetail).text = StepDescriber.describe(step)

            val edit = item.findViewById<Button>(R.id.btnEditStep)
            if (step.action is Action.TapPoint) {
                edit.text = "Marcar ponto"
                edit.setOnClickListener { captureForStep(steps.indexOfFirst { it.id == step.id }) }
            } else {
                edit.text = "Editar"
                edit.setOnClickListener { showEditStepDialog(steps.indexOfFirst { it.id == step.id }) }
            }

            item.findViewById<Button>(R.id.btnMoveUp).apply {
                isEnabled = index > 0
                setOnClickListener {
                    val i = steps.indexOfFirst { it.id == step.id }
                    if (i > 0) {
                        val moved = steps.removeAt(i)
                        steps.add(i - 1, moved)
                        renderSteps()
                    }
                }
            }
            item.findViewById<Button>(R.id.btnMoveDown).apply {
                isEnabled = index < steps.lastIndex
                setOnClickListener {
                    val i = steps.indexOfFirst { it.id == step.id }
                    if (i >= 0 && i < steps.lastIndex) {
                        val moved = steps.removeAt(i)
                        steps.add(i + 1, moved)
                        renderSteps()
                    }
                }
            }
            item.findViewById<Button>(R.id.btnDeleteStep).setOnClickListener {
                BigDialogs.confirm(
                    this,
                    "Remover esta ação?",
                    StepDescriber.describe(step),
                    "Remover"
                ) { removeStep(step) }.show()
            }

            stepsContainer.addView(item)
        }
    }

    private fun stepTitle(step: Step): String {
        step.name?.takeIf { it.isNotBlank() }?.let { return it }
        return when (val action = step.action) {
            is Action.TapPoint -> "Tocar na tela"
            is Action.TapNode -> "Tocar em \"${action.query.value}\""
            is Action.Swipe -> StepDescriber.describeAction(action)
            is Action.Global -> StepDescriber.describeAction(action)
            is Action.Wait -> StepDescriber.describeAction(action)
            is Action.WaitText -> "Esperar um texto"
            is Action.IfElse -> "Regra condicional"
        }
    }

    private fun captureForStep(index: Int) {
        if (index !in steps.indices) return
        if (!Settings.canDrawOverlays(this)) {
            BigDialogs.toast(this, "Conceda a permissão de sobreposição.")
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            return
        }
        pendingCaptureStepIndex = index
        statusText.text = "Modo captura: arraste o marcador no aplicativo e solte."
        OverlayService.startCapture(this)
        // Leva o usuário para fora do app para posicionar o marcador no app alvo.
        moveTaskToBack(true)
    }

    private fun startOverlayForCapture() {
        if (!Settings.canDrawOverlays(this)) {
            BigDialogs.toast(this, "Conceda a permissão de sobreposição.")
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            return
        }
        pendingCaptureStepIndex = null
        OverlayService.startCapture(this)
        Toast.makeText(this, "Painel aberto em modo captura.", Toast.LENGTH_SHORT).show()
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
        val macro = Macro(
            id = macroId,
            name = name,
            targetPackage = pkg,
            startTrigger = trigger,
            steps = steps.toList()
        )

        val container = (application as App).container
        when (val result = container.macroRepository.save(macro)) {
            SaveResult.Ok -> {
                container.prefsStore.setSelectedMacroId(macro.id)
                Toast.makeText(this, "Rotina salva.", Toast.LENGTH_SHORT).show()
                finish()
            }
            is SaveResult.WarnButSaved -> {
                container.prefsStore.setSelectedMacroId(macro.id)
                Toast.makeText(this, "Salva com aviso: ${result.warning}", Toast.LENGTH_LONG).show()
                finish()
            }
            is SaveResult.LimitReached -> {
                Toast.makeText(this, "Limite de rotinas atingido (${result.max}).", Toast.LENGTH_LONG).show()
            }
            is SaveResult.Invalid -> {
                Toast.makeText(this, "Não foi possível salvar: ${result.reason}", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        const val EXTRA_MACRO_ID = "macro_id"
        const val EXTRA_TARGET_PACKAGE = "target_package"
    }
}
