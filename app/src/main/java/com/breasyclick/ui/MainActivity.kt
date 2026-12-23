package com.breasyclick.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.breasyclick.App
import com.breasyclick.BuildConfig
import com.breasyclick.R
import com.breasyclick.ads.RewardedAdManager
import com.breasyclick.data.LogStore
import com.breasyclick.engine.MonitorController
import com.breasyclick.engine.RunState
import com.breasyclick.engine.StartResult
import com.breasyclick.model.Macro
import com.breasyclick.model.Plan
import com.breasyclick.model.Trigger
import com.breasyclick.overlay.OverlayService
import com.breasyclick.service.AutomationAccessibilityService
import com.breasyclick.util.Apps
import com.breasyclick.util.StepDescriber
import com.breasyclick.util.StepTree
import com.breasyclick.util.applySystemBarInsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var mainScroll: ScrollView
    private lateinit var statusPermissions: TextView
    private lateinit var statusMacros: TextView
    private lateinit var statusEngine: TextView
    private lateinit var macrosList: LinearLayout
    private lateinit var switchDebugPaid: Switch
    private lateinit var switchDebugPlus: Switch
    private lateinit var txtMonitorStatus: TextView
    private lateinit var btnMonitorToggle: Button
    private lateinit var cardDraft: View
    private lateinit var txtDraftTitle: TextView
    private lateinit var txtDraftInfo: TextView

    private lateinit var rewardedAds: RewardedAdManager
    private var pendingRunAfterReward: Macro? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* A notificação é opcional; o painel funciona sem ela. */ }

    private val container get() = (application as App).container

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val auth = (application as App).container.authRepository
        if (!auth.isLoggedIn()) {
            startActivity(Intent(this, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            })
            finish()
            return
        }
        setContentView(R.layout.activity_main)
        applySystemBarInsets(findViewById(R.id.mainRoot))

        mainScroll = findViewById(R.id.mainScroll)
        findViewById<Button>(R.id.btnLogout).setOnClickListener {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { container.authRepository.logout() }
                container.engine.stop()
                container.monitorController.stop()
                startActivity(Intent(this@MainActivity, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                })
                finish()
            }
        }
        statusPermissions = findViewById(R.id.statusPermissions)
        statusMacros = findViewById(R.id.statusMacros)
        statusEngine = findViewById(R.id.statusEngine)
        macrosList = findViewById(R.id.macrosList)
        switchDebugPaid = findViewById(R.id.switchDebugPaid)
        switchDebugPlus = findViewById(R.id.switchDebugPlus)
        txtMonitorStatus = findViewById(R.id.txtMonitorStatus)
        btnMonitorToggle = findViewById(R.id.btnMonitorToggle)
        cardDraft = findViewById(R.id.cardDraft)
        txtDraftTitle = findViewById(R.id.txtDraftTitle)
        txtDraftInfo = findViewById(R.id.txtDraftInfo)

        switchDebugPaid.visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE
        switchDebugPaid.isChecked = container.prefsStore.isDebugPaid()
        switchDebugPaid.setOnCheckedChangeListener { _, isChecked ->
            container.prefsStore.setDebugPaid(isChecked)
            container.refreshPlan()
            Toast.makeText(this, if (isChecked) "Plano PRO (debug) ativo" else "Plano FREE ativo", Toast.LENGTH_SHORT).show()
            refreshStatus()
        }

        switchDebugPlus.visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE
        switchDebugPlus.isChecked = container.prefsStore.isDebugPlus()
        switchDebugPlus.setOnCheckedChangeListener { _, isChecked ->
            container.prefsStore.setDebugPlus(isChecked)
            container.refreshPlan()
            if (!isChecked) container.monitorController.stop()
            Toast.makeText(this, if (isChecked) "Plano Plus (debug) ativo" else "Plano Plus desativado", Toast.LENGTH_SHORT).show()
            refreshStatus()
        }

        findViewById<Button>(R.id.btnTemplates).setOnClickListener {
            startActivity(Intent(this, TemplatePickerActivity::class.java))
        }
        btnMonitorToggle.setOnClickListener { toggleMonitor() }
        findViewById<Button>(R.id.btnTestScreenRead).setOnClickListener {
            showScreenReadTester()
        }
        findViewById<Button>(R.id.btnViewVars).setOnClickListener {
            showVariablesDialog()
        }

        findViewById<Button>(R.id.btnPermissions).setOnClickListener {
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
        }

        findViewById<Button>(R.id.btnNewMacro).setOnClickListener {
            openNewRoutine()
        }

        val sectionMoreOptions = findViewById<View>(R.id.sectionMoreOptions)
        val btnMoreOptions = findViewById<Button>(R.id.btnMoreOptions)
        btnMoreOptions.setOnClickListener {
            val show = sectionMoreOptions.visibility != View.VISIBLE
            sectionMoreOptions.visibility = if (show) View.VISIBLE else View.GONE
            btnMoreOptions.text = if (show) "Ocultar opções" else "Mais opções"
            if (show) mainScroll.post { mainScroll.smoothScrollTo(0, btnMoreOptions.top) }
        }

        findViewById<Button>(R.id.navHome).setOnClickListener {
            mainScroll.smoothScrollTo(0, 0)
        }
        findViewById<Button>(R.id.navMacros).setOnClickListener {
            mainScroll.post { mainScroll.smoothScrollTo(0, findViewById<View>(R.id.macrosList).top) }
        }
        findViewById<Button>(R.id.navSettings).setOnClickListener {
            sectionMoreOptions.visibility = View.VISIBLE
            btnMoreOptions.text = "Ocultar opções"
            mainScroll.post { mainScroll.smoothScrollTo(0, btnMoreOptions.top) }
        }
        findViewById<Button>(R.id.navAbout).setOnClickListener {
            showAboutDialog()
        }

        findViewById<Button>(R.id.btnDraftContinue).setOnClickListener {
            if (container.draftStore.draft() != null) {
                startActivity(Intent(this, MacroEditorActivity::class.java))
            }
        }
        findViewById<Button>(R.id.btnDraftDiscard).setOnClickListener {
            BigDialogs.confirm(
                this,
                "Descartar o rascunho?",
                "As ações da rotina em edição serão perdidas.",
                "Descartar"
            ) {
                container.draftStore.discard()
                refreshStatus()
            }.show()
        }

        findViewById<Button>(R.id.btnExportJson).setOnClickListener {
            val json = container.macroRepository.exportAllJson()
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("BR Easy Click Macros", json))
            Toast.makeText(this, "Rotinas copiadas para a área de transferência!", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnImportJson).setOnClickListener {
            val input = android.widget.EditText(this).apply {
                hint = "Cole aqui o texto (JSON) das rotinas"
                minLines = 4
            }
            AlertDialog.Builder(this)
                .setTitle("Importar rotinas")
                .setView(input)
                .setPositiveButton("Importar") { _, _ ->
                    val raw = input.text?.toString().orEmpty()
                    runCatching { container.macroRepository.importFromJson(raw) }
                        .onSuccess { count ->
                            Toast.makeText(this, "$count rotina(s) importada(s)!", Toast.LENGTH_SHORT).show()
                            refreshStatus()
                        }
                        .onFailure { err ->
                            Toast.makeText(this, "Texto inválido: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        findViewById<Button>(R.id.btnStartOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Libere a permissão do botão flutuante primeiro.", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this, PermissionOnboardingActivity::class.java))
                return@setOnClickListener
            }
            requestNotificationsIfNeeded()
            OverlayService.start(this)
        }

        findViewById<Button>(R.id.btnShowLogs).setOnClickListener { showDiagnostics() }

        findViewById<Button>(R.id.btnClearLogs).setOnClickListener {
            LogStore.clear()
            Toast.makeText(this, "Diagnóstico limpo.", Toast.LENGTH_SHORT).show()
        }

        rewardedAds = RewardedAdManager(this)
        rewardedAds.preload()

        observeEngine()
        observeDraft()
        observeMonitor()
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { container.entitlementStore.refresh() }
            container.refreshPlan()
            refreshStatus()
        }
    }

    private fun showPlusPaywall() {
        AlertDialog.Builder(this)
            .setTitle("Plano Plus")
            .setMessage(
                "Templates configuráveis, variáveis, decisão por regra e modo monitor (180s) " +
                    "estão disponíveis no plano Plus."
            )
            .setPositiveButton("OK", null)
            .apply {
                if (BuildConfig.DEBUG) {
                    setNeutralButton("Ativar Plus (debug)") { _, _ ->
                        container.prefsStore.setDebugPlus(true)
                        container.refreshPlan()
                        refreshStatus()
                    }
                }
            }
            .show()
    }

    private fun toggleMonitor() {
        val mc = container.monitorController
        if (mc.state.value !is MonitorController.State.Off) {
            mc.stop()
            refreshStatus()
            return
        }
        if (container.effectivePlan() != Plan.PLUS) {
            showPlusPaywall()
            return
        }
        val config = mc.savedConfig()
        if (config != null) {
            mc.start(config).onFailure { Toast.makeText(this, it.message, Toast.LENGTH_LONG).show() }
            refreshStatus()
            return
        }
        // Sem template aplicado: oferece o catálogo para escolher o modelo.
        Toast.makeText(this, "Aplique um modelo em Modelos / Plus primeiro.", Toast.LENGTH_LONG).show()
        startActivity(Intent(this, TemplatePickerActivity::class.java))
    }

    /**
     * Abre uma rotina nova. Se já houver uma em edição, deixa o usuário continuar
     * ou descartar — o rascunho agora é compartilhado com o painel flutuante.
     */
    private fun openNewRoutine(requireOverlay: Boolean = true) {
        if (requireOverlay && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Libere a permissão do botão flutuante primeiro.", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            return
        }

        val draft = container.draftStore.draft()
        if (draft != null && draft.steps.isNotEmpty()) {
            BigDialogs.choices(
                this,
                "Você tem uma rotina em edição",
                listOf(
                    BigDialogs.Choice(
                        "Continuar a rotina",
                        draft.name.ifBlank {
                            "${StepTree.flattenSteps(draft.steps).size} ação(ões)"
                        }
                    ) {
                        startActivity(Intent(this, MacroEditorActivity::class.java))
                    },
                    BigDialogs.Choice(
                        "Começar uma nova",
                        "A rotina em edição será descartada"
                    ) {
                        container.draftStore.discard()
                        container.draftStore.startNew()
                        container.prefsStore.setSelectedMacroId(null)
                        startActivity(Intent(this, MacroEditorActivity::class.java))
                    }
                )
            ).show()
            return
        }

        container.draftStore.startNew()
        container.prefsStore.setSelectedMacroId(null)
        startActivity(Intent(this, MacroEditorActivity::class.java))
    }

    /** Abre uma rotina salva, confirmando antes se houver outro rascunho em andamento. */
    private fun openRoutineForEdit(macro: Macro) {
        val draft = container.draftStore.draft()
        if (draft != null && draft.id != macro.id && draft.steps.isNotEmpty()) {
            BigDialogs.confirm(
                this,
                "Descartar a rotina em edição?",
                "\"${draft.name.ifBlank { "Rotina em edição" }}\" ainda não foi salva.",
                "Descartar e editar"
            ) {
                if (!container.draftStore.load(macro.id)) {
                    BigDialogs.toast(this, "Esta rotina não existe mais.")
                    refreshStatus()
                    return@confirm
                }
                startActivity(
                    Intent(this, MacroEditorActivity::class.java)
                        .putExtra(MacroEditorActivity.EXTRA_MACRO_ID, macro.id)
                )
            }.show()
            return
        }
        if (draft?.id != macro.id && !container.draftStore.load(macro.id)) {
            BigDialogs.toast(this, "Esta rotina não existe mais.")
            refreshStatus()
            return
        }
        startActivity(
            Intent(this, MacroEditorActivity::class.java)
                .putExtra(MacroEditorActivity.EXTRA_MACRO_ID, macro.id)
        )
    }

    private fun refreshStatus() {
        val acc = isAccessibilityEnabled()
        val overlay = Settings.canDrawOverlays(this)

        val missing = buildList {
            if (!acc) add("Acessibilidade")
            if (!overlay) add("Botão flutuante")
        }
        statusPermissions.text = if (missing.isEmpty()) {
            "✓ Permissões configuradas e prontas"
        } else {
            "Falta liberar: ${missing.joinToString(" e ")}"
        }
        statusPermissions.setBackgroundResource(
            if (missing.isEmpty()) R.drawable.bg_pill_green else R.drawable.bg_banner_warning
        )
        statusPermissions.setTextColor(
            ContextCompat.getColor(
                this,
                if (missing.isEmpty()) R.color.success_text else R.color.warning_text
            )
        )
        statusPermissions.setOnClickListener {
            if (missing.isNotEmpty()) {
                startActivity(Intent(this, PermissionOnboardingActivity::class.java))
            }
        }

        val macros = container.macroRepository.all()
        val selected = container.prefsStore.getSelectedMacroId()
        val plan = container.effectivePlan()
        val remaining = container.dailyCounter.remainingToday(plan)
        val planLabel = when (plan) {
            Plan.FREE -> "Grátis"
            Plan.PRO -> "PRO"
            Plan.PLUS -> "PLUS"
        }
        statusMacros.text = "Plano: $planLabel · ${macros.size} rotina(s) · $remaining execuções hoje"
        txtMonitorStatus.text = when (val ms = container.monitorController.state.value) {
            is MonitorController.State.Running ->
                "Monitor ativo · ${ms.config.intervalMs / 1000}s · ${ms.lastNote.ifBlank { "aguardando" }}"
            is MonitorController.State.Error -> "Monitor: ${ms.reason}"
            MonitorController.State.Off -> "Monitor: desligado (Plus)"
        }
        btnMonitorToggle.text = if (container.monitorController.state.value is MonitorController.State.Off) {
            "Iniciar monitor"
        } else {
            "Parar monitor"
        }
        val varCount = container.prefsStore.getAllVars().size
        findViewById<Button>(R.id.btnViewVars).text = "Variáveis ($varCount)"

        renderDraftCard()
        renderMacros(macros, selected)
    }

    private fun renderDraftCard() {
        val draft = container.draftStore.draft()
        val hasContent = draft != null && draft.steps.isNotEmpty()
        cardDraft.visibility = if (hasContent) View.VISIBLE else View.GONE
        if (draft == null || !hasContent) return

        txtDraftTitle.text = draft.name.ifBlank { "Rotina em edição" }
        val app = if (draft.targetPackage.isNotBlank()) {
            Apps.label(packageManager, draft.targetPackage)
        } else {
            "Aplicativo não escolhido"
        }
        txtDraftInfo.text = "$app • ${StepTree.flattenSteps(draft.steps).size} ação(ões)"
    }

    private fun renderMacros(macros: List<Macro>, selectedId: String?) {
        macrosList.removeAllViews()
        if (macros.isEmpty()) {
            macrosList.addView(
                TextView(this).apply {
                    text = getString(R.string.label_no_macros)
                    textSize = 16f
                    setPadding(0, BigDialogs.dp(this@MainActivity, 8), 0, 0)
                }
            )
            return
        }

        val pm = packageManager
        val inflater = LayoutInflater.from(this)

        macros.forEach { macro ->
            val item = inflater.inflate(R.layout.item_macro, macrosList, false)

            val editingDraft = container.draftStore.draft()
            val editingThis = editingDraft?.id == macro.id
            val unsaved = editingThis && container.draftStore.isDirty()
            item.findViewById<TextView>(R.id.txtMacroTitle).text = when {
                unsaved -> "${macro.name} (editando)"
                editingThis -> macro.name
                macro.id == selectedId -> "✓ ${macro.name}"
                else -> macro.name
            }

            val actions = StepTree.flattenSteps(macro.steps).count { it.enabled }
            val status = if (macro.enabled) "Ativa" else "Pausada"
            item.findViewById<TextView>(R.id.txtMacroSubtitle).text =
                "${Apps.label(pm, macro.targetPackage)} · $actions ação(ões) · $status\n" +
                "Início: ${StepDescriber.triggerLabel(macro.startTrigger)} · ${StepDescriber.repeatLabel(macro.repeat)}"
            Apps.icon(pm, macro.targetPackage)?.let {
                item.findViewById<ImageView>(R.id.imgMacroApp).setImageDrawable(it)
            }

            item.findViewById<Button>(R.id.btnRunMacro).setOnClickListener { runMacro(macro) }

            item.findViewById<Button>(R.id.btnEditMacro).setOnClickListener {
                openRoutineForEdit(macro)
            }

            item.findViewById<Button>(R.id.btnDeleteMacro).setOnClickListener {
                BigDialogs.confirm(
                    this,
                    "Excluir rotina?",
                    "\"${macro.name}\" será removida do aparelho.",
                    "Excluir"
                ) {
                    container.macroRepository.delete(macro.id)
                    if (container.prefsStore.getSelectedMacroId() == macro.id) {
                        container.prefsStore.setSelectedMacroId(null)
                    }
                    if (container.draftStore.draft()?.id == macro.id) {
                        container.draftStore.discard()
                    }
                    refreshStatus()
                }.show()
            }

            macrosList.addView(item)
        }
    }

    private fun runMacro(macro: Macro) {
        container.prefsStore.setSelectedMacroId(macro.id)

        when (val result = container.engine.startOrArm(macro)) {
            StartResult.Started -> {
                val trigger = macro.startTrigger
                val message = when (trigger) {
                    is Trigger.OnTextAppear -> "Aguardando o texto \"${trigger.query.value}\" aparecer..."
                    Trigger.Manual -> "Rotina iniciada! Abrindo o app da rotina..."
                }
                BigDialogs.toast(this, message)
                if (trigger == Trigger.Manual) launchTarget(macro)
                moveTaskToBack(true)
            }
            is StartResult.LimitReached -> {
                if (result.canWatchReward) {
                    offerReward(macro)
                } else {
                    BigDialogs.toast(this, "Limite de hoje atingido. Volte amanhã ou vire PRO.")
                }
            }
            StartResult.ServiceNotReady ->
                BigDialogs.toast(this, "Ative a Acessibilidade do BR Easy Click nas configurações.")
            is StartResult.Invalid ->
                BigDialogs.toast(this, "Não foi possível iniciar: ${result.reason}")
        }
        refreshStatus()
    }

    /**
     * Abre o app da rotina. Sem isso o usuário teria que procurar o app em
     * poucos segundos antes da automação desistir.
     */
    private fun launchTarget(macro: Macro): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(macro.targetPackage) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching { startActivity(intent) }.isSuccess
    }

    private fun offerReward(macro: Macro) {
        AlertDialog.Builder(this)
            .setTitle(R.string.reward_title)
            .setMessage(R.string.reward_message)
            .setPositiveButton(R.string.reward_watch) { _, _ -> watchReward(macro) }
            .setNegativeButton(R.string.reward_not_now, null)
            .show()
    }

    /**
     * Mostra o anúncio e só executa a rotina depois que ele for fechado
     * (evita que a automação toque por cima do anúncio).
     */
    private fun watchReward(macro: Macro) {
        pendingRunAfterReward = macro
        rewardedAds.show(
            onReward = {
                container.dailyCounter.grantReward()
                BigDialogs.toast(this, getString(R.string.reward_granted))
            },
            onClosed = { earned ->
                val pending = pendingRunAfterReward
                pendingRunAfterReward = null
                if (earned && pending != null) {
                    refreshStatus()
                    runMacro(pending)
                } else if (!earned) {
                    BigDialogs.toast(this, getString(R.string.reward_not_earned))
                }
            },
            onUnavailable = { message ->
                pendingRunAfterReward = null
                BigDialogs.toast(this, message)
            }
        )
    }

    private fun observeEngine() {
        val engine = container.engine
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                engine.state.collect { state ->
                    statusEngine.text = renderState(state)
                    if (state is RunState.Completed || state is RunState.Stopped || state is RunState.Error) {
                        refreshStatus()
                    }
                }
            }
        }
    }

    private fun observeDraft() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.draftStore.state.collect { renderDraftCard() }
            }
        }
    }

    private fun observeMonitor() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.monitorController.state.collect { refreshStatus() }
            }
        }
    }

    private fun renderState(state: RunState): String = when (state) {
        RunState.Idle -> "Pronto"
        is RunState.Armed -> "Aguardando"
        is RunState.Running -> "Rodando: ${state.stepLabel.ifBlank { "#${state.stepIndex + 1}" }}"
        is RunState.Paused -> "Pausada"
        is RunState.Completed -> "Concluída"
        is RunState.Stopped -> "Parada"
        is RunState.Error.Timeout -> "Timeout"
        is RunState.Error.ServiceLost -> "Sem serviço"
        is RunState.Error.GestureFailed -> "Erro"
        is RunState.Error.TargetNotForeground -> "App fechado"
        is RunState.Error.AccessibilityLost -> "Sem acessibilidade"
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.name == AutomationAccessibilityService::class.java.name }
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * Mostra os últimos gestos disparados (coordenada e resultado). Serve para
     * descobrir se o toque foi enviado e para onde, quando um app não reage.
     */
    private fun showDiagnostics() {
        AlertDialog.Builder(this)
            .setTitle("Painel de Controle & Decisões")
            .setItems(
                arrayOf(
                    "Decisões recentes (regras, variáveis, webhook)",
                    "Variáveis salvas (ver, editar, zerar)",
                    "Diagnóstico técnico (todos os toques)"
                )
            ) { _, which ->
                when (which) {
                    0 -> showLogViewer(onlyDecisions = true)
                    1 -> showVariablesDialog()
                    2 -> showLogViewer(onlyDecisions = false)
                }
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun showLogViewer(onlyDecisions: Boolean) {
        val entries = LogStore.entries()
            .let { list -> if (onlyDecisions) list.filter { it.tag == "Decisão" } else list }
            .takeLast(150)
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val text = if (entries.isEmpty()) {
            if (onlyDecisions) {
                "Nenhuma decisão registrada ainda. Execute uma rotina com leitura de tela, variáveis ou regras."
            } else {
                "Nenhum registro ainda. Execute uma rotina e volte aqui."
            }
        } else {
            entries.joinToString("\n") { entry ->
                if (onlyDecisions) "${formatter.format(Date(entry.ts))} • ${entry.msg}"
                else "${formatter.format(Date(entry.ts))} [${entry.level}] ${entry.tag}: ${entry.msg}"
            }
        }
        val body = TextView(this).apply {
            this.text = text
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
        }
        val scroll = ScrollView(this).apply { addView(body) }
        AlertDialog.Builder(this)
            .setTitle(if (onlyDecisions) "Decisões recentes" else "Diagnóstico — últimos toques")
            .setView(scroll)
            .setPositiveButton("OK", null)
            .setNeutralButton("Copiar") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Diagnóstico", text))
                Toast.makeText(this, "Copiado.", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showScreenReadTester() {
        val bridge = com.breasyclick.service.BridgeRegistry.current
        if (bridge == null || !com.breasyclick.service.BridgeRegistry.isConnected.value) {
            BigDialogs.toast(this, "Ative a Acessibilidade do BR Easy Click primeiro para testar a leitura.")
            return
        }
        val texts = bridge.captureScreenTexts()
        val vars = container.prefsStore.getAllVars().toSortedMap()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = BigDialogs.dp(this@MainActivity, 18)
            setPadding(pad, BigDialogs.dp(this@MainActivity, 10), pad, BigDialogs.dp(this@MainActivity, 8))
        }

        val summary = TextView(this).apply {
            text = if (texts.isNotEmpty()) {
                "✓ Leitura funcionando! ${texts.size} texto(s) capturado(s) da tela agora."
            } else {
                "Nenhum texto capturado desta tela. Abra o aplicativo alvo e tente novamente."
            }
            textSize = 14.5f
            setTextColor(
                ContextCompat.getColor(
                    this@MainActivity,
                    if (texts.isNotEmpty()) R.color.success_text else R.color.warning_text
                )
            )
            setBackgroundResource(
                if (texts.isNotEmpty()) R.drawable.bg_pill_green else R.drawable.bg_banner_warning
            )
            setPadding(
                BigDialogs.dp(this@MainActivity, 12),
                BigDialogs.dp(this@MainActivity, 8),
                BigDialogs.dp(this@MainActivity, 12),
                BigDialogs.dp(this@MainActivity, 8)
            )
        }
        box.addView(summary)

        box.addView(TextView(this).apply {
            text = "Variáveis salvas agora (${vars.size})"
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setPadding(0, BigDialogs.dp(this@MainActivity, 14), 0, BigDialogs.dp(this@MainActivity, 4))
        })
        box.addView(TextView(this).apply {
            text = if (vars.isEmpty()) {
                "(Nenhuma variável salva ainda — execute uma ação 'Ler texto da tela' ou 'Definir variável'.)"
            } else {
                vars.entries.joinToString("\n") { (k, v) -> "• {$k} = \"$v\"" }
            }
            textSize = 13.5f
            typeface = Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setBackgroundResource(R.drawable.bg_input)
            setPadding(
                BigDialogs.dp(this@MainActivity, 12),
                BigDialogs.dp(this@MainActivity, 10),
                BigDialogs.dp(this@MainActivity, 12),
                BigDialogs.dp(this@MainActivity, 10)
            )
        })

        if (texts.isNotEmpty()) {
            box.addView(TextView(this).apply {
                text = "Textos lidos da tela (primeiros 20)"
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                setPadding(0, BigDialogs.dp(this@MainActivity, 14), 0, BigDialogs.dp(this@MainActivity, 4))
            })
            val preview = texts.take(20).joinToString("\n") { "• $it" }
            box.addView(TextView(this).apply {
                text = preview
                textSize = 13f
                setTextIsSelectable(true)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                setBackgroundResource(R.drawable.bg_input)
                setPadding(
                    BigDialogs.dp(this@MainActivity, 12),
                    BigDialogs.dp(this@MainActivity, 10),
                    BigDialogs.dp(this@MainActivity, 12),
                    BigDialogs.dp(this@MainActivity, 10)
                )
            })
        }

        val scroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle("Teste de leitura e variáveis")
            .setView(scroll)
            .setPositiveButton("OK", null)
            .setNeutralButton("Editar variáveis") { _, _ -> showVariablesDialog() }
            .show()
    }

    private fun showVariablesDialog() {
        val vars = container.prefsStore.getAllVars().toSortedMap()
        val choices = mutableListOf<BigDialogs.Choice>()
        vars.forEach { (k, v) ->
            choices += BigDialogs.Choice("{$k} = \"$v\"", "Toque para editar ou apagar") {
                AlertDialog.Builder(this)
                    .setTitle("Variável {$k}")
                    .setItems(arrayOf("Editar valor", "Apagar variável")) { _, which ->
                        if (which == 0) {
                            BigDialogs.promptText(this, "Novo valor para {$k}", "", v, allowEmpty = true) { nv ->
                                container.prefsStore.setVar(k, nv)
                                BigDialogs.toast(this, "Atualizado: {$k} = \"$nv\"")
                                showVariablesDialog()
                            }.show()
                        } else {
                            container.prefsStore.setVar(k, null)
                            BigDialogs.toast(this, "Variável {$k} removida.")
                            showVariablesDialog()
                        }
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }
        choices += BigDialogs.Choice("＋ Nova variável", "Criar manualmente") {
            PlusActionDialogs.promptSetVariable(this) { action ->
                container.prefsStore.setVar(action.name, action.value)
                BigDialogs.toast(this, "Criada: {${action.name}} = \"${action.value}\"")
                showVariablesDialog()
            }
        }
        BigDialogs.choices(
            this,
            if (vars.isEmpty()) "Variáveis (nenhuma salva ainda)" else "Variáveis (${vars.size})",
            choices
        ).show()
    }

    private fun showAboutDialog() {
        val statusText = when (container.effectivePlan()) {
            Plan.PLUS -> "Plano: PLUS (acesso completo + monitor)"
            Plan.PRO -> "Plano: PRO (20 rotinas / execuções ilimitadas)"
            Plan.FREE -> "Plano: Grátis (5 rotinas / 5 execuções por dia)"
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Sobre o BR Easy Click")
            .setMessage(
                "Versão ${BuildConfig.VERSION_NAME}\n\n$statusText\n\n" +
                    "Automação de toques por rotina, feita para facilitar o dia a dia.\n\n" +
                    "Privacidade: o diagnóstico e os textos lidos ficam apenas neste aparelho."
            )
            .setPositiveButton("OK", null)
            .setNegativeButton("Planos / Restaurar") { _, _ -> showSubscriptionDialog() }
            .setNeutralButton(if (BuildConfig.DEBUG) "Código / Conta" else "Excluir conta") { _, _ ->
                if (BuildConfig.DEBUG) showProOrAccountDialog() else confirmDeleteAccount()
            }
        builder.show()
    }

    private fun showSubscriptionDialog() {
        val options = arrayOf(
            "Assinar PRO mensal",
            "Assinar PRO anual",
            "Restaurar compras"
        )
        AlertDialog.Builder(this)
            .setTitle("Planos BR Easy Click")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> container.billingManager.launchSubscription(
                        this,
                        com.breasyclick.billing.BillingManager.SKU_MONTHLY
                    ) { msg -> BigDialogs.toast(this, msg) }
                    1 -> container.billingManager.launchSubscription(
                        this,
                        com.breasyclick.billing.BillingManager.SKU_YEARLY
                    ) { msg -> BigDialogs.toast(this, msg) }
                    2 -> {
                        container.billingManager.refreshPurchases()
                        BigDialogs.toast(this, "Verificando assinaturas...")
                    }
                }
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun showProOrAccountDialog() {
        AlertDialog.Builder(this)
            .setTitle("Opções")
            .setItems(arrayOf("Código de acesso (debug)", "Excluir conta")) { _, which ->
                if (which == 0) showProCodeDialog() else confirmDeleteAccount()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmDeleteAccount() {
        BigDialogs.confirm(
            this,
            "Excluir conta?",
            "Sua conta e sessão neste dispositivo serão removidas permanentemente.",
            "Excluir conta"
        ) {
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    container.authRepository.requestAccountDeletion()
                }
                res.onSuccess {
                    container.engine.stop()
                    container.monitorController.stop()
                    startActivity(Intent(this@MainActivity, LoginActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    })
                    finish()
                }.onFailure { err ->
                    BigDialogs.toast(this@MainActivity, "Não foi possível excluir: ${err.message}")
                }
            }
        }.show()
    }

    private fun showProCodeDialog() {
        BigDialogs.promptText(
            this,
            "Ativar versão PRO",
            "Digite o código (ex: CC-090526)",
            ""
        ) { code ->
            val (ok, msg) = container.prefsStore.activateProCode(code)
            BigDialogs.toast(this, msg)
            if (ok) refreshStatus()
        }.show()
    }
}
