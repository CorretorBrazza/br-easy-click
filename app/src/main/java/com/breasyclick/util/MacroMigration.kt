package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.Macro
import com.breasyclick.model.Step
import kotlin.math.abs

/**
 * Converte macros do formato antigo (condição + ação no mesmo passo) para o
 * formato simples: cada passo é UMA coisa (esperar, tocar, deslizar...).
 *
 * Regras:
 * - Condition.Delay      -> Action.Wait
 * - Condition.TextAppear -> Action.WaitText
 * - Condition.TextDisappear -> Action.WaitText(absent = true)
 *
 * Quando o passo antigo tinha condição E ação real, ele vira dois passos
 * (primeiro espera, depois executa), preservando o comportamento original.
 * O "delay" criado pelo editor antigo (que tocava no centro da tela) é
 * descartado, pois era um bug.
 */
object MacroMigration {

    const val CURRENT_SCHEMA = 2

    fun upgrade(macros: List<Macro>): List<Macro> = macros.map { macro ->
        macro.copy(steps = migrateSteps(macro.steps))
    }

    fun migrateSteps(steps: List<Step>): List<Step> =
        StepTree.ensureUniqueIds(steps.flatMap { migrateStep(it) })

    private fun migrateStep(step: Step): List<Step> {
        val migratedAction = migrateAction(step.action)
        val base = step.copy(condition = Condition.None, action = migratedAction, name = null)

        return when (val condition = step.condition) {
            Condition.None -> listOf(base)

            is Condition.Delay -> {
                val wait = Step(
                    name = StepDescriber.defaultName(Action.Wait(condition.ms.coerceAtLeast(0L))),
                    action = Action.Wait(condition.ms.coerceAtLeast(0L))
                )
                if (isSyntheticDelayTap(step)) listOf(wait) else listOf(wait, base)
            }

            is Condition.TextAppear -> listOf(
                Step(
                    name = "Esperar texto",
                    action = Action.WaitText(
                        query = condition.query,
                        timeoutMs = step.timeoutMs ?: 15_000
                    )
                ),
                base
            )

            is Condition.TextDisappear -> listOf(
                Step(
                    name = "Esperar texto sumir",
                    action = Action.WaitText(
                        query = condition.query,
                        timeoutMs = step.timeoutMs ?: 15_000,
                        absent = true
                    )
                ),
                base
            )

            is Condition.Compare -> listOf(base)
        }
    }

    private fun migrateAction(action: Action): Action = when (action) {
        is Action.IfElse -> action.copy(
            branches = action.branches.map { it.copy(steps = migrateSteps(it.steps)) },
            elseSteps = migrateSteps(action.elseSteps)
        )
        else -> action
    }

    /**
     * O editor antigo criava Delay como um TapPoint(0.5, 0.5) só para "ter ação".
     * Detectamos esse caso para não manter o clique acidental no centro da tela.
     */
    private fun isSyntheticDelayTap(step: Step): Boolean {
        val tap = step.action as? Action.TapPoint ?: return false
        val looksLikeCenter = abs(tap.xPct - 0.5f) < 0.001f && abs(tap.yPct - 0.5f) < 0.001f
        return looksLikeCenter && step.name?.startsWith("Delay", ignoreCase = true) == true
    }
}
