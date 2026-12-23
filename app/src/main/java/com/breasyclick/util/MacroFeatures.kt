package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.LoopMode
import com.breasyclick.model.Macro
import com.breasyclick.model.Step

object MacroFeatures {

    fun usesPlus(macro: Macro): Boolean = macro.steps.any { stepUsesPlus(it) }

    private fun stepUsesPlus(step: Step): Boolean {
        if (step.condition.usesPlus()) return true
        return when (val a = step.action) {
            is Action.GetText,
            is Action.SetVariable,
            is Action.LaunchApp,
            is Action.HttpRequest,
            is Action.Notify,
            is Action.StartRoutine -> true
            is Action.IfElse -> a.branches.any { branch ->
                branch.condition.usesPlus() || branch.steps.any { stepUsesPlus(it) }
            } || a.elseSteps.any { stepUsesPlus(it) }
            is Action.Loop -> a.condition.usesPlus() || a.body.any { stepUsesPlus(it) }
            else -> false
        }
    }

    private fun Condition.usesPlus(): Boolean = this is Condition.Compare
}
