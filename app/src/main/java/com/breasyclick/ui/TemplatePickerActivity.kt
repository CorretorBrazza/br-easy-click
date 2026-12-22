package com.breasyclick.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.breasyclick.App
import com.breasyclick.R
import com.breasyclick.data.TemplateStore
import com.breasyclick.model.Plan
import com.breasyclick.util.Apps
import com.breasyclick.util.applySystemBarInsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Configurador genérico de templates de nicho (white-label).
 * O usuário ajusta parâmetros do JSON, escolhe o app alvo e aplica;
 * nenhuma regra de nicho fica no código.
 */
class TemplatePickerActivity : AppCompatActivity() {

    private val container get() = (application as App).container
    private lateinit var contentRoot: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        title = "Modelos de automação"

        val root = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            setPadding(20, 16, 20, 32)
        }
        contentRoot = content
        root.addView(content)
        setContentView(root)
        applySystemBarInsets(root)

        content.addView(TextView(this).apply {
            text = "Modelos configuráveis por JSON. Ajuste os parâmetros e escolha o app alvo; " +
                "as regras, limites, textos e saídas vêm do modelo — sem código específico por nicho."
            textSize = 14f
            setPadding(0, 0, 0, 16)
        })

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(Button(this).apply {
            text = "Importar JSON"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { showImportDialog() }
        })
        actions.addView(Button(this).apply {
            text = "Copiar modelo"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { showExportDialog() }
        })
        content.addView(actions)

        renderTemplates(content)
    }

    private fun renderTemplates(content: LinearLayout) {
        // Remove os cards anteriores mantendo cabeçalho e botões de ação.
        while (content.childCount > 2) content.removeViewAt(2)

        val templates = container.templateStore.all()
        if (templates.isEmpty()) {
            content.addView(TextView(this).apply {
                text = "Nenhum modelo disponível."
                textSize = 15f
                setPadding(0, 20, 0, 0)
            })
            return
        }

        for (entry in templates) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 28, 32, 24)
                setBackgroundResource(R.drawable.bg_card_clean)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 20 }
            }

            val meta = entry.template?.metadata
            card.addView(TextView(this).apply {
                text = meta?.name ?: entry.stored.id
                textSize = 18f
                setTextColor(0xFF202124.toInt())
            })
            card.addView(TextView(this).apply {
                text = buildString {
                    append("Nicho: ${meta?.niche ?: "?"} · v${meta?.version ?: "?"}")
                    if (entry.builtIn) append(" · embutido") else append(" · importado")
                }
                textSize = 12f
                setTextColor(0xFF5F6368.toInt())
            })
            if (meta?.description?.isNotBlank() == true) {
                card.addView(TextView(this).apply {
                    text = meta.description
                    textSize = 13f
                    setPadding(0, 8, 0, 8)
                })
            }
            if (entry.error != null) {
                card.addView(TextView(this).apply {
                    text = "Erro no modelo: ${entry.error}"
                    textSize = 13f
                    setTextColor(0xFFB3261E.toInt())
                })
                content.addView(card)
                continue
            }

            val settings = entry.template?.settings.orEmpty()
            val inputs = linkedMapOf<String, EditText>()
            for ((key, value) in settings) {
                val label = TextView(this).apply {
                    text = friendlySettingLabel(key)
                    textSize = 13f
                    setTextColor(0xFF3C4043.toInt())
                    setPadding(0, 10, 0, 0)
                }
                card.addView(label)
                val input = EditText(this).apply {
                    setText(value)
                    hint = friendlySettingLabel(key)
                    textSize = 14f
                }
                inputs[key] = input
                card.addView(input)
            }

            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Button(this).apply {
                text = "Salvar ajustes"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    for ((key, input) in inputs) {
                        container.templateStore.setOverride(entry.stored.id, key, input.text.toString().trim())
                    }
                    Toast.makeText(this@TemplatePickerActivity, "Ajustes salvos.", Toast.LENGTH_SHORT).show()
                    renderTemplates(content)
                }
            })
            row.addView(Button(this).apply {
                text = "Aplicar"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    for ((key, input) in inputs) {
                        container.templateStore.setOverride(entry.stored.id, key, input.text.toString().trim())
                    }
                    applyTemplate(entry.stored.id)
                }
            })
            card.addView(row)

            if (!entry.builtIn) {
                card.addView(Button(this).apply {
                    text = "Remover modelo importado"
                    setOnClickListener {
                        container.templateStore.deleteCustom(entry.stored.id)
                        renderTemplates(content)
                    }
                })
            }

            content.addView(card)
        }
    }

    private fun applyTemplate(id: String) {
        if (container.effectivePlan() != Plan.PLUS) {
            AlertDialog.Builder(this)
                .setTitle("Recurso Plus")
                .setMessage("Templates configuráveis e modo monitor exigem o plano Plus.")
                .setPositiveButton("OK", null)
                .apply {
                    if (com.breasyclick.BuildConfig.DEBUG) {
                        setNeutralButton("Ativar Plus (debug)") { _, _ ->
                            container.prefsStore.setDebugPlus(true)
                            container.refreshPlan()
                            applyTemplate(id)
                        }
                    }
                }
                .show()
            return
        }

        val pkgs = installedApps()
        if (pkgs.isEmpty()) {
            Toast.makeText(this, "Nenhum app compatível encontrado.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = pkgs.map { Apps.label(packageManager, it) }
        AlertDialog.Builder(this)
            .setTitle("Escolha o aplicativo alvo")
            .setItems(labels.toTypedArray()) { _, which ->
                val pkg = pkgs[which]
                when (val res = container.templateStore.apply(id, pkg)) {
                    is TemplateStore.ApplyResult.Ok -> {
                        val monitor = res.monitor
                        if (monitor != null) {
                            container.monitorController.start(monitor)
                                .onFailure { Toast.makeText(this, "Modelo aplicado, mas monitor: ${it.message}", Toast.LENGTH_LONG).show() }
                        }
                        Toast.makeText(this, "${res.template.metadata.name} aplicado a ${Apps.label(packageManager, pkg)}.", Toast.LENGTH_LONG).show()
                        setResult(RESULT_OK)
                        finish()
                    }
                    is TemplateStore.ApplyResult.Invalid ->
                        Toast.makeText(this, res.reason, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun installedApps(): List<String> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = pm.queryIntentActivities(intent, 0)
        return resolved
            .map { it.activityInfo.packageName }
            .filter { it != packageName }
            .filter { pkg ->
                runCatching {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(pkg, 0).category != android.content.pm.ApplicationInfo.CATEGORY_GAME
                }.getOrDefault(false)
            }
            .distinct()
            .sortedBy { Apps.label(pm, it) }
    }

    private fun showImportDialog() {
        val input = EditText(this).apply {
            hint = "Cole aqui o JSON do template"
            minLines = 6
            gravity = Gravity.TOP
        }
        val scroll = ScrollView(this).apply { addView(input) }
        AlertDialog.Builder(this)
            .setTitle("Importar template")
            .setView(scroll)
            .setPositiveButton("Importar") { _, _ ->
                container.templateStore.importJson(input.text.toString())
                    .onSuccess {
                        Toast.makeText(this, "Template importado: ${it.id}", Toast.LENGTH_SHORT).show()
                        renderTemplates(contentRoot)
                    }
                    .onFailure { Toast.makeText(this, "JSON inválido: ${it.message}", Toast.LENGTH_LONG).show() }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showExportDialog() {
        val entries = container.templateStore.all()
        val labels = entries.map { it.template?.metadata?.name ?: it.stored.id }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Copiar template (JSON resolvido)")
            .setItems(labels) { _, which ->
                val id = entries[which].stored.id
                lifecycleScope.launch {
                    val text = withContext(Dispatchers.IO) {
                        container.templateStore.exportResolvable(id).getOrNull()
                    }
                    if (text == null) {
                        Toast.makeText(this@TemplatePickerActivity, "Não foi possível exportar.", Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Template", text))
                    Toast.makeText(this@TemplatePickerActivity, "JSON copiado.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun friendlySettingLabel(key: String): String = when (key) {
        "interval_ms" -> "Intervalo de verificação (ms)"
        "leads_limite" -> "Limite para alerta de Leads"
        "rota_leads" -> "Nome da rota Leads"
        "rota_bolsao" -> "Nome da rota Bolsão"
        "titulo_leads" -> "Título da notificação (Leads)"
        "titulo_bolsao" -> "Título da notificação (Bolsão)"
        "texto_query" -> "Texto de filtro na tela (opcional)"
        "texto_regex" -> "Padrão de leitura da tela (Regex)"
        "webhook_url" -> "URL do Webhook (opcional)"
        "webhook_token" -> "Token Bearer do Webhook (opcional)"
        else -> key.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}
