package com.breasyclick.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Typeface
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
import androidx.core.content.ContextCompat
import com.breasyclick.App
import com.breasyclick.R
import com.breasyclick.model.Action
import com.breasyclick.model.CompareOp
import com.breasyclick.model.Condition
import com.breasyclick.model.TextQuery
import com.breasyclick.util.Apps

/**
 * Diálogos visuais limpos para configurar ações e condições Plus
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
        val inputQuery = field(activity, "Vazio lê toda a tela", initial?.query?.value.orEmpty())
        val presetSpinner = styledSpinner(
            activity,
            listOf(
                "Personalizado / texto inteiro",
                "Capturar número (ex.: 42)",
                "Capturar posição \"X de Y\" (2 grupos)"
            )
        )
        val inputRegex = field(activity, "Ex.: (\\d+)\\s*(?:de|/)\\s*(\\d+)", initial?.regex.orEmpty())
        val inputSaveTo = field(
            activity,
            "Ex.: posicao_atual, total_ativos",
            initial?.saveTo?.joinToString(", ") ?: "posicao_atual, total_ativos"
        )
        val inputRaw = field(activity, "Ex.: texto_bruto", initial?.saveRawTo ?: "texto_bruto")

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

        addHint(activity, box, "Lê um texto ou número da tela e salva em variáveis para usar em regras e alertas.")
        addLabeled(activity, box, "Buscar por texto (opcional)", inputQuery)
        addLabeled(activity, box, "Modelo de captura", presetSpinner)
        addLabeled(activity, box, "Padrão (Regex opcional)", inputRegex)
        addLabeled(activity, box, "Variáveis de destino (separadas por vírgula)", inputSaveTo)
        addLabeled(activity, box, "Salvar texto bruto em (opcional)", inputRaw)

        val testResult = TextView(activity).apply {
            textSize = 13f
            visibility = View.GONE
            setBackgroundResource(R.drawable.bg_input)
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
        }
        val testBtn = android.widget.Button(activity).apply {
            text = "Testar na tela atual"
            isAllCaps = false
            textSize = 13.5f
            setTextColor(ContextCompat.getColor(activity, R.color.brand_primary))
            setBackgroundResource(R.drawable.bg_choice_row)
            setOnClickListener {
                val bridge = com.breasyclick.service.BridgeRegistry.current
                if (bridge == null || !com.breasyclick.service.BridgeRegistry.isConnected.value) {
                    testResult.visibility = View.VISIBLE
                    testResult.text = "Acessibilidade desligada. Ative para testar a leitura."
                    testResult.setTextColor(ContextCompat.getColor(activity, R.color.warning_text))
                    return@setOnClickListener
                }
                val q = inputQuery.text.toString().trim()
                val pattern = inputRegex.text.toString().trim()
                val candidates = if (q.isBlank()) {
                    bridge.captureScreenTexts().filter { it.isNotBlank() }
                } else {
                    bridge.findNodes(TextQuery(q)).mapNotNull { it.text ?: it.contentDesc }
                }
                val varNames = inputSaveTo.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
                testResult.visibility = View.VISIBLE
                if (candidates.isEmpty()) {
                    testResult.text = "✕ Nenhum texto encontrado com esse filtro na tela atual."
                    testResult.setTextColor(ContextCompat.getColor(activity, R.color.danger))
                    return@setOnClickListener
                }
                if (pattern.isBlank()) {
                    testResult.text = "✓ Encontrado: \"${candidates.first()}\"\nSerá salvo em {${varNames.firstOrNull() ?: "texto_bruto"}}."
                    testResult.setTextColor(ContextCompat.getColor(activity, R.color.success_text))
                    return@setOnClickListener
                }
                val re = runCatching { Regex(pattern) }.getOrNull()
                if (re == null) {
                    testResult.text = "✕ Regex inválido."
                    testResult.setTextColor(ContextCompat.getColor(activity, R.color.danger))
                    return@setOnClickListener
                }
                val hit = candidates.firstNotNullOfOrNull { txt -> re.find(txt)?.let { txt to it } }
                if (hit == null) {
                    testResult.text = "✕ Texto lido (${candidates.size}), mas o padrão regex não bateu.\nExemplo lido: \"${candidates.first()}\""
                    testResult.setTextColor(ContextCompat.getColor(activity, R.color.warning_text))
                } else {
                    val (raw, m) = hit
                    val groups = m.groupValues.drop(1)
                    val mapped = if (varNames.isEmpty()) {
                        "raw = \"$raw\""
                    } else {
                        varNames.mapIndexed { i, n -> "{$n} = \"${groups.getOrNull(i) ?: if (i == 0) m.value else ""}\"" }
                            .joinToString("\n")
                    }
                    testResult.text = "✓ Leitura OK!\nTexto: \"$raw\"\n$mapped"
                    testResult.setTextColor(ContextCompat.getColor(activity, R.color.success_text))
                }
            }
        }
        box.addView(
            testBtn,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(activity, 12) }
        )
        box.addView(
            testResult,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(activity, 8) }
        )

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
            textSize = 14.5f
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            isChecked = initial?.valueFromVar == true
            setPadding(0, dp(activity, 8), 0, 0)
        }
        val checkPersist = CheckBox(activity).apply {
            text = "Manter salva entre execuções"
            textSize = 14.5f
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            isChecked = initial?.persist == true
        }
        addHint(activity, box, "Guarde um número ou texto para comparar ou enviar em notificações.")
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

        val choices = pkgs.map { pkg ->
            val mark = if (pkg == initial?.packageName) "✓ " else ""
            BigDialogs.Choice("$mark${Apps.label(pm, pkg)}", pkg) {
                onDone(Action.LaunchApp(pkg))
            }
        }
        BigDialogs.choices(activity, "Qual aplicativo abrir?", choices).show()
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
            text = "Alerta prioritário (som e destaque)"
            textSize = 14.5f
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            isChecked = (initial?.importance ?: "high") == "high"
            setPadding(0, dp(activity, 8), 0, 0)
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
        val methodSpinner = styledSpinner(activity, httpMethods).apply {
            val idx = httpMethods.indexOf(initial?.method?.uppercase() ?: "POST").coerceAtLeast(0)
            setSelection(idx)
        }
        val initialToken = initial?.headers?.entries
            ?.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
            ?.value?.removePrefix("Bearer ")?.trim().orEmpty()
        val inputToken = field(activity, "Token Bearer (opcional)", initialToken)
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
        val choices = macros.map { m ->
            val mark = if (m.id == initial?.macroId) "✓ " else ""
            BigDialogs.Choice("$mark${m.name}", "${m.steps.size} passo(s)") {
                onDone(Action.StartRoutine(m.id))
            }
        }
        BigDialogs.choices(activity, "Qual rotina executar?", choices).show()
    }

    fun promptCompare(
        activity: Activity,
        initial: Condition.Compare? = null,
        onDone: (Condition.Compare) -> Unit
    ) {
        val existingVars = (activity.application as App).container.prefsStore.getAllVars().keys.sorted()
        val hintVars = if (existingVars.isNotEmpty()) "Ex.: ${existingVars.first()}" else "Ex.: posicao_atual"

        val box = form(activity)
        val inputLeft = field(activity, hintVars, initial?.left.orEmpty())
        val opSpinner = styledSpinner(activity, compareOps.map { it.second }).apply {
            val idx = compareOps.indexOfFirst { it.first == (initial?.op ?: CompareOp.EQ) }.coerceAtLeast(0)
            setSelection(idx)
        }
        val inputRight = field(activity, "Valor ou outra variável", initial?.right.orEmpty())
        val checkRightVar = CheckBox(activity).apply {
            text = "Comparar com outra variável"
            textSize = 14.5f
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            isChecked = initial?.rightIsVar == true
            setPadding(0, dp(activity, 6), 0, 0)
        }
        val rightLabel = labelView(activity, "Comparar com")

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

        if (existingVars.isNotEmpty()) {
            addHint(activity, box, "Variáveis disponíveis: ${existingVars.joinToString(", ")}")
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
        setPadding(dp(activity, 20), dp(activity, 10), dp(activity, 20), dp(activity, 8))
    }

    private fun field(activity: Activity, hint: String, value: String): EditText =
        BigDialogs.styledInput(activity, hint, value)

    private fun styledSpinner(activity: Activity, items: List<String>): Spinner =
        Spinner(activity).apply {
            background = ContextCompat.getDrawable(activity, R.drawable.bg_input)
            minimumHeight = dp(activity, 48)
            setPadding(dp(activity, 10), dp(activity, 4), dp(activity, 10), dp(activity, 4))
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, items)
        }

    private fun labelView(activity: Activity, text: String): TextView = TextView(activity).apply {
        this.text = text
        textSize = 13.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
        setPadding(0, dp(activity, 12), 0, dp(activity, 4))
    }

    private fun addHint(activity: Activity, parent: LinearLayout, text: String) {
        parent.addView(TextView(activity).apply {
            this.text = text
            textSize = 13f
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
            setPadding(0, 0, 0, dp(activity, 6))
        })
    }

    private fun addLabeled(activity: Activity, parent: LinearLayout, label: String, view: View) {
        parent.addView(labelView(activity, label))
        parent.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun showForm(
        activity: Activity,
        title: String,
        body: LinearLayout,
        onConfirm: () -> Boolean
    ) {
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = true
            addView(body)
        }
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
