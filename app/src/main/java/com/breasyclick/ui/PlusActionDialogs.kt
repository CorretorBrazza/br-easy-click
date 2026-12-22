package com.breasyclick.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.breasyclick.App
import com.breasyclick.model.Action
import com.breasyclick.model.CompareOp
import com.breasyclick.model.Condition
import com.breasyclick.model.TextQuery
import com.breasyclick.util.Apps

/**
 * Diálogos visuais (estilo MacroDroid) para configurar ações e condições Plus
 * sem editar JSON manualmente.
 */
object PlusActionDialogs {

    private val compareOps = listOf(
        CompareOp.EQ to "=  igual a",
        CompareOp.NEQ to "≠  diferente de",
        CompareOp.GT to ">  maior que",
        CompareOp.LT to "<  menor que",
        CompareOp.GTE to "≥  maior ou igual",
        CompareOp.LTE to "≤  menor ou igual",
        CompareOp.CONTAINS to "contém o texto",
        CompareOp.NOT_CONTAINS to "não contém o texto",
        CompareOp.IS_EMPTY to "está vazia",
        CompareOp.NOT_EMPTY to "não está vazia",
        CompareOp.REGEX to "corresponde ao regex"
    )

    private val httpMethods = listOf("POST", "GET", "PUT", "PATCH", "DELETE")

