package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import com.breasyclick.model.Trigger
import java.util.Locale

/**
 * Descrições em português claro, sem termos técnicos.
 * Mantido puro (sem Android) para poder ser testado na JVM.
 */
object StepDescriber {

    fun describe(step: Step): String {
        val condition = describeCondition(step.condition)
        val action = describeAction(step.action)
        return if (condition == null) action else "$condition → $action"
    }

    fun describeAction(action: Action): String = when (action) {
        is Action.TapPoint -> "Tocar no ponto marcado"
        is Action.TapNode -> "Tocar em \"${action.query.value}\""
        is Action.Swipe -> describeSwipe(action)
        is Action.Global -> when (action.kind) {
            com.breasyclick.model.GlobalKind.BACK -> "Apertar Voltar"
            com.breasyclick.model.GlobalKind.HOME -> "Ir para a tela inicial"
            com.breasyclick.model.GlobalKind.NOTIFICATIONS -> "Abrir as notificações"
        }
        is Action.Wait -> "Esperar ${formatSeconds(action.ms)}"
        is Action.WaitText -> {
            val verb = if (action.absent) "sumir" else "aparecer"
            "Esperar o texto \"${action.query.value}\" $verb (até ${formatSeconds(action.timeoutMs)})"
        }
        is Action.IfElse -> describeIfElse(action)
    }

    fun describeCondition(condition: Condition): String? = when (condition) {
        Condition.None -> null
        is Condition.Delay -> "Depois de ${formatSeconds(condition.ms)}"
        is Condition.TextAppear -> "Se aparecer \"${condition.query.value}\""
        is Condition.TextDisappear -> "Se não aparecer \"${condition.query.value}\""
    }

    fun triggerLabel(trigger: Trigger): String = when (trigger) {
        Trigger.Manual -> "Quando eu apertar ▶"
        is Trigger.OnTextAppear -> "Quando aparecer \"${trigger.query.value}\""
    }

    fun repeatLabel(repeat: RepeatPolicy): String = when (repeat) {
        RepeatPolicy.Once -> "Uma vez"
        is RepeatPolicy.N -> "${repeat.count} vezes"
        RepeatPolicy.Infinite -> "Repetir até parar"
    }

    fun query(value: String): TextQuery = TextQuery(value.trim())

    private fun describeSwipe(action: Action.Swipe): String {
        val dx = action.x2Pct - action.x1Pct
        val dy = action.y2Pct - action.y1Pct
        return if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
            if (dy < 0) "Deslizar para cima" else "Deslizar para baixo"
        } else {
            if (dx < 0) "Deslizar para a esquerda" else "Deslizar para a direita"
        }
    }

    private fun describeIfElse(action: Action.IfElse): String {
        val first: Branch? = action.branches.firstOrNull()
        if (first == null) {
            val elseAction = action.elseSteps.firstOrNull()
            return elseAction?.let { "Senão: ${describeAction(it.action)}" } ?: "Regra vazia"
        }

        val condition = describeCondition(first.condition) ?: "Sempre que executar"
        val thenAction = first.steps.firstOrNull()
            ?.let { describeAction(it.action) }
            ?: "não fazer nada"
        val elseAction = action.elseSteps.firstOrNull()
            ?.let { " • senão: ${describeAction(it.action)}" }
            .orEmpty()
        val extra = if (action.branches.size > 1) {
            " (+${action.branches.size - 1} regra(s))"
        } else {
            ""
        }
        return "$condition → $thenAction$elseAction$extra"
    }

    private fun formatSeconds(ms: Long): String {
        if (ms % 1000L == 0L) return "${ms / 1000} s"
        return String.format(Locale("pt", "BR"), "%.1f s", ms / 1000.0)
    }
}
