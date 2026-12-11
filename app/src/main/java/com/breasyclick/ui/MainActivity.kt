package com.breasyclick.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.LinearLayout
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
import com.breasyclick.overlay.OverlayService
import com.breasyclick.service.AutomationAccessibilityService
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var statusPermissions: TextView
    private lateinit var statusMacros: TextView
    private lateinit var statusEngine: TextView
    private lateinit var macrosList: LinearLayout
    private lateinit var switchDebugPaid: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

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
            OverlayService.start(this)
            moveTaskToBack(true)
        }

        findViewById<Button>(R.id.btnAdvancedOptions).setOnClickListener {
            startActivity(Intent(this, MacroEditorActivity::class.java))
        }

        findViewById<Button>(R.id.navHome).setOnClickListener {
            Toast.makeText(this, "Home", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.navMacros).setOnClickListener {
            Toast.makeText(this, "Macros (em breve)", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.navSettings).setOnClickListener {
            Toast.makeText(this, "Configurações (em breve)", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.navAbout).setOnClickListener {
            showAboutDialog()
        }

        findViewById<Button>(R.id.btnExportJson).setOnClickListener {
            val json = container.macroRepository.exportAllJson()
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("BR Easy Click Macros", json))
            Toast.makeText(this, "Macros exportadas para a área de transferência!", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnImportJson).setOnClickListener {
            val input = android.widget.EditText(this).apply {
                hint = "Cole aqui o JSON das macros"
                minLines = 4
            }
            android.app.AlertDialog.Builder(this)
                .setTitle("Importar Macros (JSON)")
                .setView(input)
                .setPositiveButton("Importar") { _, _ ->
                    val raw = input.text?.toString().orEmpty()
                    runCatching { container.macroRepository.importFromJson(raw) }
                        .onSuccess { count ->
                            Toast.makeText(this, "$count macro(s) importada(s)!", Toast.LENGTH_SHORT).show()
                            refreshStatus()
                        }
                        .onFailure { err ->
                            Toast.makeText(this, "JSON inválido: ${err.message}", Toast.LENGTH_LONG).show()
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
        statusPermissions.text = "Permissões: Acessibilidade=${onOff(acc)} | Overlay=${onOff(overlay)}"

        val macros = container.macroRepository.all()
        val selected = container.prefsStore.getSelectedMacroId()
        val plan = container.effectivePlan()
        val remaining = container.dailyCounter.remainingToday(plan)
        statusMacros.text = "Plano: $plan | Macros: ${macros.size} | Execuções restantes hoje: $remaining | Selecionada: ${selected?.take(8) ?: "nenhuma"}"

        renderMacros(macros, selected)
    }

    private fun renderMacros(macros: List<com.breasyclick.model.Macro>, selectedId: String?) {
        macrosList.removeAllViews()
        if (macros.isEmpty()) {
            macrosList.addView(TextView(this).apply { text = getString(R.string.label_no_macros) })
            return
        }
        val container = (application as App).container
        macros.forEach { macro ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 12, 0, 12)
            }
            val title = TextView(this).apply {
                val sel = if (macro.id == selectedId) " [SELECIONADA]" else ""
                text = "${macro.name}$sel"
                textSize = 16f
            }
            val detail = TextView(this).apply {
                text = "Pacote: ${macro.targetPackage} | Passos: ${macro.steps.size} | ${if (macro.enabled) "Ativa" else "Inativa"}"
                textSize = 12f
            }
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
                text = label
                setOnClickListener { onClick() }
            }
            actions.addView(btn("Usar no Flutuante") {
                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "Conceda a permissão de sobreposição primeiro.", Toast.LENGTH_SHORT).show()
                    startActivity(Intent(this, PermissionOnboardingActivity::class.java))
                    return@btn
                }
                container.prefsStore.setSelectedMacroId(macro.id)
                OverlayService.start(this)
                moveTaskToBack(true)
            })
            actions.addView(btn("Editar") {
                startActivity(Intent(this, MacroEditorActivity::class.java).putExtra(MacroEditorActivity.EXTRA_MACRO_ID, macro.id))
            })
            actions.addView(btn("Play") {
                container.prefsStore.setSelectedMacroId(macro.id)
                val r = container.engine.start(macro)
                Toast.makeText(this, "Start: $r", Toast.LENGTH_SHORT).show()
                refreshStatus()
            })
            actions.addView(btn("Excluir") {
                AlertDialog.Builder(this)
                    .setTitle("Excluir macro?")
                    .setMessage(macro.name)
                    .setPositiveButton("Excluir") { _, _ ->
                        container.macroRepository.delete(macro.id)
                        if (container.prefsStore.getSelectedMacroId() == macro.id) {
                            container.prefsStore.setSelectedMacroId(null)
                        }
                        refreshStatus()
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            })
            row.addView(title)
            row.addView(detail)
            row.addView(actions)
            macrosList.addView(row)
        }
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

    private fun onOff(v: Boolean): String = if (v) "OK" else "pendente"

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.name == AutomationAccessibilityService::class.java.name }
    }

    private fun showAboutDialog() {
        val prefs = (application as com.breasyclick.App).container.prefsStore
        val statusText = when {
            prefs.isLifetimePro() -> "Plano: PRO Vitalício"
            prefs.proExpiryDate() > System.currentTimeMillis() -> {
                val df = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault())
                "Plano: PRO até ${df.format(java.util.Date(prefs.proExpiryDate()))}"
            }
            else -> "Plano: Free (5 macros / 5 execuções por dia)"
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Sobre o BR Easy Click")
            .setMessage("Versão 0.1.0\n\n$statusText\n\nAutomação de cliques por macro focada em produtividade.")
            .setPositiveButton("OK", null)
            .setNeutralButton("Código de acesso") { _, _ ->
                showProCodeDialog()
            }
            .show()
    }

    private fun showProCodeDialog() {
        val input = android.widget.EditText(this).apply {
            hint = "Digite o código (ex: CC-090526)"
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Ativar versão PRO")
            .setView(input)
            .setPositiveButton("Ativar") { _, _ ->
                val code = input.text?.toString().orEmpty()
                val (ok, msg) = (application as com.breasyclick.App).container.prefsStore.activateProCode(code)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                if (ok) {
                    refreshStatus()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}