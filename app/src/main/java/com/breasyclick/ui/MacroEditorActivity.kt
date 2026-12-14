package com.breasyclick.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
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
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.GlobalKind
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.Trigger
import com.breasyclick.overlay.OverlayService
import com.breasyclick.util.Apps
import com.breasyclick.util.MacroValidator
import com.breasyclick.util.StepDescriber
import com.breasyclick.util.applySystemBarInsets
import kotlinx.coroutines.launch

class MacroEditorActivity : AppCompatActivity() {

    private lateinit var nameInput: EditText
    private lateinit var packageInput: EditText
    private lateinit var triggerSpinner: Spinner
    private lateinit var triggerTextInput: EditText
    private lateinit var intervalButton: Button
    private lateinit var repeatButton: Button
    private lateinit var stepsContainer: LinearLayout
    private lateinit var statusText: TextView

    /** Evita que o preenchimento vindo do rascunho dispare os listeners de volta. */
    private var binding = false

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
        stepsContainer = findViewById(R.id.stepsContainer)
        statusText = findViewById(R.id.textEditorStatus)

        triggerSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Quando eu apertar ▶", "Quando aparecer um texto")
        )
        intervalButton.setOnClickListener { showIntervalDialog() }
        repeatButton.setOnClickListener { showRepeatDialog() }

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
            if (draftStore.draft()?.id != existingId) draftStore.load(existingId)
        } else if (draftStore.draft() == null) {
            draftStore.startNew(targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE))
        }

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
                draftStore.state.collect { draft -> renderDraft(draft) }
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
        intervalButton.text = "Velocidade: ${intervalLabel(draft.intervalMs)} entre toques"
        repeatButton.text = "Repetição: ${StepDescriber.repeatLabel(draft.repeat)}"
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

        renderSteps(draft.steps)
        statusText.text = when {
            draft.steps.isEmpty() -> "Nenhuma ação ainda."
            else -> "${draft.steps.size} ação(ões) • ${intervalLabel(draft.intervalMs)} entre toques • " +
                StepDescriber.repeatLabel(draft.repeat) + "."
        }
    }

    /** Lista simples de velocidades, como nos autoclickers. */
    private fun showIntervalDialog() {
        val current = draftStore.draft()?.intervalMs ?: Macro.DEFAULT_INTERVAL_MS
        val choices = INTERVAL_VALUES.toList().zip(INTERVAL_LABELS.toList()) { ms, label ->
            BigDialogs.Choice(
                title = if (ms == nearestInterval(current)) "✓ $label" else label,
                subtitle = if (ms == 700L) "Bom para a maioria dos apps" else null
            ) {
                draftStore.setInterval(ms)
                BigDialogs.toast(this, "Velocidade: ${intervalLabel(ms)} entre toques")
            }
        }
        BigDialogs.choices(this, "Tempo entre toques", choices).show()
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
                BigDialogs.Choice("Regra \"Se...\"", "Fazer algo só se um texto aparecer") { showIfElseBuilderDialog() },
                BigDialogs.Choice("Voltar ao início", "Recomeça a rotina do primeiro clique") {
                    addStep(Step(name = "Voltar ao início", action = Action.GoToStart))
                },
                BigDialogs.Choice("Parar a rotina", "Termina tudo na hora (end)") {
                    addStep(Step(name = "Parar a rotina", action = Action.Stop))
                }
            )
        ).show()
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
        IfElseBuilder { branches, elseSteps, waitMs ->
            commitIfElse(branches, elseSteps, waitMs)
        }.start()
    }

    private fun commitIfElse(branches: List<Branch>, elseSteps: List<Step>, waitMs: Long) {
        val extra = if (elseSteps.isEmpty()) "" else " + senão"
        val waitText = if (waitMs > 0) " (espera ${waitMs / 1000}s)" else ""
        addStep(
            Step(
                name = "Regra (${branches.size} condição(ões)$extra)$waitText",
                action = Action.IfElse(
                    branches = branches.toList(),
                    elseSteps = elseSteps.toList(),
                    waitMs = waitMs
                )
            )
        )
    }

    /**
     * Construtor da regra "Se...": condição com espera opcional, várias ações no
     * ramo "se", ramo "senão" com várias ações e possibilidade de outra condição.
     */
    private inner class IfElseBuilder(
        private val onDone: (List<Branch>, List<Step>, Long) -> Unit
    ) {
        private val branches = mutableListOf<Branch>()
        private val elseSteps = mutableListOf<Step>()
        private var waitMs = 0L

        fun start() = promptCondition()

        private fun promptCondition() {
            val condSpinner = Spinner(this@MacroEditorActivity).apply {
                adapter = ArrayAdapter(
                    this@MacroEditorActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    arrayOf("Texto aparece", "Texto NÃO aparece")
                )
            }
            val condInput = EditText(this@MacroEditorActivity).apply {
                hint = "Texto da condição (ex: Aceitar)"
            }
            val waitInput = EditText(this@MacroEditorActivity).apply {
                hint = "Esperar até (segundos). 0 = olhar na hora"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            }
            val layout = LinearLayout(this@MacroEditorActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 24, 48, 8)
                addView(condSpinner)
                addView(condInput)
                if (branches.isEmpty()) addView(waitInput)
            }
            val title = if (branches.isEmpty()) "Quando..." else "Senão, quando..."
            val dialog = AlertDialog.Builder(this@MacroEditorActivity)
                .setTitle(title)
                .setView(layout)
                .setPositiveButton("Continuar", null)
                .setNegativeButton("Cancelar", null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val text = condInput.text.toString().trim()
                    if (text.isEmpty()) {
                        condInput.error = "Digite o texto da condição"
                        return@setOnClickListener
                    }
                    val condition = if (condSpinner.selectedItemPosition == 1) {
                        Condition.TextDisappear(StepDescriber.query(text))
                    } else {
                        Condition.TextAppear(StepDescriber.query(text))
                    }
                    if (branches.isEmpty()) {
                        val seconds = waitInput.text.toString().trim().toLongOrNull() ?: 0L
                        waitMs = (seconds * 1000L).coerceIn(0L, 10 * 60 * 1000L)
                    }
                    dialog.dismiss()
                    collectThenSteps(condition)
                }
            }
            dialog.show()
        }

        private fun collectThenSteps(condition: Condition) {
            val thenSteps = mutableListOf<Step>()
            collectActions(thenSteps, "Se acontecer: o que fazer?", "Se") {
                branches.add(Branch(condition = condition, steps = thenSteps.toList()))
                askFallback()
            }
        }

        private fun askFallback() {
            BigDialogs.choices(
                this@MacroEditorActivity,
                "E se a condição não acontecer?",
                listOf(
                    BigDialogs.Choice("Não fazer nada", "A rotina segue normalmente") {
                        onDone(branches, elseSteps, waitMs)
                    },
                    BigDialogs.Choice("Fazer algo no senão", "Ex.: voltar ao início da rotina") {
                        val list = mutableListOf<Step>()
                        collectActions(list, "Senão: o que fazer?", "Senão") {
                            elseSteps.addAll(list)
                            onDone(branches, elseSteps, waitMs)
                        }
                    },
                    BigDialogs.Choice("Testar outro texto antes", "Senão, se aparecer outro texto...") {
                        promptCondition()
                    }
                )
            ).show()
        }

        private fun collectActions(
            target: MutableList<Step>,
            title: String,
            prefix: String,
            onFinish: () -> Unit
        ) {
            val choices = mutableListOf<BigDialogs.Choice>()
            choices += BigDialogs.Choice("Tocar em um texto", "Ex.: botão \"Aceitar\"") {
                BigDialogs.promptText(
                    this@MacroEditorActivity,
                    "Texto para tocar",
                    "Ex.: Aceitar",
                    ""
                ) { text ->
                    target.add(
                        Step(
                            name = "$prefix: tocar em \"$text\"",
                            action = Action.TapNode(StepDescriber.query(text))
                        )
                    )
                    collectActions(target, title, prefix, onFinish)
                }.show()
            }
            choices += BigDialogs.Choice("Esperar um tempo", "Pausa antes da próxima ação") {
                BigDialogs.promptNumber(
                    this@MacroEditorActivity,
                    "Quanto tempo esperar?",
                    "Segundos (ex.: 2)",
                    2L
                ) { seconds ->
                    val ms = (seconds * 1000L).coerceAtLeast(100L)
                    target.add(Step(name = "$prefix: esperar ${seconds}s", action = Action.Wait(ms)))
                    collectActions(target, title, prefix, onFinish)
                }.show()
            }
            choices += BigDialogs.Choice("Botão do celular", "Voltar, tela inicial ou notificações") {
                showGlobalPicker { kind, label ->
                    target.add(Step(name = "$prefix: ${label.lowercase()}", action = Action.Global(kind)))
                    collectActions(target, title, prefix, onFinish)
                }
            }
            choices += BigDialogs.Choice("Voltar ao início", "Recomeça a rotina do primeiro clique") {
                target.add(Step(name = "Voltar ao início", action = Action.GoToStart))
                collectActions(target, title, prefix, onFinish)
            }
            choices += BigDialogs.Choice("Parar a rotina", "Termina tudo na hora (end)") {
                target.add(Step(name = "Parar a rotina", action = Action.Stop))
                collectActions(target, title, prefix, onFinish)
            }
            choices += BigDialogs.Choice(
                "Concluir",
                if (target.isEmpty()) "Nenhuma ação neste ramo" else "${target.size} ação(ões) adicionada(s)"
            ) { onFinish() }
            BigDialogs.choices(this@MacroEditorActivity, title, choices).show()
        }
    }

    private fun showEditStepDialog(index: Int) {
        val step = draftStore.draft()?.steps?.getOrNull(index) ?: return
        val choices = mutableListOf<BigDialogs.Choice>()

        when (val current = step.action) {
            is Action.TapPoint -> choices += BigDialogs.Choice("Marcar um novo ponto", "Abre o marcador na tela") {
                captureForStep(step.id)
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

            is Action.IfElse -> {
                val waitLabel = if (current.waitMs > 0) "${current.waitMs / 1000}s" else "na hora"
                choices += BigDialogs.Choice(
                    "Mudar a espera da condição",
                    "Hoje: $waitLabel"
                ) {
                    BigDialogs.promptNumber(
                        this,
                        "Esperar a condição por (segundos)",
                        "0 = olhar na hora",
                        current.waitMs / 1000L
                    ) { seconds ->
                        updateStep(step) {
                            it.copy(action = current.copy(waitMs = (seconds * 1000L).coerceAtLeast(0L)))
                        }
                    }.show()
                }
                choices += BigDialogs.Choice("Recriar a regra", "Apaga esta regra e cria outra") {
                    draftStore.remove(step.id)
                    showIfElseBuilderDialog()
                }
            }

            Action.Stop, Action.GoToStart -> Unit
        }

        if (choices.isEmpty()) {
            BigDialogs.toast(this, "Esta ação não pode ser editada aqui.")
            return
        }
        BigDialogs.choices(this, "Editar ação ${index + 1}", choices).show()
    }

    private fun addStep(step: Step) {
        draftStore.add(step)
    }

    private fun updateStep(original: Step, transform: (Step) -> Step) {
        draftStore.update(original.id, transform)
    }

    private fun removeStep(step: Step) {
        draftStore.remove(step.id)
    }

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

        val inflater = LayoutInflater.from(this)
        steps.forEachIndexed { index, step ->
            val item = inflater.inflate(R.layout.item_step, stepsContainer, false)
            item.findViewById<TextView>(R.id.txtStepTitle).text = "${index + 1}. ${stepTitle(step)}"
            item.findViewById<TextView>(R.id.txtStepDetail).text = StepDescriber.describe(step)

            val edit = item.findViewById<Button>(R.id.btnEditStep)
            if (step.action is Action.TapPoint) {
                edit.text = "Marcar ponto"
                edit.setOnClickListener { captureForStep(step.id) }
            } else {
                edit.text = "Editar"
                edit.setOnClickListener { showEditStepDialog(index) }
            }

            item.findViewById<Button>(R.id.btnMoveUp).apply {
                isEnabled = index > 0
                setOnClickListener {
                    val current = draftStore.draft()?.steps?.indexOfFirst { it.id == step.id } ?: -1
                    if (current > 0) draftStore.move(current, current - 1)
                }
            }
            item.findViewById<Button>(R.id.btnMoveDown).apply {
                isEnabled = index < steps.lastIndex
                setOnClickListener {
                    val current = draftStore.draft()?.steps?.indexOfFirst { it.id == step.id } ?: -1
                    if (current >= 0 && current < steps.lastIndex) draftStore.move(current, current + 1)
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
            Action.Stop -> "Parar a rotina"
            Action.GoToStart -> "Voltar ao início"
        }
    }

    private fun captureForStep(stepId: String) {
        if (draftStore.draft()?.steps?.any { it.id == stepId } != true) return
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
