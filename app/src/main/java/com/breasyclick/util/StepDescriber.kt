package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.CompareOp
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
        is Action.GetText -> {
            val target = action.saveTo.firstOrNull() ?: action.saveRawTo ?: "variável"
            "Ler texto da tela → {$target}"
        }
        is Action.SetVariable -> "Definir {${action.name}} = ${if (action.valueFromVar) "{${action.value}}" else "\"${action.value}\""}"
        is Action.LaunchApp -> "Abrir app (${action.packageName})"
        is Action.HttpRequest -> "${action.method} ${action.url}"
        is Action.Notify -> "Notificar: ${action.title}"
        is Action.StartRoutine -> "Executar rotina (${action.macroId})"
        is Action.IfElse -> describeIfElse(action)
        Action.Stop -> "Parar a rotina"
        Action.GoToStart -> "Voltar ao início da rotina"
        is Action.GoToStep -> "Ir para o passo ${action.stepIndex + 1}"
    }

    /**
     * Nome curto usado na lista de passos. Antes o passo nascia com o nome da
     * ação antiga ("Toque 3") e continuava errado depois de trocar o tipo.
     */
    fun defaultName(action: Action): String = when (action) {
        is Action.TapPoint -> "Toque na tela"
        is Action.TapNode -> "Toque em \"${action.query.value}\""
        is Action.Swipe -> describeSwipe(action)
        is Action.Global -> when (action.kind) {
            com.breasyclick.model.GlobalKind.BACK -> "Apertar Voltar"
            com.breasyclick.model.GlobalKind.HOME -> "Ir para a tela inicial"
            com.breasyclick.model.GlobalKind.NOTIFICATIONS -> "Abrir as notificações"
        }
        is Action.Wait -> "Esperar ${formatSeconds(action.ms)}"
        is Action.WaitText -> "Esperar texto"
        is Action.GetText -> "Ler texto da tela"
        is Action.SetVariable -> "Definir variável"
        is Action.LaunchApp -> "Abrir app"
        is Action.HttpRequest -> "Requisição HTTP"
        is Action.Notify -> "Notificar"
        is Action.StartRoutine -> "Executar rotina"
        is Action.IfElse -> "Quando acontecer algo"
        Action.Stop -> "Parar a rotina"
        Action.GoToStart -> "Voltar ao início"
        is Action.GoToStep -> "Ir para o passo ${action.stepIndex + 1}"
    }

    /** Título resumido de uma regra para a lista de passos. */
    fun describeRuleTitle(action: Action.IfElse): String {
        val first = action.branches.firstOrNull() ?: return "Quando acontecer algo"
        return describeCondition(first.condition) ?: "Sempre"
    }

    fun describeCondition(condition: Condition): String? = when (condition) {
        Condition.None -> null
        is Condition.Delay -> "Depois de ${formatSeconds(condition.ms)}"
        is Condition.TextAppear -> "Se aparecer \"${condition.query.value}\""
        is Condition.TextDisappear -> "Se não aparecer \"${condition.query.value}\""
        is Condition.Compare -> describeCompare(condition)
    }

    fun describeCompare(c: Condition.Compare): String {
        val left = if (c.leftIsVar) "{${c.left}}" else "\"${c.left}\""
        val right = if (c.rightIsVar) "{${c.right}}" else "\"${c.right}\""
        val op = when (c.op) {
            CompareOp.EQ -> "=="
            CompareOp.NEQ -> "!="
            CompareOp.GT -> ">"
            CompareOp.LT -> "<"
            CompareOp.GTE -> ">="
            CompareOp.LTE -> "<="
            CompareOp.CONTAINS -> "contém"
            CompareOp.NOT_CONTAINS -> "não contém"
            CompareOp.REGEX -> "regex"
            CompareOp.IS_EMPTY -> "está vazio"
            CompareOp.NOT_EMPTY -> "não está vazio"
        }
        return if (c.op == CompareOp.IS_EMPTY || c.op == CompareOp.NOT_EMPTY) "Se $left $op" else "Se $left $op $right"
    }

    fun triggerLabel(trigger: Trigger): String = when (trigger) {
        Trigger.Manual -> "Quando eu apertar ▶"
        is Trigger.OnTextAppear -> "Quando aparecer \"${trigger.query.value}\""
    }

    fun repeatLabel(repeat: RepeatPolicy): String = when (repeat) {
        RepeatPolicy.Once -> "Uma vez"
        is RepeatPolicy.N -> "${repeat.count} vezes"
        RepeatPolicy.Infinite -> "Repetir até parar"
        is RepeatPolicy.ForDuration -> "Por ${formatDuration(repeat.ms)}"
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
        val wait = if (action.waitMs > 0) " (até ${formatDuration(action.waitMs)})" else ""
        if (first == null) {
            val elseAction = action.elseSteps.firstOrNull()
            return elseAction?.let { "Senão: ${describeAction(it.action)}" } ?: "Regra vazia"
        }

        val condition = describeCondition(first.condition) ?: "Sempre que executar"
        val thenAction = when {
            first.steps.isEmpty() -> "não fazer nada"
            first.steps.size == 1 -> describeAction(first.steps[0].action)
            else -> "${first.steps.size} ações"
        }
        val elseAction = action.elseSteps.firstOrNull()
            ?.let {
                val label = if (action.elseSteps.size == 1) {
                    describeAction(it.action)
                } else {
                    "${action.elseSteps.size} ações"
                }
                " • senão: $label"
            }
            .orEmpty()
        val extra = if (action.branches.size > 1) {
            " (+${action.branches.size - 1} regra(s))"
        } else {
            ""
        }
        return "$condition$wait → $thenAction$elseAction$extra"
    }

    private fun formatDuration(ms: Long): String = when {
        ms >= 60_000L && ms % 60_000L == 0L -> "${ms / 60_000L} min"
        ms >= 60_000L -> String.format(Locale("pt", "BR"), "%.1f min", ms / 60_000.0)
        else -> formatSeconds(ms)
    }

    private fun formatSeconds(ms: Long): String {
        if (ms % 1000L == 0L) return "${ms / 1000} s"
        return String.format(Locale("pt", "BR"), "%.1f s", ms / 1000.0)
    }
}
