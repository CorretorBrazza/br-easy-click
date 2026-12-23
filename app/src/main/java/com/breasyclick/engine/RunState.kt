package com.breasyclick.engine

sealed class StartResult {
    data object Started : StartResult()
    data class LimitReached(val remaining: Int, val canWatchReward: Boolean) : StartResult()
    data object ServiceNotReady : StartResult()
    data class Invalid(val reason: String) : StartResult()
}

sealed class RunState {
    data object Idle : RunState()

    /** Macro habilitada com trigger OnTextAppear, aguardando o gatilho. */
    data class Armed(val macroId: String) : RunState()

    data class Running(
        val macroId: String,
        val stepIndex: Int,
        val phase: Phase,
        val iteration: Int,
        val stepLabel: String = ""
    ) : RunState() {
        enum class Phase { WAITING_TARGET_FOREGROUND, WAITING_CONDITION, EXECUTING_ACTION, POST_DELAY }
    }

    data class Paused(val macroId: String) : RunState()
    data class Completed(val macroId: String, val iterations: Int) : RunState()
    data class Stopped(val macroId: String) : RunState()

    sealed class Error : RunState() {
        data class Timeout(val macroId: String, val stepIndex: Int, val stepLabel: String = "") : Error()
        data class ServiceLost(val macroId: String) : Error()
        data class GestureFailed(val macroId: String, val stepIndex: Int, val reason: String, val stepLabel: String = "") : Error()
        data class TargetNotForeground(val macroId: String) : Error()
        data class AccessibilityLost(val macroId: String) : Error()
    }
}
