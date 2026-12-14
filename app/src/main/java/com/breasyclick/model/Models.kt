package com.breasyclick.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class Macro(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val targetPackage: String,
    val startTrigger: Trigger = Trigger.Manual,
    val steps: List<Step> = emptyList(),
    val repeat: RepeatPolicy = RepeatPolicy.Once,
    /**
     * Pausa entre uma ação e a próxima, em milissegundos. Vale para a rotina
     * inteira e é o único controle de velocidade da interface.
     */
    val intervalMs: Long = DEFAULT_INTERVAL_MS,
    val stopOnError: Boolean = true
) {
    companion object {
        /** 700 ms é o suficiente para a maioria dos apps processar o toque anterior. */
        const val DEFAULT_INTERVAL_MS = 700L
        const val MIN_INTERVAL_MS = 100L
        const val MAX_INTERVAL_MS = 60_000L
    }
}

@Serializable
sealed class Trigger {
    @Serializable
    @SerialName("manual")
    data object Manual : Trigger()

    @Serializable
    @SerialName("on_text")
    data class OnTextAppear(val query: TextQuery) : Trigger()
}

@Serializable
data class Step(
    val id: String = UUID.randomUUID().toString(),
    val name: String? = null,
    val enabled: Boolean = true,
    /** Mantido apenas para ler macros antigas (schema 1). Novas macros usam Action.Wait/WaitText. */
    val condition: Condition = Condition.None,
    val action: Action,
    val timeoutMs: Long? = null,
    val onFailure: FailurePolicy = FailurePolicy.Stop,
    val postDelayMs: Long? = null
)

@Serializable
sealed class Condition {
    @Serializable
    @SerialName("none")
    data object None : Condition()

    @Serializable
    @SerialName("delay")
    data class Delay(val ms: Long) : Condition()

    @Serializable
    @SerialName("text_appear")
    data class TextAppear(val query: TextQuery) : Condition()

    @Serializable
    @SerialName("text_disappear")
    data class TextDisappear(val query: TextQuery) : Condition()
}

@Serializable
sealed class Action {
    @Serializable
    @SerialName("tap_point")
    data class TapPoint(
        val xPct: Float,
        val yPct: Float,
        val pressMs: Long = 50,
        val captureW: Int? = null,
        val captureH: Int? = null
    ) : Action()

    @Serializable
    @SerialName("tap_node")
    data class TapNode(
        val query: TextQuery,
        val pressMs: Long = 50
    ) : Action()

    @Serializable
    @SerialName("swipe")
    data class Swipe(
        val x1Pct: Float,
        val y1Pct: Float,
        val x2Pct: Float,
        val y2Pct: Float,
        val durationMs: Long
    ) : Action()

    @Serializable
    @SerialName("global")
    data class Global(val kind: GlobalKind) : Action()

    @Serializable
    @SerialName("if_else")
    data class IfElse(
        val branches: List<Branch> = emptyList(),
        val elseSteps: List<Step> = emptyList(),
        /** Quanto esperar (ms) por alguma condição antes de seguir para o "senão". 0 = checar na hora. */
        val waitMs: Long = 0
    ) : Action()

    /** Encerra a rotina imediatamente (o "end"). */
    @Serializable
    @SerialName("stop")
    data object Stop : Action()

    /** Volta para a primeira ação da rotina. */
    @Serializable
    @SerialName("go_start")
    data object GoToStart : Action()

    /** Espera simples. Substitui a antiga Condition.Delay (que criava um toque fantasma). */
    @Serializable
    @SerialName("wait")
    data class Wait(val ms: Long) : Action()

    /** Espera até um texto aparecer (ou sumir) na tela. */
    @Serializable
    @SerialName("wait_text")
    data class WaitText(
        val query: TextQuery,
        val timeoutMs: Long = 15_000,
        val absent: Boolean = false
    ) : Action()
}

@Serializable
data class Branch(
    val condition: Condition,
    val steps: List<Step> = emptyList()
)

@Serializable
enum class GlobalKind { BACK, HOME, NOTIFICATIONS }

@Serializable
data class TextQuery(
    val value: String,
    val match: MatchMode = MatchMode.Contains,
    val field: Field = Field.Any,
    val packageName: String? = null,
    val ignoreCase: Boolean = true
)

@Serializable
enum class MatchMode { Contains, Exact, Regex }

@Serializable
enum class Field { Text, ContentDesc, ViewId, Any }

@Serializable
sealed class FailurePolicy {
    @Serializable
    @SerialName("stop")
    data object Stop : FailurePolicy()

    @Serializable
    @SerialName("skip")
    data object Skip : FailurePolicy()

    @Serializable
    @SerialName("retry")
    data class Retry(val n: Int, val intervalMs: Long = 500) : FailurePolicy()

    @Serializable
    @SerialName("goto_step")
    data class GotoStep(val stepIndex: Int, val maxJumps: Int = 20) : FailurePolicy()
}

@Serializable
sealed class RepeatPolicy {
    @Serializable
    @SerialName("once")
    data object Once : RepeatPolicy()

    @Serializable
    @SerialName("n")
    data class N(val count: Int) : RepeatPolicy()

    @Serializable
    @SerialName("infinite")
    data object Infinite : RepeatPolicy()

    /** Executa a rotina repetidamente até completar [ms] de tempo total. */
    @Serializable
    @SerialName("for_duration")
    data class ForDuration(val ms: Long) : RepeatPolicy()
}

enum class Plan { FREE, PAID }
