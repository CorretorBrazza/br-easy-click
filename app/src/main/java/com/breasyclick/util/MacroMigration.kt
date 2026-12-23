package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.LoopMode
import com.breasyclick.model.Macro
import com.breasyclick.model.Step

object MacroMigration {

    const val CURRENT_SCHEMA = 3

    fun upgrade(macros: List<Macro>): List<Macro> = macros.map { macro ->
        macro.copy(steps = StepTree.ensureUniqueIds(migrateSteps(macro.steps)))
    }

    fun migrateSteps(steps: List<Step>): List<Step> =
        StepTree.ensureUniqueIds(steps.flatMap { migrateStep(it) })

    private fun migrateStep(step: Step): List<Step> {
        val migratedAction = migrateAction(step.action)
        val base = step.copy(condition = Condition.None, action = migratedAction)
        return when (val c = step.condition) {
            Condition.None -> listOf(base)
            is Condition.Delay -> listOf(Step(action = Action.Wait(c.ms.coerceAtLeast(0)))) + base
            is Condition.TextAppear ->
                listOf(Step(action = Action.WaitText(c.query, timeoutMs = step.timeoutMs ?: 15_000, absent = false))) + base
            is Condition.TextDisappear ->
                listOf(Step(action = Action.WaitText(c.query, timeoutMs = step.timeoutMs ?: 15_000, absent = true))) + base
            is Condition.Compare -> listOf(base.copy(condition = c))
        }
    }

    private fun migrateAction(action: Action): Action = when (action) {
        is Action.IfElse -> action.copy(
            branches = action.branches.map { b -> b.copy(steps = migrateSteps(b.steps)) },
            elseSteps = migrateSteps(action.elseSteps)
        )
        is Action.Loop -> action.copy(body = migrateSteps(action.body))
        else -> action
    }
}
