package com.breasyclick.ui

import android.app.Activity
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.Step
import com.breasyclick.util.StepDescriber
import com.breasyclick.util.StepTree

/**
 * Editor simples de regra "Quando acontecer algo...".
 *
 * Fluxo principal (perguntas óbvias): condição -> ação -> senão.
 * Opções avançadas ficam escondidas, mas acessíveis.
 *
 * Cada mudança é aplicada na hora ([onChanged]); "Fechar" mantém o que foi
 * feito (o editor tem "Desfazer") e "Salvar" confirma.
 */
class RuleEditorDialog(
    private val activity: Activity,
    initial: Action.IfElse,
    initialName: String?,
    /** Só o nível principal pode marcar pontos na tela (a captura fecha o app). */
    private val allowCapture: Boolean,
    private val onCaptureRequested: (Action.IfElse, String?, CaptureTarget) -> Unit = { _, _, _ -> },
    private val onChanged: (Action.IfElse, String?) -> Unit = { _, _ -> },
    private val onSave: (Action.IfElse, String?) -> Unit,
    private val onClosed: () -> Unit = {}
) {

    /** Onde a captura de tela vai agir quando o usuário voltar. */
    sealed class CaptureTarget {
        /** Ações novas vão para este ramo. */
        data class NewActions(val section: Section) : CaptureTarget()

        /** O toque capturado substitui a posição deste passo. */
        data class MovePoint(val section: Section, val stepId: String) : CaptureTarget()
    }

    sealed class Section {
        data class Then(val branchIndex: Int) : Section()
        data object Else : Section()
    }

    private var rule: Action.IfElse = initial
    private var name: String? = initialName
    private var advanced: Boolean = isComplex(initial)

    private var finished = false

    private lateinit var dialog: AlertDialog
    private lateinit var body: LinearLayout

    fun show() {
        body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val scroll = ScrollView(activity).apply { addView(body) }

        dialog = AlertDialog.Builder(activity)
            .setTitle("Quando acontecer algo...")
            .setView(scroll)
            .setPositiveButton("Salvar", null)
            .setNegativeButton("Fechar", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                textSize = 17f
                setOnClickListener { save() }
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).apply {
                textSize = 17f
                setOnClickListener { close() }
            }
            if (rule.branches.isEmpty() && rule.elseSteps.isEmpty()) {
                render()
                startWizard()
            } else {
                render()
            }
        }
        dialog.setOnDismissListener { if (!finished) onClosed() }
        dialog.show()
    }

    // ---------------------------------------------------------------- wizard

    private fun startWizard() {
        // Q1: tipo de condição
        BigDialogs.choices(
            activity,
            "Quando isso deve acontecer?",
            listOf(
                BigDialogs.Choice("Quando aparecer um texto na tela", "Ex.: \"Aceitar\", \"Continuar\"") {
                    askConditionText(absent = false)
                },
                BigDialogs.Choice("Quando um texto sumir da tela", "Ex.: \"Carregando\" sumiu") {
                    askConditionText(absent = true)
                },
                BigDialogs.Choice("Comparar uma variável (Plus)", "Ex.: posicao_atual <= 3 ou != anterior") {
                    PlusActionDialogs.promptCompare(activity) { condition ->
                        rule = rule.copy(branches = listOf(Branch(condition, emptyList())))
                        onChanged(rule, name)
                        render()
                        askThenAction(condition)
                    }
                }
            )
        ).also { d ->
            d.setOnCancelListener {
                // Usuário cancelou o wizard: mantém regra vazia e mostra resumo mínimo.
                render()
            }
        }.show()
    }

    private fun askConditionText(absent: Boolean) {
        val label = if (absent) "Qual texto deve sumir?" else "Qual texto deve aparecer?"
        val hint = if (absent) "Ex.: Carregando" else "Ex.: Aceitar"
        BigDialogs.promptText(activity, label, hint, "") { text ->
            val condition = if (absent) {
                Condition.TextDisappear(StepDescriber.query(text))
            } else {
                Condition.TextAppear(StepDescriber.query(text))
            }
            rule = rule.copy(branches = listOf(Branch(condition, emptyList())))
            onChanged(rule, name)
            render() // fallback se o próximo diálogo for cancelado
            askThenAction(condition)
        }.also { d ->
            d.setOnCancelListener { render() }
        }.show()
    }

    private fun askThenAction(condition: Condition) {
        val text = conditionText(condition)
        val isAbsent = condition is Condition.TextDisappear
        val choices = mutableListOf<BigDialogs.Choice>()

        if (!isAbsent) {
            choices += BigDialogs.Choice("Tocar nesse texto", "Toca em \"$text\" (recomendado)") {
                val step = Step(name = "Tocar em \"$text\"", action = Action.TapNode(StepDescriber.query(text)))
                setThenSteps(listOf(step))
                render()
                askElseAction(condition)
            }
        }
        if (allowCapture) {
            choices += BigDialogs.Choice("Tocar em um ponto da tela", "Você marca o ponto no app") {
                // Guarda condição e pede captura; o ponto volta pelo fluxo normal.
                rule = ensureBranch(rule, condition)
                onChanged(rule, name)
                requestCapture(CaptureTarget.NewActions(Section.Then(0)))
            }
        }
        choices += BigDialogs.Choice(
            if (isAbsent) "Tocar em um texto" else "Tocar em outro texto",
            if (isAbsent) "Ex.: botão \"OK\"" else "Digitar outro texto para tocar"
        ) {
            ActionPicker.promptTapNode(activity) { action ->
                val t = (action as? Action.TapNode)?.query?.value ?: text
                setThenSteps(listOf(Step(name = "Tocar em \"$t\"", action = action)))
                render()
                askElseAction(condition)
            }
        }
        choices += BigDialogs.Choice("Ir para o passo...", "Pula direto para um passo (ex.: Passo 4)") {
            ActionPicker.promptGoToStep(activity) { action ->
                setThenSteps(listOf(Step(name = StepDescriber.defaultName(action), action = action)))
                render()
                askElseAction(condition)
            }
        }
        choices += BigDialogs.Choice("Voltar ao início (Passo 1)", "Recomeça do começo da rotina") {
            setThenSteps(listOf(Step(name = "Voltar ao início", action = Action.GoToStart)))
            render()
            askElseAction(condition)
        }
        choices += BigDialogs.Choice("Outra ação...", "Esperar, deslizar, botão do celular...") {
            render()
            ActionPicker.chooseAction(activity, ActionPicker.Options(canCapture = allowCapture)) { pick ->
                when (pick) {
                    is ActionPick.Chosen -> {
                        setThenSteps(listOf(Step(name = StepDescriber.defaultName(pick.action), action = pick.action)))
                        render()
                        askElseAction(condition)
                    }
                    ActionPick.CaptureTap -> {
                        rule = ensureBranch(rule, condition)
                        onChanged(rule, name)
                        requestCapture(CaptureTarget.NewActions(Section.Then(0)))
                    }
                }
            }
        }

        val title = if (isAbsent) "O que fazer quando o texto sumir?" else "O que fazer quando isso acontecer?"
        BigDialogs.choices(activity, title, choices).also { d ->
            d.setOnCancelListener { render() }
        }.show()
    }

    private fun askElseAction(condition: Condition) {
        BigDialogs.choices(
            activity,
            "E se o texto NÃO aparecer?",
            listOf(
                BigDialogs.Choice("Não fazer nada", "Segue a rotina normalmente (recomendado)") {
                    mutate { it.copy(elseSteps = emptyList()) }
                },
                BigDialogs.Choice("Voltar ao início (Passo 1)", "Volta para o primeiro passo da rotina") {
                    mutate {
                        it.copy(
                            elseSteps = listOf(Step(name = "Voltar ao início", action = Action.GoToStart))
                        )
                    }
                },
                BigDialogs.Choice("Ir para o passo...", "Pula para outro passo (ex.: Passo 2)") {
                    ActionPicker.promptGoToStep(activity) { action ->
                        mutate {
                            it.copy(
                                elseSteps = listOf(Step(name = StepDescriber.defaultName(action), action = action))
                            )
                        }
                    }
                },
                BigDialogs.Choice("Parar a rotina", "Encerra a rotina imediatamente") {
                    mutate {
                        it.copy(
                            elseSteps = listOf(Step(name = "Parar a rotina", action = Action.Stop))
                        )
                    }
                },
                BigDialogs.Choice("Fazer outra coisa...", "Escolha uma ação para o \"senão\"") {
                    render()
                    ActionPicker.chooseAction(activity, ActionPicker.Options(canCapture = allowCapture)) { pick ->
                        when (pick) {
                            is ActionPick.Chosen -> {
                                mutate {
                                    it.copy(
                                        elseSteps = listOf(
                                            Step(name = StepDescriber.defaultName(pick.action), action = pick.action)
                                        )
                                    )
                                }
                            }
                            ActionPick.CaptureTap -> {
                                requestCapture(CaptureTarget.NewActions(Section.Else))
                            }
                        }
                    }
                }
            )
        ).also { d ->
            d.setOnCancelListener { render() }
        }.show()
    }

    private fun ensureBranch(current: Action.IfElse, condition: Condition): Action.IfElse {
        if (current.branches.isNotEmpty()) return current
        return current.copy(branches = listOf(Branch(condition, emptyList())))
    }

    private fun setThenSteps(steps: List<Step>) {
        mutate { current ->
            val branches = current.branches.toMutableList()
            if (branches.isEmpty()) {
                branches += Branch(Condition.TextAppear(StepDescriber.query("")), steps)
            } else {
                branches[0] = branches[0].copy(steps = steps)
            }
            current.copy(branches = branches)
        }
    }

    // ---------------------------------------------------------------- render

    private fun render() {
        body.removeAllViews()

        val branch = rule.branches.firstOrNull()
        val condition = branch?.condition
        val thenSteps = branch?.steps.orEmpty()
        val elseSteps = rule.elseSteps

        hint("Toque em cada parte para mudar. As mudanças já ficam salvas no rascunho.")

        // Condição
        val condLabel = condition?.let { conditionPhrase(it) } ?: "Toque para definir"
        body.addView(actionButton("Quando", condLabel) {
            promptCondition(condition) { newCondition ->
                mutate { current ->
                    val branches = current.branches.toMutableList()
                    if (branches.isEmpty()) {
                        branches += Branch(newCondition, emptyList())
                    } else {
                        branches[0] = branches[0].copy(condition = newCondition)
                    }
                    current.copy(branches = branches)
                }
            }
        })

        // Então
        val thenLabel = when {
            thenSteps.isEmpty() -> "Toque para escolher (ex.: tocar no texto)"
            thenSteps.size == 1 -> StepDescriber.describe(thenSteps.first())
            else -> "${thenSteps.size} ações (toque para ver)"
        }
        body.addView(actionButton("Então, fazer", thenLabel) {
            editBranchActions(Section.Then(0))
        })

        // Senão
        val elseLabel = when {
            elseSteps.isEmpty() -> "Não fazer nada"
            elseSteps.size == 1 -> StepDescriber.describe(elseSteps.first())
            else -> "${elseSteps.size} ações (toque para ver)"
        }
        body.addView(actionButton("Se não acontecer", elseLabel) {
            editElse()
        })

        // Resumo em frase
        body.addView(
            TextView(activity).apply {
                text = summaryText()
                textSize = 15f
                setPadding(dp(8), dp(10), dp(8), dp(10))
            }
        )

        // Avançado
        body.addView(actionButton(if (advanced) "Ocultar opções avançadas" else "Opções avançadas", "Nome, tempo de espera, mais condições...") {
            advanced = !advanced
            render()
        })

        if (advanced) {
            renderAdvanced()
        }
    }

    private fun renderAdvanced() {
        body.addView(sectionTitle("Opções avançadas"))

        // Nome
        body.addView(
            actionButton("Nome da regra", name?.takeIf { it.isNotBlank() } ?: "(automático)") {
                BigDialogs.promptText(
                    activity,
                    "Nome da regra (opcional)",
                    "Ex.: Quando aparecer Aceitar",
                    name.orEmpty(),
                    allowEmpty = true
                ) { value ->
                    name = value.ifBlank { null }
                    render()
                    onChanged(rule, name)
                }.show()
            }
        )

        // Tempo de espera
        val waitLabel = if (rule.waitMs > 0) {
            "Esperar até ${formatSeconds(rule.waitMs)} pelo texto"
        } else {
            "Olhar na hora (sem esperar)"
        }
        body.addView(actionButton("Tempo de espera", waitLabel) {
            BigDialogs.choices(
                activity,
                "Quanto esperar pelo texto?",
                listOf(
                    BigDialogs.Choice("Olhar na hora", "Se não estiver na tela, vai para o senão") {
                        mutate { it.copy(waitMs = 0L) }
                    },
                    BigDialogs.Choice("Esperar até 15 segundos", "Bom para a maioria dos casos") {
                        mutate { it.copy(waitMs = 15_000L) }
                    },
                    BigDialogs.Choice("Esperar até 30 segundos") {
                        mutate { it.copy(waitMs = 30_000L) }
                    },
                    BigDialogs.Choice("Outro tempo...", "Digitar em segundos") {
                        BigDialogs.promptNumber(
                            activity,
                            "Esperar por (segundos)",
                            "Ex.: 10",
                            (rule.waitMs / 1000L).coerceAtLeast(1L)
                        ) { seconds ->
                            mutate { it.copy(waitMs = (seconds * 1000L).coerceIn(0L, 10 * 60_000L)) }
                        }.show()
                    }
                )
            ).show()
        })

        // Condições extras
        if (rule.branches.size > 1) {
            body.addView(sectionTitle("Condições (avançado)"))
            rule.branches.forEachIndexed { index, branch ->
                body.addView(actionButton(
                    "Condição ${index + 1}",
                    conditionPhrase(branch.condition) + " → ${branch.steps.size} ação(ões)"
                ) { editCondition(index) })
            }
        }
        body.addView(actionButton("Adicionar outra condição", "Senão, se aparecer outro texto...") {
            promptCondition(null) { condition ->
                mutate { it.copy(branches = it.branches + Branch(condition, emptyList())) }
            }
        })

        if (rule.branches.size > 1) {
            body.addView(actionButton("Remover uma condição...") {
                chooseBranchToRemove()
            })
        }

        // Ações detalhadas (quando há mais de 1)
        if ((rule.branches.firstOrNull()?.steps?.size ?: 0) > 1 || rule.elseSteps.size > 1) {
            hint("Para editar ações individuais, toque em \"Então, fazer\" ou \"Se não acontecer\".")
        }
    }

    // ---------------------------------------------------------------- edição de ações

    private fun editBranchActions(section: Section) {
        val steps = stepsOf(section)
        if (steps.isEmpty()) {
            // Sem ações: oferece adicionar
            ActionPicker.chooseAction(activity, ActionPicker.Options(canCapture = allowCapture)) { pick ->
                when (pick) {
                    is ActionPick.Chosen -> setSteps(section, listOf(Step(name = StepDescriber.defaultName(pick.action), action = pick.action)))
                    ActionPick.CaptureTap -> requestCapture(CaptureTarget.NewActions(section))
                }
            }
            return
        }
        if (steps.size == 1 && !advanced) {
            // Simples: uma ação -> menu direto de edição/troca
            openActionMenu(section, steps.first(), 0, 1)
            return
        }
        // Várias ações ou modo avançado: lista
        showActionsList(section)
    }

    private fun editElse() {
        val steps = rule.elseSteps
        val choices = mutableListOf<BigDialogs.Choice>()
        choices += BigDialogs.Choice("Não fazer nada") {
            mutate { it.copy(elseSteps = emptyList()) }
        }
        choices += BigDialogs.Choice("Escolher uma ação...") {
            ActionPicker.chooseAction(activity, ActionPicker.Options(canCapture = allowCapture)) { pick ->
                when (pick) {
                    is ActionPick.Chosen -> mutate {
                        it.copy(elseSteps = listOf(Step(name = StepDescriber.defaultName(pick.action), action = pick.action)))
                    }
                    ActionPick.CaptureTap -> requestCapture(CaptureTarget.NewActions(Section.Else))
                }
            }
        }
        if (steps.isNotEmpty()) {
            choices += BigDialogs.Choice("Ver/editar ações do senão (${steps.size})") {
                showActionsList(Section.Else)
            }
            choices += BigDialogs.Choice("Limpar o senão", "Remove as ações do senão") {
                mutate { it.copy(elseSteps = emptyList()) }
            }
        }
        BigDialogs.choices(activity, "Se o texto NÃO aparecer", choices).show()
    }

    private fun showActionsList(section: Section) {
        val steps = stepsOf(section)
        val title = when (section) {
            is Section.Then -> "Ações do \"Então\""
            Section.Else -> "Ações do \"Senão\""
        }
        val choices = mutableListOf<BigDialogs.Choice>()
        steps.forEachIndexed { index, step ->
            choices += BigDialogs.Choice("${index + 1}. ${ActionPicker.stepTitle(step)}", StepDescriber.describe(step)) {
                openActionMenu(section, step, index, steps.size)
            }
        }
        choices += BigDialogs.Choice("＋ Adicionar ação") {
            ActionPicker.chooseAction(activity, ActionPicker.Options(canCapture = allowCapture)) { pick ->
                when (pick) {
                    is ActionPick.Chosen -> setSteps(section, StepTree.append(stepsOf(section), Step(name = StepDescriber.defaultName(pick.action), action = pick.action)))
                    ActionPick.CaptureTap -> requestCapture(CaptureTarget.NewActions(section))
                }
            }
        }
        if (steps.isNotEmpty()) {
            choices += BigDialogs.Choice("Limpar todas") {
                setSteps(section, emptyList())
                render()
            }
        }
        BigDialogs.choices(activity, title, choices).show()
    }

    private fun openActionMenu(section: Section, step: Step, position: Int, total: Int) {
        val steps = stepsOf(section)
        ActionPicker.editStep(
            activity,
            step,
            ActionPicker.Options(
                canCapture = allowCapture,
                canMoveUp = position > 0,
                canMoveDown = position < total - 1
            )
        ) { result ->
            when (result) {
                is StepEdit.Changed ->
                    setSteps(section, steps.map { if (it.id == step.id) result.step.copy(id = step.id) else it })

                is StepEdit.Capture ->
                    requestCapture(CaptureTarget.MovePoint(section, step.id))

                StepEdit.OpenRule -> openNestedRule(section, step)

                StepEdit.MoveUp -> moveStep(section, step.id, -1)
                StepEdit.MoveDown -> moveStep(section, step.id, 1)

                StepEdit.Remove -> BigDialogs.confirm(
                    activity,
                    "Remover esta ação?",
                    StepDescriber.describe(step),
                    "Remover"
                ) {
                    setSteps(section, steps.filterNot { it.id == step.id })
                }.show()
            }
        }
    }

    private fun moveStep(section: Section, stepId: String, delta: Int) {
        val steps = stepsOf(section)
        val path = StepTree.pathOf(steps, stepId) ?: return
        setSteps(section, StepTree.move(steps, path, delta))
    }

    /** Regra dentro de regra: abre outro editor em cima, sem perder este. */
    private fun openNestedRule(section: Section, step: Step) {
        val nested = step.action as? Action.IfElse ?: return
        RuleEditorDialog(
            activity = activity,
            initial = nested,
            initialName = step.name,
            allowCapture = false,
            onSave = { newRule, newName ->
                setSteps(
                    section,
                    stepsOf(section).map {
                        if (it.id == step.id) it.copy(name = newName, action = newRule) else it
                    }
                )
            }
        ).show()
    }

    // ---------------------------------------------------------------- condição

    private fun editCondition(index: Int) {
        val branch = rule.branches.getOrNull(index) ?: return
        promptCondition(branch.condition) { condition ->
            mutate { current ->
                current.copy(
                    branches = current.branches.mapIndexed { i, b ->
                        if (i == index) b.copy(condition = condition) else b
                    }
                )
            }
        }
    }

    private fun chooseBranchToRemove() {
        if (rule.branches.size <= 1) {
            BigDialogs.toast(activity, "A regra precisa de pelo menos uma condição.")
            return
        }
        val choices = rule.branches.mapIndexed { index, branch ->
            BigDialogs.Choice("Remover condição ${index + 1}", conditionPhrase(branch.condition)) {
                BigDialogs.confirm(
                    activity,
                    "Remover esta condição?",
                    "Também remove as ${branch.steps.size} ação(ões) dela.",
                    "Remover"
                ) {
                    mutate { it.copy(branches = it.branches.filterIndexed { i, _ -> i != index }) }
                }.show()
            }
        }
        BigDialogs.choices(activity, "Qual condição remover?", choices).show()
    }

    private fun promptCondition(current: Condition?, onDone: (Condition) -> Unit) {
        if (current is Condition.Compare) {
            PlusActionDialogs.promptCompare(activity, current, onDone)
            return
        }
        val absentNow = current is Condition.TextDisappear
        val currentText = conditionText(current)

        val dialogView = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
        }
        val appear = Button(activity).apply {
            text = "Aparecer na tela"
            textSize = 17f
            isAllCaps = false
            minHeight = dp(52)
        }
        val disappear = Button(activity).apply {
            text = "Sumir da tela"
            textSize = 17f
            isAllCaps = false
            minHeight = dp(52)
        }
        val compareBtn = Button(activity).apply {
            text = "Comparar variável (Plus)..."
            textSize = 16f
            isAllCaps = false
            minHeight = dp(48)
        }
        val input = android.widget.EditText(activity).apply {
            hint = "Texto (ex.: Aceitar)"
            textSize = 20f
            minHeight = dp(56)
            setText(currentText)
        }
        var absent = absentNow
        val updateButtons = {
            appear.text = if (absent) "Aparecer na tela" else "✓ Aparecer na tela"
            disappear.text = if (absent) "✓ Sumir da tela" else "Sumir da tela"
        }
        appear.setOnClickListener { absent = false; updateButtons() }
        disappear.setOnClickListener { absent = true; updateButtons() }
        updateButtons()

        dialogView.addView(appear, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        dialogView.addView(disappear, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        dialogView.addView(compareBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        dialogView.addView(TextView(activity).apply {
            text = "Qual texto?"
            textSize = 16f
            setPadding(0, dp(12), 0, dp(4))
        })
        dialogView.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val d = AlertDialog.Builder(activity)
            .setTitle("Quando isso deve acontecer?")
            .setView(dialogView)
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancelar", null)
            .create()
        compareBtn.setOnClickListener {
            d.dismiss()
            PlusActionDialogs.promptCompare(activity, null, onDone)
        }
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = input.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) {
                    input.error = "Digite o texto"
                    return@setOnClickListener
                }
                d.dismiss()
                val condition = if (absent) {
                    Condition.TextDisappear(StepDescriber.query(text))
                } else {
                    Condition.TextAppear(StepDescriber.query(text))
                }
                onDone(condition)
            }
        }
        d.show()
    }

    // ---------------------------------------------------------------- estado

    private fun stepsOf(section: Section): List<Step> = section.actions(rule)

    private fun setSteps(section: Section, steps: List<Step>) {
        mutate { current -> section.replaceActions(current, steps) }
    }

    private fun mutate(transform: (Action.IfElse) -> Action.IfElse) {
        rule = transform(rule)
        render()
        onChanged(rule, name)
    }

    private fun save() {
        if (rule.branches.isEmpty()) {
            BigDialogs.toast(activity, "Escolha quando a regra deve acontecer.")
            return
        }
        val hasActions = rule.branches.any { it.steps.isNotEmpty() } || rule.elseSteps.isNotEmpty()
        if (!hasActions) {
            BigDialogs.toast(activity, "Escolha o que fazer quando acontecer.")
            return
        }
        val finalName = name?.takeIf { it.isNotBlank() } ?: defaultName(rule)
        finished = true
        dialog.dismiss()
        onSave(rule, finalName)
    }

    /** Fecha mantendo o que já foi aplicado no rascunho (o editor tem "Desfazer"). */
    private fun close() {
        finished = true
        dialog.dismiss()
        onClosed()
    }

    private fun requestCapture(target: CaptureTarget) {
        finished = true
        dialog.dismiss()
        onCaptureRequested(rule, name, target)
    }

    // ---------------------------------------------------------------- helpers

    private fun defaultName(current: Action.IfElse): String =
        StepDescriber.describeRuleTitle(current)

        private fun conditionText(condition: Condition?): String = when (condition) {
        is Condition.TextAppear -> condition.query.value
        is Condition.TextDisappear -> condition.query.value
        is Condition.Compare -> "${condition.left} ${condition.op} ${condition.right}"
        else -> ""
    }

    private fun conditionPhrase(condition: Condition): String = when (condition) {
        is Condition.TextAppear -> "Aparecer o texto \"${condition.query.value}\""
        is Condition.TextDisappear -> "Sumir o texto \"${condition.query.value}\""
        is Condition.Delay -> "Esperar ${condition.ms / 1000}s"
        is Condition.Compare -> StepDescriber.describeCompare(condition)
        Condition.None -> "Sempre"
    }

    private fun summaryText(): String {
        val b = rule.branches.firstOrNull() ?: return "Regra ainda não configurada."
        val cond = conditionPhrase(b.condition)
        val thenText = when {
            b.steps.isEmpty() -> "(nenhuma ação)"
            b.steps.size == 1 -> StepDescriber.describe(b.steps.first())
            else -> "${b.steps.size} ações"
        }
        val elseText = when {
            rule.elseSteps.isEmpty() -> "Não fazer nada"
            rule.elseSteps.size == 1 -> StepDescriber.describe(rule.elseSteps.first())
            else -> "${rule.elseSteps.size} ações"
        }
        val extra = if (rule.branches.size > 1) "\n(+ ${rule.branches.size - 1} outra(s) condição(ões))" else ""
        return "Quando: $cond\nEntão: $thenText\nSe não: $elseText$extra"
    }

    private fun isComplex(r: Action.IfElse): Boolean {
        if (r.branches.size > 1) return true
        if ((r.branches.firstOrNull()?.steps?.size ?: 0) > 1) return true
        if (r.elseSteps.size > 1) return true
        if (r.waitMs > 0) return true
        val hasNested = (r.branches.flatMap { it.steps } + r.elseSteps).any { it.action is Action.IfElse }
        return hasNested
    }

    private fun formatSeconds(ms: Long): String {
        val s = ms / 1000.0
        return if (ms % 1000L == 0L) "${ms / 1000} s" else String.format(java.util.Locale("pt", "BR"), "%.1f s", s)
    }

    private fun dp(value: Int): Int = BigDialogs.dp(activity, value)

    // ---------------------------------------------------------------- views

    private fun sectionTitle(text: String): TextView =
        TextView(activity).apply {
            this.text = text
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(14), 0, dp(4))
        }

    private fun hint(text: String): TextView =
        TextView(activity).apply {
            this.text = text
            textSize = 15f
            setPadding(dp(4), dp(2), dp(4), dp(8))
        }.also { body.addView(it) }

    private fun actionButton(title: String, subtitle: String? = null, onClick: () -> Unit): Button =
        Button(activity).apply {
            text = subtitle?.let { "$title\n$it" } ?: title
            textSize = 17f
            isAllCaps = false
            isSingleLine = false
            maxLines = 3
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minHeight = dp(56)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
}

/** Ações de um ramo da regra. */
fun RuleEditorDialog.Section.actions(rule: Action.IfElse): List<Step> = when (this) {
    is RuleEditorDialog.Section.Then -> rule.branches.getOrNull(branchIndex)?.steps.orEmpty()
    RuleEditorDialog.Section.Else -> rule.elseSteps
}

/** Devolve a regra com as ações do ramo trocadas. */
fun RuleEditorDialog.Section.replaceActions(rule: Action.IfElse, steps: List<Step>): Action.IfElse =
    when (this) {
        is RuleEditorDialog.Section.Then -> rule.copy(
            branches = rule.branches.mapIndexed { index, branch ->
                if (index == branchIndex) branch.copy(steps = steps) else branch
            }
        )
        RuleEditorDialog.Section.Else -> rule.copy(elseSteps = steps)
    }
