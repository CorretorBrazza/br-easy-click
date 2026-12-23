package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import com.breasyclick.model.Trigger
import java.util.Locale

/** Descrições em português claro, sem termos técnicos. Mantido puro (sem Android) para testes JVM. */
object StepDescriber {

    fun describe(step: Step): String {
        val condition = describeCondition(step.condition)
        val action = describeAction(step.action)
        return if (condition == null) action else "$condition ⇒ $action"
    }

    fun describeAction(action: Action): String = when (action) {
        is Action.TapPoint -> "Tocar no ponto marcado"
        is Action.TapNode -> "Tocar em \"${action.query.value}\""
        is Action.Swipe -> describeSwipe(action)
        is Action.Global -> when (action.kind) {
            com.breasyclick.model.GlobalKind.BACK -> "Apertar Voltar"
            com.breasyclick.model.GlobalKind.HOME -> "Ir para a tela inicial"
            com.breasyclick.model.GlobalKind.NOTIFICATIONS -> "Abrir notificações"
        }
        is Action.Wait -> "Esperar ${formatSeconds(action.ms)}"
        is Action.WaitText ->
            if (action.absent) "Esperar \"${action.query.value}\" sumir (até ${formatSeconds(action.timeoutMs)})"
            else "Esperar \"${action.query.value}\" aparecer (até ${formatSeconds(action.timeoutMs)})"
        is Action.IfElse -> {
            val branch = action.branches.firstOrNull()
            "Se ${branch?.let { describeCondition(it.condition) } ?: "condição"} (até ${formatSeconds(action.waitMs)}) " +
                "então ${action.branches.firstOrNull()?.steps?.size ?: 0} ação(ões), senão ${action.elseSteps.size}"
        }
        is Action.Loop -> describeLoop(action)
        Action.BreakLoop -> "Sair do loop"
        Action.ContinueLoop -> "Próxima tentativa do loop"
        is Action.GetText -> "Ler \"${action.regex ?: action.query.value}\""
        is Action.SetVariable -> "Definir {${action.name}} = \"${action.value}\""
        is Action.LaunchApp -> "Abrir app ${action.packageName}"
        is Action.HttpRequest -> "${action.method} ${action.url}"
        is Action.Notify -> "Notificar \"${action.title}\""
        is Action.StartRoutine -> "Executar outra rotina"
        Action.Stop -> "Parar a rotina"
        Action.GoToStart -> "Voltar ao início (legado)"
        is Action.GoToStep -> "Ir para o passo ${action.stepIndex + 1} (legado)"
    }

    private fun describeLoop(action: Action.Loop): String = when (action.mode) {
        com.breasyclick.model.LoopMode.UNTIL ->
            "Repetir ATÉ ${describeCondition(action.condition) ?: "condição"} (${action.body.size} ação(ões))"
        com.breasyclick.model.LoopMode.WHILE ->
            "Repetir ENQUANTO ${describeCondition(action.condition) ?: "condição"} (${action.body.size} ação(ões))"
        com.breasyclick.model.LoopMode.TIMES ->
            "Repetir ${action.times} vez(es) (${action.body.size} ação(ões))"
        com.breasyclick.model.LoopMode.DURATION ->
            "Repetir por ${formatSeconds(action.timeoutMs)} (${action.body.size} ação(ões))"
        com.breasyclick.model.LoopMode.FOREVER ->
            "Repetir sem fim (${action.body.size} ação(ões))"
    }

    fun describeCondition(condition: Condition): String? = when (condition) {
        Condition.None -> null
        is Condition.Delay -> "esperar ${formatSeconds(condition.ms)}"
        is Condition.TextAppear -> "aparecer \"${condition.query.value}\""
        is Condition.TextDisappear -> "não aparecer \"${condition.query.value}\""
        is Condition.Compare ->
            "${condition.left} ${compareSymbol(condition.op)} ${condition.right}"
    }

