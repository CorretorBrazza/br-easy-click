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
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var mainScroll: ScrollView
    private lateinit var statusPermissions: TextView
    private lateinit var statusMacros: TextView
    private lateinit var statusEngine: TextView
    private lateinit var macrosList: LinearLayout
    private lateinit var switchDebugPaid: Switch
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
        setContentView(R.layout.activity_main)
        applySystemBarInsets(findViewById(R.id.mainRoot))

        mainScroll = findViewById(R.id.mainScroll)
        statusPermissions = findViewById(R.id.statusPermissions)
        statusMacros = findViewById(R.id.statusMacros)
        statusEngine = findViewById(R.id.statusEngine)
        macrosList = findViewById(R.id.macrosList)
        switchDebugPaid = findViewById(R.id.switchDebugPaid)
        cardDraft = findViewById(R.id.cardDraft)
        txtDraftTitle = findViewById(R.id.txtDraftTitle)
        txtDraftInfo = findViewById(R.id.txtDraftInfo)

        switchDebugPaid.visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE
        switchDebugPaid.isChecked = container.prefsStore.isDebugPaid()
        switchDebugPaid.setOnCheckedChangeListener { _, isChecked ->
            container.prefsStore.setDebugPaid(isChecked)
            Toast.makeText(this, if (isChecked) "Plano PAID (debug) ativo" else "Plano FREE ativo", Toast.LENGTH_SHORT).show()
            refreshStatus()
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
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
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
            "Permissões: tudo pronto ✓"
        } else {
            "Falta liberar: ${missing.joinToString(" e ")}"
        }

        val macros = container.macroRepository.all()
        val selected = container.prefsStore.getSelectedMacroId()
        val plan = container.effectivePlan()
        val remaining = container.dailyCounter.remainingToday(plan)
        val planLabel = if (plan == Plan.PAID) "PRO" else "Grátis"
        statusMacros.text = "Plano: $planLabel · ${macros.size} rotina(s) · $remaining execuções hoje"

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
                    statusEngine.text = "Engine: ${renderState(state)}"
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

    private fun renderState(state: RunState): String = when (state) {
        RunState.Idle -> "ocioso"
        is RunState.Armed -> "armada (${state.macroId.take(8)})"
        is RunState.Running -> "executando passo ${state.stepIndex + 1} - ${state.phase}"
        is RunState.Paused -> "pausada"
        is RunState.Completed -> "concluída (${state.iterations} iterações)"
        is RunState.Stopped -> "parada"
        is RunState.Error.Timeout -> "timeout no passo ${state.stepIndex + 1}"
        is RunState.Error.ServiceLost -> "serviço de acessibilidade desconectado"
        is RunState.Error.GestureFailed -> "falha no gesto: ${state.reason}"
        is RunState.Error.TargetNotForeground -> "app alvo não estava em primeiro plano"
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
        val entries = LogStore.entries().takeLast(150)
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val text = if (entries.isEmpty()) {
            "Nenhum registro ainda. Execute uma rotina e volte aqui."
        } else {
            entries.joinToString("\n") { entry ->
                "${formatter.format(Date(entry.ts))} [${entry.level}] ${entry.tag}: ${entry.msg}"
            }
        }
        val body = TextView(this).apply {
            this.text = text
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
        }
        val scroll = ScrollView(this).apply { addView(body) }
        AlertDialog.Builder(this)
            .setTitle("Diagnóstico — últimos toques")
            .setView(scroll)
            .setPositiveButton("OK", null)
            .setNeutralButton("Copiar") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Diagnóstico", text))
                Toast.makeText(this, "Diagnóstico copiado.", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showAboutDialog() {
        val prefs = container.prefsStore
        val statusText = when {
            prefs.isLifetimePro() -> "Plano: PRO Vitalício"
            prefs.proExpiryDate() > System.currentTimeMillis() -> {
                val df = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault())
                "Plano: PRO até ${df.format(java.util.Date(prefs.proExpiryDate()))}"
            }
            else -> "Plano: Grátis (5 rotinas / 5 execuções por dia)"
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Sobre o BR Easy Click")
            .setMessage(
                "Versão ${BuildConfig.VERSION_NAME}\n\n$statusText\n\n" +
                    "Automação de toques por rotina, feita para facilitar o dia a dia."
            )
            .setPositiveButton("OK", null)

        if (BuildConfig.DEBUG) {
            builder.setNeutralButton("Código de acesso") { _, _ -> showProCodeDialog() }
        }
        builder.show()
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
