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
 * Editor da regra "Se/Senão" que fica aberto enquanto o usuário trabalha.
 *
 * Antes só existia "Recriar a regra": apagava tudo e abria um construtor vazio,
 * e a regra nova ia para o fim da rotina. Agora o diálogo abre preenchido, edita
 * condições e ações (inclusive as de dentro) e devolve a regra pronta para ser
 * salva **no mesmo lugar**.
 *
 * Cada mudança é aplicada na hora pelo [onChanged]; "Fechar" mantém o que foi
 * feito (o editor tem "Desfazer") e "Salvar regra" só confirma e fecha.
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
            .setTitle("Regra Se/Senão")
            .setView(scroll)
            .setPositiveButton("Salvar regra", null)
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
            render()
        }
        dialog.setOnDismissListener { if (!finished) onClosed() }
        dialog.show()
    }

    // ---------------------------------------------------------------- render

    private fun render() {
        body.removeAllViews()

        hint("As mudanças valem na hora. Para voltar atrás, use \"Desfazer\" no editor.")

        // Nome
        body.addView(
            actionButton("Nome: ${name?.takeIf { it.isNotBlank() } ?: defaultName(rule)}", null) {
                BigDialogs.promptText(
                    activity,
                    "Nome da regra",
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

        // Espera da condição
        val waitLabel = if (rule.waitMs > 0) {
            "Esperar até ${StepDescriber.describeAction(Action.Wait(rule.waitMs)).removePrefix("Esperar ")} pela condição"
        } else {
            "Olhar a condição na hora"
        }
        body.addView(actionButton(waitLabel, "Quanto tempo esperar antes de usar o \"senão\"") {
            BigDialogs.promptNumber(
                activity,
                "Esperar a condição por (segundos)",
                "0 = olhar na hora",
                rule.waitMs / 1000L
            ) { seconds ->
                mutate { it.copy(waitMs = (seconds * 1000L).coerceIn(0L, 10 * 60_000L)) }
            }.show()
        })

        if (rule.branches.isEmpty()) {
            body.addView(
                actionButton("Adicionar condição", "Ex.: se aparecer \"Aceitar\" na tela") {
                    promptCondition(null) { condition ->
                        mutate { it.copy(branches = it.branches + Branch(condition, emptyList())) }
                    }
                }
            )
        } else {
            rule.branches.forEachIndexed { index, branch ->
                renderBranch(index, branch)
            }
            body.addView(actionButton("Adicionar outra condição", "Senão, se aparecer outro texto...") {
                promptCondition(null) { condition ->
                    mutate { it.copy(branches = it.branches + Branch(condition, emptyList())) }
                }
            })
        }
        renderElse()

        if (rule.branches.isEmpty() && rule.elseSteps.isEmpty()) {
            body.addView(
                TextView(activity).apply {
                    text = "Esta regra ainda não tem ações. Toque em \"Adicionar ação\"."
                    textSize = 15f
                    setPadding(0, dp(8), 0, dp(8))
                }
            )
        }
    }

    private fun renderBranch(index: Int, branch: Branch) {
        header(StepDescriber.describeCondition(branch.condition) ?: "Sempre")
        if (branch.steps.isEmpty()) {
            hint("Nenhuma ação neste ramo.")
        }
        branch.steps.forEachIndexed { position, step ->
            addActionRow(Section.Then(index), step, position, branch.steps.size)
        }
        body.addView(
            actionButton("Adicionar ação no \"se\"", null) {
                addAction(Section.Then(index))
            }
        )
        body.addView(
            row(
                smallButton("Editar condição") { editCondition(index) },
                if (rule.branches.size > 1) {
                    smallButton("Remover condição") { removeBranch(index) }
                } else {
                    null
                }
            )
        )
    }

    private fun renderElse() {
        header("Senão (quando nenhuma condição acontecer)")
        if (rule.elseSteps.isEmpty()) {
            hint("Nenhuma ação no senão. É opcional.")
        }
        rule.elseSteps.forEachIndexed { position, step ->
            addActionRow(Section.Else, step, position, rule.elseSteps.size)
        }
        body.addView(
            actionButton("Adicionar ação no \"senão\"", null) {
                addAction(Section.Else)
            }
        )
        if (rule.elseSteps.isNotEmpty()) {
            body.addView(
                row(smallButton("Limpar senão") { confirmClearElse() })
            )
        }
    }

    private fun addActionRow(section: Section, step: Step, position: Int, total: Int) {
        val title = "${position + 1}. ${ActionPicker.stepTitle(step)}"
        val detail = StepDescriber.describe(step)
        body.addView(
            actionButton(title, detail) {
                openActionMenu(section, step, position, total)
            }
        )
    }

    // ---------------------------------------------------------------- menu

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
                    "Excluir esta ação da regra?",
                    StepDescriber.describe(step),
                    "Excluir"
                ) {
                    setSteps(section, steps.filterNot { it.id == step.id })
                }.show()
            }
        }
    }

    private fun addAction(section: Section) {
        ActionPicker.chooseAction(activity, ActionPicker.Options(canCapture = allowCapture)) { pick ->
            when (pick) {
                is ActionPick.Chosen -> {
                    val step = Step(
                        name = StepDescriber.defaultName(pick.action),
                        action = pick.action
                    )
                    setSteps(section, StepTree.append(stepsOf(section), step))
                }
                ActionPick.CaptureTap -> requestCapture(CaptureTarget.NewActions(section))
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

    private fun promptCondition(current: Condition?, onDone: (Condition) -> Unit) {
        val dialogView = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
        }
        val appear = Button(activity).apply {
            text = "Aparecer na tela"
            textSize = 17f
            isAllCaps = false
        }
        val disappear = Button(activity).apply {
            text = "Sumir da tela"
            textSize = 17f
            isAllCaps = false
        }
        val input = android.widget.EditText(activity).apply {
            hint = "Texto da condição (ex.: Aceitar)"
            textSize = 20f
            minHeight = dp(56)
            val value = when (current) {
                is Condition.TextAppear -> current.query.value
                is Condition.TextDisappear -> current.query.value
                else -> ""
            }
            setText(value)
        }
        var absent = current is Condition.TextDisappear
        val updateButtons = {
            appear.text = if (absent) "Aparecer na tela" else "✓ Aparecer na tela"
            disappear.text = if (absent) "✓ Sumir da tela" else "Sumir da tela"
        }
        appear.setOnClickListener { absent = false; updateButtons() }
        disappear.setOnClickListener { absent = true; updateButtons() }
        updateButtons()

        dialogView.addView(appear, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        dialogView.addView(disappear, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        dialogView.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Condição da regra")
            .setView(dialogView)
            .setPositiveButton("OK", null)
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = input.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) {
                    input.error = "Digite o texto da condição"
                    return@setOnClickListener
                }
                dialog.dismiss()
                val condition = if (absent) {
                    Condition.TextDisappear(StepDescriber.query(text))
                } else {
                    Condition.TextAppear(StepDescriber.query(text))
                }
                onDone(condition)
            }
        }
        dialog.show()
    }

    private fun removeBranch(index: Int) {
        if (rule.branches.size <= 1) {
            BigDialogs.toast(activity, "A regra precisa de pelo menos uma condição.")
            return
        }
        val branch = rule.branches[index]
        BigDialogs.confirm(
            activity,
            "Remover esta condição?",
            "Também remove as ${branch.steps.size} ação(ões) dela.",
            "Remover"
        ) {
            mutate { it.copy(branches = it.branches.filterIndexed { i, _ -> i != index }) }
        }.show()
    }

    private fun confirmClearElse() {
        BigDialogs.confirm(
            activity,
            "Limpar o senão?",
            "Remove as ${rule.elseSteps.size} ação(ões) do senão.",
            "Limpar"
        ) {
            mutate { it.copy(elseSteps = emptyList()) }
        }.show()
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
        if (rule.branches.isEmpty() && rule.elseSteps.isEmpty()) {
            BigDialogs.toast(activity, "Adicione ao menos uma ação dentro da regra.")
            return
        }
        val finalName = name?.takeIf { it.isNotBlank() } ?: defaultName(rule)
        finished = true
        dialog.dismiss()
        onSave(rule, finalName)
    }

    /** Fecha mantendo o que já foi aplicado na rotina (o editor tem "Desfazer"). */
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

    // ---------------------------------------------------------------- views

    private fun defaultName(current: Action.IfElse): String =
        if (current.branches.size <= 1) {
            StepDescriber.describeRuleTitle(current)
        } else {
            "Regra (${current.branches.size} condições)"
        }

    private fun header(text: String) {
        body.addView(
            TextView(activity).apply {
                this.text = text
                textSize = 18f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, dp(14), 0, dp(4))
            }
        )
    }

    private fun hint(text: String) {
        body.addView(
            TextView(activity).apply {
                this.text = text
                textSize = 15f
                setPadding(dp(8), dp(2), 0, dp(4))
            }
        )
    }

    private fun actionButton(title: String, subtitle: String?, onClick: () -> Unit): Button =
        Button(activity).apply {
            text = subtitle?.let { "$title\n$it" } ?: title
            textSize = 17f
            isAllCaps = false
            isSingleLine = false
            maxLines = 3
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minHeight = dp(56)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            }
        }

    private fun smallButton(text: String, onClick: () -> Unit): Button =
        Button(activity).apply {
            this.text = text
            textSize = 15f
            isAllCaps = false
            minHeight = dp(44)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginEnd = dp(6)
                bottomMargin = dp(8)
            }
        }

    private fun row(vararg views: Button?): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
            views.filterNotNull().forEach {
                addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
        }

    private fun dp(value: Int): Int = BigDialogs.dp(activity, value)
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