    private fun compareSymbol(op: com.breasyclick.model.CompareOp): String = when (op) {
        com.breasyclick.model.CompareOp.EQ -> "="
        com.breasyclick.model.CompareOp.NEQ -> "≠"
        com.breasyclick.model.CompareOp.GT -> ">"
        com.breasyclick.model.CompareOp.LT -> "<"
        com.breasyclick.model.CompareOp.GTE -> "≥"
        com.breasyclick.model.CompareOp.LTE -> "≤"
        com.breasyclick.model.CompareOp.CONTAINS -> "contém"
        com.breasyclick.model.CompareOp.NOT_CONTAINS -> "não contém"
        com.breasyclick.model.CompareOp.REGEX -> "combina com"
        com.breasyclick.model.CompareOp.IS_EMPTY -> "está vazio"
        com.breasyclick.model.CompareOp.NOT_EMPTY -> "não está vazio"
    }

    fun describeSwipe(action: Action.Swipe): String {
        val dx = action.x2Pct - action.x1Pct
        val dy = action.y2Pct - action.y1Pct
        val dir = when {
            kotlin.math.abs(dx) > kotlin.math.abs(dy) -> if (dx > 0) "para a direita" else "para a esquerda"
            dy < 0 -> "para cima"
            else -> "para baixo"
        }
        return "Deslizar $dir"
    }

    fun defaultName(action: Action): String = when (action) {
        is Action.TapPoint -> "Tocar na tela"
        is Action.TapNode -> "Tocar em \"${action.query.value}\""
        is Action.Swipe -> describeSwipe(action)
        is Action.Global -> describeAction(action)
        is Action.Wait -> "Esperar ${formatSeconds(action.ms)}"
        is Action.WaitText -> if (action.absent) "Esperar sumir" else "Esperar texto"
        is Action.IfElse -> "Se / Senão"
        is Action.Loop -> when (action.mode) {
            com.breasyclick.model.LoopMode.UNTIL -> "Repetir até condição"
            com.breasyclick.model.LoopMode.WHILE -> "Repetir enquanto"
            com.breasyclick.model.LoopMode.TIMES -> "Repetir vezes"
            com.breasyclick.model.LoopMode.DURATION -> "Repetir por tempo"
            com.breasyclick.model.LoopMode.FOREVER -> "Repetir sempre"
        }
        Action.BreakLoop -> "Sair do loop"
        Action.ContinueLoop -> "Próxima tentativa"
        is Action.GetText -> "Ler texto da tela"
        is Action.SetVariable -> "Definir variável"
        is Action.LaunchApp -> "Abrir aplicativo"
        is Action.HttpRequest -> "Enviar webhook"
        is Action.Notify -> "Enviar notificação"
        is Action.StartRoutine -> "Executar rotina"
        Action.Stop -> "Parar rotina"
        Action.GoToStart -> "Voltar ao início"
        is Action.GoToStep -> "Ir para o passo ${action.stepIndex + 1}"
    }

    fun repeatLabel(repeat: RepeatPolicy): String = when (repeat) {
        RepeatPolicy.Once -> "Uma vez"
        is RepeatPolicy.N -> "${repeat.count} vez(es)"
        RepeatPolicy.Infinite -> "Sem fim"
        is RepeatPolicy.ForDuration -> "Por ${formatSeconds(repeat.ms, showMs = false)}"
    }

    fun triggerLabel(trigger: Trigger): String = when (trigger) {
        Trigger.Manual -> "Quando eu apertar ▶"
        is Trigger.OnTextAppear -> "Quando aparecer \"${trigger.query.value}\""
    }

    fun query(text: String): TextQuery = TextQuery(value = text.trim())

    fun formatSeconds(ms: Long, showMs: Boolean = false): String {
        if (ms < 1000 && showMs) return "${ms}ms"
        val seconds = ms / 1000.0
        return if (seconds % 1.0 == 0.0) "${seconds.toLong()}s" else
            String.format(Locale.US, "%.1fs", seconds)
    }
}
