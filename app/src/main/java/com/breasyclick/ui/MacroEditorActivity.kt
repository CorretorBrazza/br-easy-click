package com.breasyclick.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.provider.Settings
import android.view.View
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
import com.breasyclick.model.Condition
import com.breasyclick.model.FailurePolicy
import com.breasyclick.model.GlobalKind
import com.breasyclick.model.Macro
import com.breasyclick.model.MatchMode
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import com.breasyclick.model.Trigger
import com.breasyclick.overlay.CaptureBus
import com.breasyclick.overlay.OverlayService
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
            listOf("Manual", "Ao aparecer texto")
        )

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
                    val idx = pendingCaptureStepIndex
                    if (idx != null && idx in steps.indices) {
                        val step = steps[idx]
                        val action = step.action
                        if (action is Action.TapPoint) {
                            steps[idx] = step.copy(action = action.copy(xPct = point.xPct, yPct = point.yPct))
                            statusText.text = "Ponto capturado: %.3f, %.3f".format(point.xPct, point.yPct)
                            renderSteps()
                        }
                    } else {
                        // Se não há passo pendente, cria um novo passo de tap no ponto capturado.
                        steps.add(
                            Step(
                                name = "Toque ${steps.size + 1}",
                                condition = Condition.None,
                                action = Action.TapPoint(xPct = point.xPct, yPct = point.yPct)
                            )
                        )
                        statusText.text = "Passo de toque criado: %.3f, %.3f".format(point.xPct, point.yPct)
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
            .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }

        val labels = apps.map {
            val name = pm.getApplicationLabel(it).toString()
            "$name\n${it.packageName}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Escolher app alvo")
            .setItems(labels) { _, which ->
                val app = apps[which]
                if (app.category == ApplicationInfo.CATEGORY_GAME) {
                    Toast.makeText(this, "BR Easy Click não é destinado a jogos.", Toast.LENGTH_LONG).show()
                    return@setItems
                }
                if (app.category == ApplicationInfo.CATEGORY_UNDEFINED) {
                    Toast.makeText(this, "Aviso: não foi possível confirmar a categoria deste app.", Toast.LENGTH_SHORT).show()
                }
                packageInput.setText(app.packageName)
                if (nameInput.text.isNullOrBlank()) {
                    nameInput.setText("Macro ${pm.getApplicationLabel(app)}")
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showAddStepDialog() {
        val options = arrayOf(
            "Toque por ponto (capturar)",
            "Aguardar texto na tela (condição)",
            "Aguardar delay (ms)",
            "Toque em nó por texto",
            "Ação global (Voltar/Home/Notificações)",
            "Opções Avançadas (If / Else)"
        )
        AlertDialog.Builder(this)
            .setTitle("Adicionar passo")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> addTapPointStep()
                    1 -> promptText("Texto a aguardar") { text ->
                        steps.add(Step(name = "Aguardar texto", condition = Condition.TextAppear(TextQuery(text)), action = Action.TapPoint(0.5f, 0.5f, captureW = null, captureH = null), timeoutMs = 15000))
                        renderSteps()
                        editStepActionForTap(steps.lastIndex)
                    }
                    2 -> promptNumber("Delay (ms)", "1000") { ms ->
                        steps.add(Step(name = "Delay ${ms}ms", condition = Condition.Delay(ms), action = Action.TapPoint(0.5f, 0.5f)))
                        // delay-only step: use a no-op tap? Better represent as delay+tap; keep simple: ask for tap after
                        renderSteps()
                        Toast.makeText(this, "Passo de delay criado. Edite a ação se precisar.", Toast.LENGTH_SHORT).show()
                    }
                    3 -> promptText("Texto do nó para clicar") { text ->
                        steps.add(Step(name = "Clicar nó", condition = Condition.None, action = Action.TapNode(TextQuery(text))))
                        renderSteps()
                    }
                    4 -> showGlobalActionPicker()
                    5 -> showIfElseBuilderDialog()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showIfElseBuilderDialog() {
        val branches = mutableListOf<com.breasyclick.model.Branch>()
        val elseSteps = mutableListOf<Step>()

        fun promptBranch() {
            val condSpinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@MacroEditorActivity, android.R.layout.simple_spinner_dropdown_item, arrayOf("Texto aparece", "Texto NÃO aparece"))
            }
            val condInput = EditText(this).apply { hint = "Texto da condição (ex: Aceitar)" }
            val actionSpinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@MacroEditorActivity, android.R.layout.simple_spinner_dropdown_item, arrayOf("Clicar no texto", "Voltar (BACK)", "Home"))
            }
            val clickInput = EditText(this).apply { hint = "Texto para clicar (vazio = mesmo da condição)" }
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 24, 48, 8)
                addView(condSpinner)
                addView(condInput)
                addView(actionSpinner)
                addView(clickInput)
            }
            fun buildBranch(): com.breasyclick.model.Branch? {
                val condText = condInput.text.toString().trim()
                if (condText.isEmpty()) return null
                val cond = if (condSpinner.selectedItemPosition == 1) {
                    Condition.TextDisappear(TextQuery(condText))
                } else {
                    Condition.TextAppear(TextQuery(condText))
                }
                val action = when (actionSpinner.selectedItemPosition) {
                    1 -> Action.Global(GlobalKind.BACK)
                    2 -> Action.Global(GlobalKind.HOME)
                    else -> {
                        val target = clickInput.text.toString().trim().ifEmpty { condText }
                        Action.TapNode(TextQuery(target))
                    }
                }
                return com.breasyclick.model.Branch(
                    condition = cond,
                    steps = listOf(Step(name = "Ação If/Else", condition = Condition.None, action = action))
                )
            }
            val title = if (branches.isEmpty()) "IF (Condição)" else "ELSE IF (Senão se)"
            AlertDialog.Builder(this)
                .setTitle(title)
                .setView(layout)
                .setPositiveButton("Adicionar + outro") { _, _ ->
                    buildBranch()?.let { branches.add(it) }
                    promptBranch()
                }
                .setNeutralButton("Concluir (ou Else)") { _, _ ->
                    buildBranch()?.let { branches.add(it) }
                    if (branches.isEmpty()) return@setNeutralButton
                    promptText("ELSE (opcional): texto para clicar se nenhum bater") { elseText ->
                        if (elseText.isNotBlank()) {
                            elseSteps.add(Step(name = "Else clicar $elseText", condition = Condition.None, action = Action.TapNode(TextQuery(elseText))))
                        }
                        steps.add(
                            Step(
                                name = "If/Else (${branches.size} ramos)",
                                condition = Condition.None,
                                action = Action.IfElse(branches = branches, elseSteps = elseSteps)
                            )
                        )
                        renderSteps()
                    }
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        promptBranch()
    }

    private fun addTapPointStep() {
        val step = Step(
            name = "Toque ${steps.size + 1}",
            condition = Condition.None,
            action = Action.TapPoint(xPct = 0.5f, yPct = 0.5f)
        )
        steps.add(step)
        renderSteps()
        val idx = steps.lastIndex
        AlertDialog.Builder(this)
            .setTitle("Ponto de toque")
            .setMessage("Você pode capturar a posição agora pelo overlay ou ajustar depois.")
            .setPositiveButton("Capturar agora") { _, _ -> captureForStep(idx) }
            .setNegativeButton("Depois", null)
            .show()
    }

    private fun editStepActionForTap(index: Int) {
        val step = steps.getOrNull(index) ?: return
        AlertDialog.Builder(this)
            .setTitle("Ação do passo")
            .setMessage("Defina a ação após a condição.")
            .setPositiveButton("Capturar toque") { _, _ -> captureForStep(index) }
            .setNeutralButton("Clicar nó por texto") { _, _ ->
                promptText("Texto do nó") { text ->
                    steps[index] = step.copy(action = Action.TapNode(TextQuery(text)))
                    renderSteps()
                }
            }
            .setNegativeButton("Manter", null)
            .show()
    }

    private fun captureForStep(index: Int) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Conceda a permissão de sobreposição.", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            return
        }
        pendingCaptureStepIndex = index
        statusText.text = "Modo captura: posicione o marcador no overlay e solte."
        OverlayService.startCapture(this)
        // Leva o usuário para fora do app para posicionar o marcador no app alvo.
        moveTaskToBack(true)
    }

    private fun startOverlayForCapture() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Conceda a permissão de sobreposição.", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            return
        }
        pendingCaptureStepIndex = null
        OverlayService.startCapture(this)
        Toast.makeText(this, "Overlay iniciado em modo captura.", Toast.LENGTH_SHORT).show()
    }

    private fun showGlobalActionPicker() {
        val kinds = GlobalKind.values()
        val labels = arrayOf("Voltar (BACK)", "Home", "Notificações")
        AlertDialog.Builder(this)
            .setTitle("Ação global")
            .setItems(labels) { _, which ->
                steps.add(Step(name = "Global ${kinds[which].name}", condition = Condition.None, action = Action.Global(kinds[which])))
                renderSteps()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun promptText(title: String, onOk: (String) -> Unit) {
        val input = EditText(this)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val v = input.text?.toString()?.trim().orEmpty()
                if (v.isNotEmpty()) onOk(v) else Toast.makeText(this, "Valor vazio.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun promptNumber(title: String, default: String, onOk: (Long) -> Unit) {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(default)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val v = input.text?.toString()?.toLongOrNull()
                if (v != null && v >= 0) onOk(v) else Toast.makeText(this, "Número inválido.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun renderSteps() {
        stepsContainer.removeAllViews()
        if (steps.isEmpty()) {
            val tv = TextView(this).apply { text = "Nenhum passo. Adicione um passo ou capture um ponto." }
            stepsContainer.addView(tv)
            return
        }
        steps.forEachIndexed { index, step ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 16, 0, 16)
            }
            val title = TextView(this).apply {
                text = "${index + 1}. ${step.name ?: "Passo"}"
                textSize = 15f
            }
            val detail = TextView(this).apply {
                text = describeStep(step)
                textSize = 12f
            }
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val btnCapture = Button(this).apply {
                text = "Capturar"
                visibility = if (step.action is Action.TapPoint) View.VISIBLE else View.GONE
                setOnClickListener { captureForStep(index) }
            }
            val btnEdit = Button(this).apply {
                text = "Editar"
                setOnClickListener { showEditStepDialog(index) }
            }
            val btnUp = Button(this).apply {
                text = "↑"
                isEnabled = index > 0
                setOnClickListener {
                    if (index > 0) {
                        val s = steps.removeAt(index)
                        steps.add(index - 1, s)
                        renderSteps()
                    }
                }
            }
            val btnDown = Button(this).apply {
                text = "↓"
                isEnabled = index < steps.lastIndex
                setOnClickListener {
                    if (index < steps.lastIndex) {
                        val s = steps.removeAt(index)
                        steps.add(index + 1, s)
                        renderSteps()
                    }
                }
            }
            val btnDelete = Button(this).apply {
                text = "Excluir"
                setOnClickListener {
                    steps.removeAt(index)
                    renderSteps()
                }
            }
            actions.addView(btnCapture)
            actions.addView(btnEdit)
            actions.addView(btnUp)
            actions.addView(btnDown)
            actions.addView(btnDelete)
            row.addView(title)
            row.addView(detail)
            row.addView(actions)
            stepsContainer.addView(row)
        }
    }

    private fun showEditStepDialog(index: Int) {
        val step = steps.getOrNull(index) ?: return
        val options = arrayOf("Tornar condição: Nenhuma", "Tornar condição: Delay", "Tornar condição: Texto aparece", "Trocar ação: Tap ponto", "Trocar ação: Tap nó por texto", "Trocar ação: Global")
        AlertDialog.Builder(this)
            .setTitle("Editar passo ${index + 1}")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> { steps[index] = step.copy(condition = Condition.None); renderSteps() }
                    1 -> promptNumber("Delay (ms)", ((step.condition as? Condition.Delay)?.ms ?: 1000).toString()) { ms ->
                        steps[index] = steps[index].copy(condition = Condition.Delay(ms)); renderSteps()
                    }
                    2 -> promptText("Texto a aguardar") { text ->
                        steps[index] = steps[index].copy(condition = Condition.TextAppear(TextQuery(text))); renderSteps()
                    }
                    3 -> { steps[index] = step.copy(action = Action.TapPoint(0.5f, 0.5f)); renderSteps(); captureForStep(index) }
                    4 -> promptText("Texto do nó") { text ->
                        steps[index] = step.copy(action = Action.TapNode(TextQuery(text))); renderSteps()
                    }
                    5 -> {
                        val kinds = GlobalKind.values()
                        AlertDialog.Builder(this).setTitle("Global").setItems(arrayOf("BACK","HOME","NOTIFICATIONS")) { _, k ->
                            steps[index] = steps[index].copy(action = Action.Global(kinds[k])); renderSteps()
                        }.show()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun describeStep(step: Step): String {
        val cond = when (val c = step.condition) {
            Condition.None -> "sem condição"
            is Condition.Delay -> "delay ${c.ms}ms"
            is Condition.TextAppear -> "aguardar texto \"${c.query.value}\""
            is Condition.TextDisappear -> "aguardar sumir \"${c.query.value}\""
        }
        val act = when (val a = step.action) {
            is Action.TapPoint -> "tap (%.3f, %.3f)".format(a.xPct, a.yPct)
            is Action.TapNode -> "tap nó \"${a.query.value}\""
            is Action.Swipe -> "swipe"
            is Action.Global -> "global ${a.kind}"
            is Action.IfElse -> "If/Else (${a.branches.size} ramos${if (a.elseSteps.isNotEmpty()) " + Else" else ""})"
        }
        return "Condição: $cond | Ação: $act"
    }

    private fun saveMacro() {
        val name = nameInput.text?.toString()?.trim().orEmpty()
        val pkg = packageInput.text?.toString()?.trim().orEmpty()
        val trigger = if (triggerSpinner.selectedItemPosition == 1) {
            val t = triggerTextInput.text?.toString()?.trim().orEmpty()
            Trigger.OnTextAppear(TextQuery(t))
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
                Toast.makeText(this, "Macro salva.", Toast.LENGTH_SHORT).show()
                finish()
            }
            is SaveResult.WarnButSaved -> {
                container.prefsStore.setSelectedMacroId(macro.id)
                Toast.makeText(this, "Salva com aviso: ${result.warning}", Toast.LENGTH_LONG).show()
                finish()
            }
            is SaveResult.LimitReached -> {
                Toast.makeText(this, "Limite de macros atingido (${result.max}).", Toast.LENGTH_LONG).show()
            }
            is SaveResult.Invalid -> {
                Toast.makeText(this, "Inválida: ${result.reason}", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        const val EXTRA_MACRO_ID = "macro_id"
        const val EXTRA_TARGET_PACKAGE = "target_package"
    }
}