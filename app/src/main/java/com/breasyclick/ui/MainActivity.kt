package com.breasyclick.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.breasyclick.App
import com.breasyclick.R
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
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var mainScroll: ScrollView
    private lateinit var statusPermissions: TextView
    private lateinit var statusMacros: TextView
    private lateinit var statusEngine: TextView
    private lateinit var macrosList: LinearLayout
    private lateinit var switchDebugPaid: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        mainScroll = findViewById(R.id.mainScroll)
        statusPermissions = findViewById(R.id.statusPermissions)
        statusMacros = findViewById(R.id.statusMacros)
        statusEngine = findViewById(R.id.statusEngine)
        macrosList = findViewById(R.id.macrosList)
        switchDebugPaid = findViewById(R.id.switchDebugPaid)

        val container = (application as App).container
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
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Conceda a permissão de sobreposição primeiro.", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this, PermissionOnboardingActivity::class.java))
                return@setOnClickListener
            }
            container.prefsStore.setSelectedMacroId(null)
            startActivity(Intent(this, MacroEditorActivity::class.java))
        }

        findViewById<Button>(R.id.btnAdvancedOptions).setOnClickListener {
            startActivity(Intent(this, MacroEditorActivity::class.java))
        }

        findViewById<Button>(R.id.navHome).setOnClickListener {
            mainScroll.smoothScrollTo(0, 0)
        }
        findViewById<Button>(R.id.navMacros).setOnClickListener {
            mainScroll.post { mainScroll.smoothScrollTo(0, macrosList.top) }
        }
        findViewById<Button>(R.id.navSettings).setOnClickListener {
            startActivity(Intent(this, PermissionOnboardingActivity::class.java))
        }
        findViewById<Button>(R.id.navAbout).setOnClickListener {
            showAboutDialog()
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
                Toast.makeText(this, "Conceda a permissão de sobreposição primeiro.", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this, PermissionOnboardingActivity::class.java))
                return@setOnClickListener
            }
            OverlayService.start(this)
        }

        findViewById<Button>(R.id.btnClearLogs).setOnClickListener {
            LogStore.clear()
            Toast.makeText(this, "Logs limpos.", Toast.LENGTH_SHORT).show()
        }

        observeEngine()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val container = (application as App).container
        val acc = isAccessibilityEnabled()
        val overlay = Settings.canDrawOverlays(this)

        val missing = buildList {
            if (!acc) add("Acessibilidade")
            if (!overlay) add("Sobreposição")
        }
        statusPermissions.text = if (missing.isEmpty()) {
            "Permissões: tudo pronto ✔"
        } else {
            "Falta liberar: ${missing.joinToString(" e ")}"
        }

        val macros = container.macroRepository.all()
        val selected = container.prefsStore.getSelectedMacroId()
        val plan = container.effectivePlan()
        val remaining = container.dailyCounter.remainingToday(plan)
        val planLabel = if (plan == Plan.PAID) "PRO" else "Grátis"
        statusMacros.text = "Plano: $planLabel • ${macros.size} rotina(s) • $remaining execuções hoje"

        renderMacros(macros, selected)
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

        val container = (application as App).container
        val pm = packageManager
        val inflater = LayoutInflater.from(this)

        macros.forEach { macro ->
            val item = inflater.inflate(R.layout.item_macro, macrosList, false)

            item.findViewById<TextView>(R.id.txtMacroName).text =
                if (macro.id == selectedId) "${macro.name}  ✓" else macro.name

            val actions = macro.steps.count { it.enabled }
            item.findViewById<TextView>(R.id.txtMacroInfo).text =
                "${Apps.label(pm, macro.targetPackage)} • $actions ação(ões) • ${if (macro.enabled) "Ativa" else "Desativada"}"

            item.findViewById<TextView>(R.id.txtMacroTrigger).text =
                "Início: ${StepDescriber.triggerLabel(macro.startTrigger)} • ${StepDescriber.repeatLabel(macro.repeat)}"

            Apps.icon(pm, macro.targetPackage)?.let {
                item.findViewById<ImageView>(R.id.imgMacroApp).setImageDrawable(it)
            }

            item.findViewById<Button>(R.id.btnRunMacro).setOnClickListener { runMacro(macro) }

            item.findViewById<Button>(R.id.btnEditMacro).setOnClickListener {
                startActivity(
                    Intent(this, MacroEditorActivity::class.java)
                        .putExtra(MacroEditorActivity.EXTRA_MACRO_ID, macro.id)
                )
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
                    refreshStatus()
                }.show()
            }

            macrosList.addView(item)
        }
    }

    private fun runMacro(macro: Macro) {
        val container = (application as App).container
        container.prefsStore.setSelectedMacroId(macro.id)

        when (val result = container.engine.startOrArm(macro)) {
            StartResult.Started -> {
                val trigger = macro.startTrigger
                val message = when (trigger) {
                    is Trigger.OnTextAppear -> "Aguardando o texto \"${trigger.query.value}\" aparecer..."
                    Trigger.Manual -> "Rotina iniciada!"
                }
                BigDialogs.toast(this, message)
            }
            is StartResult.LimitReached -> {
                val message = if (result.canWatchReward) {
                    "Limite de hoje atingido. Assista um vídeo para ganhar mais execuções."
                } else {
                    "Limite de hoje atingido."
                }
                BigDialogs.toast(this, message)
            }
            StartResult.ServiceNotReady ->
                BigDialogs.toast(this, "Ative a Acessibilidade do BR Easy Click nas configurações.")
            is StartResult.Invalid ->
                BigDialogs.toast(this, "Não foi possível iniciar: ${result.reason}")
        }
        refreshStatus()
    }

    private fun observeEngine() {
        val engine = (application as App).container.engine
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

    private fun showAboutDialog() {
        val prefs = (application as App).container.prefsStore
        val statusText = when {
            prefs.isLifetimePro() -> "Plano: PRO Vitalício"
            prefs.proExpiryDate() > System.currentTimeMillis() -> {
                val df = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault())
                "Plano: PRO até ${df.format(java.util.Date(prefs.proExpiryDate()))}"
            }
            else -> "Plano: Grátis (5 rotinas / 5 execuções por dia)"
        }
        AlertDialog.Builder(this)
            .setTitle("Sobre o BR Easy Click")
            .setMessage("Versão 0.1.0\n\n$statusText\n\nAutomação de toques por rotina, feita para facilitar o dia a dia.")
            .setPositiveButton("OK", null)
            .setNeutralButton("Código de acesso") { _, _ ->
                showProCodeDialog()
            }
            .show()
    }

    private fun showProCodeDialog() {
        BigDialogs.promptText(
            this,
            "Ativar versão PRO",
            "Digite o código (ex: CC-090526)",
            ""
        ) { code ->
            val (ok, msg) = (application as App).container.prefsStore.activateProCode(code)
            BigDialogs.toast(this, msg)
            if (ok) refreshStatus()
        }.show()
    }
}