    fun promptGetText(
        activity: Activity,
        initial: Action.GetText? = null,
        onDone: (Action.GetText) -> Unit
    ) {
        val box = form(activity)
        val inputQuery = field(activity, "Texto/filtro na tela (opcional — vazio lê toda a tela)", initial?.query?.value.orEmpty())
        val presetSpinner = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf(
                    "Personalizado / texto inteiro",
                    "Capturar número (ex.: 42)",
                    "Capturar posição \"X de Y\" (2 grupos)"
                )
            )
        }
        val inputRegex = field(activity, "Regex opcional (ex.: (\\d+)\\s*(?:de|/)\\s*(\\d+))", initial?.regex.orEmpty())
        val inputSaveTo = field(
            activity,
            "Salvar em variável(is), separadas por vírgula",
            initial?.saveTo?.joinToString(", ") ?: "posicao_atual, total_ativos"
        )
        val inputRaw = field(activity, "Salvar texto bruto em (opcional)", initial?.saveRawTo ?: "texto_bruto")

        presetSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            private var first = true
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (first) { first = false; return }
                when (pos) {
                    1 -> {
                        inputRegex.setText("(\\d+)")
                        if (inputSaveTo.text.isBlank()) inputSaveTo.setText("valor_lido")
                    }
                    2 -> {
                        inputRegex.setText("(?i)(\\d+)\\s*(?:de|/)\\s*(\\d+)")
                        inputSaveTo.setText("posicao_atual, total_ativos")
                    }
                }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        addLabeled(activity, box, "Buscar por texto (opcional)", inputQuery)
        addLabeled(activity, box, "Modelo de captura", presetSpinner)
        addLabeled(activity, box, "Padrão (Regex opcional)", inputRegex)
        addLabeled(activity, box, "Variáveis de destino", inputSaveTo)
        addLabeled(activity, box, "Variável texto bruto (opcional)", inputRaw)

        showForm(activity, "Ler texto da tela", box) {
            val vars = inputSaveTo.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val rawVar = inputRaw.text.toString().trim().ifBlank { null }
            val queryText = inputQuery.text.toString().trim()
            val regexText = inputRegex.text.toString().trim().ifBlank { null }
            if (queryText.isBlank() && regexText.isNullOrBlank()) {
                BigDialogs.toast(activity, "Informe um texto para buscar ou um padrão regex.")
                return@showForm false
            }
            if (vars.isEmpty() && rawVar.isNullOrBlank()) {
                BigDialogs.toast(activity, "Informe ao menos uma variável para salvar.")
                return@showForm false
            }
            onDone(
                Action.GetText(
                    query = TextQuery(queryText),
                    regex = regexText,
                    saveTo = vars,
                    saveRawTo = rawVar
                )
            )
            true
        }
    }

    fun promptSetVariable(
        activity: Activity,
        initial: Action.SetVariable? = null,
        onDone: (Action.SetVariable) -> Unit
    ) {
        val box = form(activity)
        val inputName = field(activity, "Ex.: posicao_anterior", initial?.name.orEmpty())
        val inputValue = field(activity, "Ex.: 0 ou {posicao_atual}", initial?.value.orEmpty())
        val checkFromVar = CheckBox(activity).apply {
            text = "Copiar valor de outra variável"
            isChecked = initial?.valueFromVar == true
        }
        val checkPersist = CheckBox(activity).apply {
            text = "Manter salva entre execuções (persistente)"
            isChecked = initial?.persist == true
        }
        addLabeled(activity, box, "Nome da variável", inputName)
        addLabeled(activity, box, "Valor (aceita {outra_variavel})", inputValue)
        box.addView(checkFromVar)
        box.addView(checkPersist)

        showForm(activity, "Definir variável", box) {
            val name = inputName.text.toString().trim()
            if (name.isBlank()) {
                inputName.error = "Informe o nome da variável"
                return@showForm false
            }
            onDone(
                Action.SetVariable(
                    name = name,
                    value = inputValue.text.toString(),
                    persist = checkPersist.isChecked,
                    valueFromVar = checkFromVar.isChecked
                )
            )
            true
        }
    }

    fun promptLaunchApp(
        activity: Activity,
        initial: Action.LaunchApp? = null,
        onDone: (Action.LaunchApp) -> Unit
    ) {
        val pm = activity.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val pkgs = pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName }
            .filter { it != activity.packageName }
            .filter { pkg ->
                runCatching {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(pkg, 0).category != ApplicationInfo.CATEGORY_GAME
                }.getOrDefault(false)
            }
            .distinct()
            .sortedBy { Apps.label(pm, it) }

        if (pkgs.isEmpty()) {
            BigDialogs.promptText(
                activity,
                "Abrir aplicativo",
                "Pacote (ex.: com.whatsapp)",
                initial?.packageName.orEmpty()
            ) { pkg -> onDone(Action.LaunchApp(pkg.trim())) }.show()
            return
        }

        val labels = pkgs.map { pkg ->
            val mark = if (pkg == initial?.packageName) "✓ " else ""
            "$mark${Apps.label(pm, pkg)}"
        }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle("Qual aplicativo abrir?")
            .setItems(labels) { _, which ->
                onDone(Action.LaunchApp(pkgs[which]))
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun promptNotify(
        activity: Activity,
        initial: Action.Notify? = null,
        onDone: (Action.Notify) -> Unit
    ) {
        val box = form(activity)
        val inputTitle = field(activity, "Ex.: Alerta de fila", initial?.title.orEmpty())
        val inputMsg = field(activity, "Ex.: Posição {posicao_atual} de {total_ativos}", initial?.message.orEmpty())
        val checkHigh = CheckBox(activity).apply {
            text = "Alerta prioritário (som/destaque)"
            isChecked = (initial?.importance ?: "high") == "high"
        }
        addLabeled(activity, box, "Título da notificação", inputTitle)
        addLabeled(activity, box, "Mensagem (aceita {variavel})", inputMsg)
        box.addView(checkHigh)

        showForm(activity, "Enviar notificação", box) {
            val title = inputTitle.text.toString().trim()
            if (title.isBlank()) {
                inputTitle.error = "Informe o título"
                return@showForm false
            }
            onDone(
                Action.Notify(
                    title = title,
                    message = inputMsg.text.toString(),
                    importance = if (checkHigh.isChecked) "high" else "low"
                )
            )
            true
        }
    }

    fun promptHttpRequest(
        activity: Activity,
        initial: Action.HttpRequest? = null,
        onDone: (Action.HttpRequest) -> Unit
    ) {
        val box = form(activity)
        val inputUrl = field(activity, "https://seu-servidor.com/webhook", initial?.url.orEmpty()).apply {
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val methodSpinner = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, httpMethods)
            val idx = httpMethods.indexOf(initial?.method?.uppercase() ?: "POST").coerceAtLeast(0)
            setSelection(idx)
        }
        val initialToken = initial?.headers?.entries
            ?.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
            ?.value?.removePrefix("Bearer ")?.trim().orEmpty()
        val inputToken = field(activity, "Token Bearer opcional", initialToken)
        val inputBody = field(
            activity,
            "{\"posicao\":\"{posicao_atual}\"}",
            initial?.body ?: "{\"posicao\":\"{posicao_atual}\"}"
        ).apply {
            minLines = 3
            gravity = Gravity.TOP
        }
        val inputStatusVar = field(activity, "Ex.: http_status", initial?.saveStatusTo ?: "http_status")

        addLabeled(activity, box, "URL (https://)", inputUrl)
        addLabeled(activity, box, "Método HTTP", methodSpinner)
        addLabeled(activity, box, "Token Bearer (opcional)", inputToken)
        addLabeled(activity, box, "Corpo JSON (aceita {variavel})", inputBody)
        addLabeled(activity, box, "Salvar código HTTP em (opcional)", inputStatusVar)

        showForm(activity, "Enviar Webhook (HTTP)", box) {
            val url = inputUrl.text.toString().trim()
            if (url.isBlank() || (!url.startsWith("https://") && !url.startsWith("http://"))) {
                inputUrl.error = "Informe uma URL válida (https://...)"
                return@showForm false
            }
            val method = httpMethods[methodSpinner.selectedItemPosition]
            val headers = linkedMapOf<String, String>()
            val body = inputBody.text.toString().takeIf { it.isNotBlank() && method != "GET" }
            if (body != null) headers["Content-Type"] = "application/json"
            val token = inputToken.text.toString().trim()
            if (token.isNotEmpty()) headers["Authorization"] = "Bearer $token"

            onDone(
                Action.HttpRequest(
                    url = url,
                    method = method,
                    body = body,
                    headers = headers,
                    saveStatusTo = inputStatusVar.text.toString().trim().ifBlank { null }
                )
            )
            true
        }
    }

    fun promptStartRoutine(
        activity: Activity,
        initial: Action.StartRoutine? = null,
        onDone: (Action.StartRoutine) -> Unit
    ) {
        val macros = (activity.application as App).container.macroRepository.all()
        if (macros.isEmpty()) {
            BigDialogs.toast(activity, "Nenhuma rotina salva para chamar.")
            return
        }
        val labels = macros.map { m ->
            val mark = if (m.id == initial?.macroId) "✓ " else ""
            "$mark${m.name}"
        }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle("Qual rotina executar?")
            .setItems(labels) { _, which ->
                onDone(Action.StartRoutine(macros[which].id))
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun promptCompare(
        activity: Activity,
        initial: Condition.Compare? = null,
        onDone: (Condition.Compare) -> Unit
    ) {
        val existingVars = (activity.application as App).container.prefsStore.getAllVars().keys.sorted()
        val hintVars = if (existingVars.isNotEmpty()) "Existentes: ${existingVars.joinToString(", ")}" else "Ex.: posicao_atual"

        val box = form(activity)
        val inputLeft = field(activity, hintVars, initial?.left.orEmpty())
        val opSpinner = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                compareOps.map { it.second }
            )
            val idx = compareOps.indexOfFirst { it.first == (initial?.op ?: CompareOp.EQ) }.coerceAtLeast(0)
            setSelection(idx)
        }
        val inputRight = field(activity, "Valor ou nome de outra variável", initial?.right.orEmpty())
        val checkRightVar = CheckBox(activity).apply {
            text = "Comparar com outra variável (ex.: posicao_anterior)"
            isChecked = initial?.rightIsVar == true
        }
        val rightLabel = TextView(activity).apply {
            text = "Comparar com"
            textSize = 14f
            setPadding(0, dp(activity, 8), 0, dp(activity, 2))
        }

        opSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                val op = compareOps[pos].first
                val unary = op == CompareOp.IS_EMPTY || op == CompareOp.NOT_EMPTY
                val vis = if (unary) View.GONE else View.VISIBLE
                rightLabel.visibility = vis
                inputRight.visibility = vis
                checkRightVar.visibility = vis
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        addLabeled(activity, box, "Variável", inputLeft)
        addLabeled(activity, box, "Condição", opSpinner)
        box.addView(rightLabel)
        box.addView(inputRight, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        box.addView(checkRightVar)

        showForm(activity, "Comparar variável (Plus)", box) {
            val left = inputLeft.text.toString().trim()
            if (left.isBlank()) {
                inputLeft.error = "Informe o nome da variável"
                return@showForm false
            }
            val op = compareOps[opSpinner.selectedItemPosition].first
            val unary = op == CompareOp.IS_EMPTY || op == CompareOp.NOT_EMPTY
            val right = if (unary) "" else inputRight.text.toString().trim()
            onDone(
                Condition.Compare(
                    left = left,
                    op = op,
                    right = right,
                    leftIsVar = true,
                    rightIsVar = !unary && checkRightVar.isChecked
                )
            )
            true
        }
    }

    // ------------------------------------------------------------ helpers

    private fun form(activity: Activity): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(activity, 18), dp(activity, 8), dp(activity, 18), dp(activity, 4))
    }

    private fun field(activity: Activity, hint: String, value: String): EditText = EditText(activity).apply {
        this.hint = hint
        setText(value)
        textSize = 15f
    }

    private fun addLabeled(activity: Activity, parent: LinearLayout, label: String, view: View) {
        parent.addView(TextView(activity).apply {
            text = label
            textSize = 14f
            setPadding(0, dp(activity, 8), 0, dp(activity, 2))
        })
        parent.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun showForm(
        activity: Activity,
        title: String,
        body: LinearLayout,
        onConfirm: () -> Boolean
    ) {
        val scroll = ScrollView(activity).apply { addView(body) }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton("Salvar", null)
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (onConfirm()) dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun dp(activity: Activity, value: Int): Int = BigDialogs.dp(activity, value)
}
