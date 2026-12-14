package com.breasyclick.engine

import com.breasyclick.billing.DailyCounter
import com.breasyclick.data.LogStore
import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.FailurePolicy
import com.breasyclick.model.Macro
import com.breasyclick.model.Plan
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.Trigger
import com.breasyclick.service.AutomationBridge
import com.breasyclick.service.BridgeRegistry
import com.breasyclick.service.GestureResult
import com.breasyclick.util.MacroValidator
import com.breasyclick.util.ScreenMetrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

class AutomationEngine(
    private val counter: DailyCounter,
    private val planProvider: () -> Plan,
    private val validate: (Macro) -> MacroValidator.Result,
    private val screen: ScreenMetrics,
    private val gestures: GestureExecutor,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow<RunState>(RunState.Idle)
    val state: StateFlow<RunState> = _state

    private var job: Job? = null
    private var armedJob: Job? = null
    private var armedLastFireTs: Long = 0L

    fun start(macro: Macro): StartResult {
        when (val check = preflight(macro)) {
            StartResult.Started -> Unit
            else -> return check
        }

        job?.cancel()
        job = scope.launch { runMacro(macro) }
        return StartResult.Started
    }

    /**
     * Ponto único de entrada da interface: executa na hora (gatilho manual) ou
     * fica aguardando o texto aparecer (gatilho por texto).
     */
    fun startOrArm(macro: Macro): StartResult {
        if (macro.startTrigger !is Trigger.OnTextAppear) return start(macro)
        when (val check = preflight(macro, consume = false)) {
            StartResult.Started -> Unit
            else -> return check
        }
        arm(macro)
        return StartResult.Started
    }

    private fun preflight(macro: Macro, consume: Boolean = true): StartResult {
        when (val v = validate(macro)) {
            is MacroValidator.Result.Error -> return StartResult.Invalid(v.reason)
            is MacroValidator.Result.Warn -> Timber.w("Macro warn: %s", v.reason)
            MacroValidator.Result.Ok -> Unit
        }
        if (!screen.isReady()) return StartResult.Invalid("Métricas de tela indisponíveis")
        if (!BridgeRegistry.isConnected.value) return StartResult.ServiceNotReady

        val plan = planProvider()
        if (consume) {
            if (!counter.tryConsume(plan)) {
                return StartResult.LimitReached(
                    remaining = counter.remainingToday(plan),
                    canWatchReward = counter.canWatchReward(plan)
                )
            }
        } else if (!counter.canExecute(plan)) {
            return StartResult.LimitReached(
                remaining = counter.remainingToday(plan),
                canWatchReward = counter.canWatchReward(plan)
            )
        }
        return StartResult.Started
    }

    /** Arma uma macro cujo trigger é OnTextAppear. Poll apenas quando app alvo em foreground. */
    private fun arm(macro: Macro) {
        val trigger = macro.startTrigger as? Trigger.OnTextAppear ?: return
        armedJob?.cancel()
        armedJob = scope.launch {
            _state.value = RunState.Armed(macro.id)
            while (currentCoroutineContext().isActive) {
                val bridge = BridgeRegistry.current
                if (bridge == null || !BridgeRegistry.isConnected.value) {
                    delay(1000)
                    continue
                }

                if (bridge.foregroundPackage() != macro.targetPackage) {
                    withTimeoutOrNull(FOREGROUND_WAKE_TIMEOUT_MS) { bridge.wakeupFlow().first() }
                    continue
                }

                if (bridge.findNodes(trigger.query).isEmpty()) {
                    withTimeoutOrNull(POLL_INTERVAL_MS) { bridge.wakeupFlow().first() }
                    continue
                }

                if (System.currentTimeMillis() - armedLastFireTs < FIRE_COOLDOWN_MS) {
                    delay(POLL_INTERVAL_MS)
                    continue
                }

                armedLastFireTs = System.currentTimeMillis()
                when (val r = start(macro)) {
                    StartResult.Started -> job?.join()
                    else -> Timber.w("arm: start recusou (%s); permanece ARMED", r)
                }
                if (currentCoroutineContext().isActive) _state.value = RunState.Armed(macro.id)
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        armedJob?.cancel()
        job?.cancel()
        when (val s = _state.value) {
            is RunState.Running -> _state.value = RunState.Stopped(s.macroId)
            is RunState.Armed -> _state.value = RunState.Idle
            else -> Unit
        }
    }

    private suspend fun runMacro(macro: Macro) {
        LogStore.i(
            "Engine",
            "Iniciando \"${macro.name}\": ${macro.steps.size} ação(ões), " +
                "intervalo ${macro.intervalMs} ms, repetição ${macro.repeat}"
        )
        val watcher = scope.launch {
            BridgeRegistry.isConnected.collect { connected ->
                if (!connected && _state.value is RunState.Running) {
                    job?.cancel()
                    _state.value = RunState.Error.ServiceLost(macro.id)
                }
            }
        }
        try {
            val bridge = BridgeRegistry.current
            if (bridge == null) {
                _state.value = RunState.Error.ServiceLost(macro.id)
                return
            }
            // Garante que o app alvo está na frente ANTES do primeiro toque e dá
            // um respiro para os marcadores do painel saírem da frente do toque.
            if (!waitForForeground(bridge, macro.targetPackage, START_FOREGROUND_TIMEOUT_MS)) {
                _state.value = RunState.Error.TargetNotForeground(macro.id)
                return
            }
            delay(START_SETTLE_MS)

            val repeat = macro.repeat
            val durationEnd = (repeat as? RepeatPolicy.ForDuration)
                ?.let { System.currentTimeMillis() + it.ms.coerceAtLeast(0L) }
            val iterations = when (repeat) {
                RepeatPolicy.Once -> 1
                is RepeatPolicy.N -> repeat.count.coerceAtLeast(1)
                RepeatPolicy.Infinite -> Int.MAX_VALUE
                is RepeatPolicy.ForDuration -> Int.MAX_VALUE
            }
            var iter = 0
            while (currentCoroutineContext().isActive && iter < iterations) {
                if (durationEnd != null && System.currentTimeMillis() >= durationEnd) break
                iter++
                var idx = 0
                var jumps = 0
                while (idx < macro.steps.size) {
                    val step = macro.steps[idx]
                    if (!step.enabled) {
                        idx++
                        continue
                    }
                    if (!currentCoroutineContext().isActive) return
                    when (val o = runStep(macro, step, idx, iter)) {
                        StepOutcome.Ok, StepOutcome.Skip -> idx++
                        is StepOutcome.JumpTo -> {
                            val maxJumps = (step.onFailure as? FailurePolicy.GotoStep)?.maxJumps ?: 20
                            if (o.targetIndex in macro.steps.indices && jumps < maxJumps) {
                                jumps++
                                idx = o.targetIndex
                            } else {
                                _state.value = RunState.Error.Timeout(macro.id, idx)
                                return
                            }
                        }
                        // "Voltar ao início": encerra esta volta e começa outra.
                        StepOutcome.Restart -> break
                        StepOutcome.StopMacro -> {
                            _state.value = RunState.Completed(macro.id, iter)
                            return
                        }
                        StepOutcome.Cancelled -> {
                            _state.value = RunState.Stopped(macro.id)
                            return
                        }
                        is StepOutcome.StopWithError -> {
                            _state.value = o.error
                            return
                        }
                    }
                }
            }
            if (currentCoroutineContext().isActive) _state.value = RunState.Completed(macro.id, iter)
        } finally {
            watcher.cancel()
        }
    }

    private sealed class StepOutcome {
        data object Ok : StepOutcome()
        data object Skip : StepOutcome()
        data class JumpTo(val targetIndex: Int) : StepOutcome()
        data object Cancelled : StepOutcome()

        /** "Voltar ao início da rotina": começa uma nova volta. */
        data object Restart : StepOutcome()

        /** "Parar rotina": encerra tudo imediatamente. */
        data object StopMacro : StepOutcome()
        data class StopWithError(val error: RunState.Error) : StepOutcome()
    }

    private suspend fun runStep(macro: Macro, step: Step, idx: Int, iter: Int): StepOutcome {
        val bridge = BridgeRegistry.current
            ?: return StepOutcome.StopWithError(RunState.Error.ServiceLost(macro.id))
        val timeout = step.timeoutMs ?: defaultTimeout(step)
        LogStore.d("Engine", "Passo ${idx + 1}/${macro.steps.size}: ${step.action::class.simpleName}")

        if (bridge.foregroundPackage() != macro.targetPackage) {
            _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.WAITING_TARGET_FOREGROUND, iter)
            if (!waitForForeground(bridge, macro.targetPackage, STEP_FOREGROUND_TIMEOUT_MS)) {
                LogStore.w("Engine", "App alvo não está em primeiro plano (passo ${idx + 1})")
                return applyFailure(step, RunState.Error.TargetNotForeground(macro.id))
            }
        }

        _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.WAITING_CONDITION, iter)
        val condOk = when (val c = step.condition) {
            Condition.None -> true
            is Condition.Delay -> {
                delay(c.ms.coerceAtLeast(0))
                true
            }
            is Condition.TextAppear -> waitForText(bridge, c.query, timeout, wantPresent = true)
            is Condition.TextDisappear -> waitForText(bridge, c.query, timeout, wantPresent = false)
        }
        if (!condOk) return applyFailure(step, RunState.Error.Timeout(macro.id, idx))

        var attempt = 0
        var lastError: RunState.Error? = null

        when (val action = step.action) {
            is Action.Wait -> {
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.EXECUTING_ACTION, iter)
                delay(action.ms.coerceAtLeast(0L))
                return StepOutcome.Ok
            }

            is Action.WaitText -> {
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.EXECUTING_ACTION, iter)
                val ok = waitForText(
                    bridge = bridge,
                    query = action.query,
                    ms = action.timeoutMs.coerceAtLeast(1L),
                    wantPresent = !action.absent
                )
                if (!ok) return applyFailure(step, RunState.Error.Timeout(macro.id, idx))
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.POST_DELAY, iter)
                pauseBetweenActions(macro)
                return StepOutcome.Ok
            }

            is Action.IfElse -> {
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.WAITING_CONDITION, iter)
                val branchSteps = selectIfElseBranch(bridge, action)
                for ((bIdx, bStep) in branchSteps.withIndex()) {
                    if (!currentCoroutineContext().isActive) return StepOutcome.Cancelled
                    when (val outcome = runStep(macro, bStep, bIdx, iter)) {
                        StepOutcome.Ok, StepOutcome.Skip -> Unit
                        is StepOutcome.JumpTo -> Unit
                        StepOutcome.Cancelled, StepOutcome.Restart, StepOutcome.StopMacro -> return outcome
                        is StepOutcome.StopWithError -> if (macro.stopOnError) return outcome
                    }
                }
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.POST_DELAY, iter)
                pauseBetweenActions(macro)
                return StepOutcome.Ok
            }

            Action.GoToStart -> {
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.EXECUTING_ACTION, iter)
                return StepOutcome.Restart
            }

            Action.Stop -> {
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.EXECUTING_ACTION, iter)
                return StepOutcome.StopMacro
            }

            else -> Unit
        }

        val maxAttempts = when (val f = step.onFailure) {
            is FailurePolicy.Retry -> (f.n + 1).coerceAtLeast(1)
            else -> 1
        }
        while (attempt < maxAttempts && currentCoroutineContext().isActive) {
            attempt++
            _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.EXECUTING_ACTION, iter)
            when (val r = gestures.execute(bridge, step.action)) {
                is GestureResult.Success -> {
                    _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.POST_DELAY, iter)
                    pauseBetweenActions(macro)
                    return StepOutcome.Ok
                }
                is GestureResult.Cancelled -> return StepOutcome.Cancelled
                is GestureResult.Failed -> {
                    LogStore.w("Engine", "Passo ${idx + 1} falhou: ${r.reason}")
                    lastError = RunState.Error.GestureFailed(macro.id, idx, r.reason)
                    if (attempt < maxAttempts) {
                        val interval = (step.onFailure as? FailurePolicy.Retry)?.intervalMs ?: 500
                        delay(interval)
                    }
                }
            }
        }
        return applyFailure(step, lastError ?: RunState.Error.GestureFailed(macro.id, idx, "falha desconhecida"))
    }

    private suspend fun selectIfElseBranch(
        bridge: AutomationBridge,
        ifElse: Action.IfElse
    ): List<Step> {
        val waitMs = ifElse.waitMs.coerceAtLeast(0L)
        val deadline = System.currentTimeMillis() + waitMs
        while (currentCoroutineContext().isActive) {
            for (branch in ifElse.branches) {
                if (branchMatches(bridge, branch)) return branch.steps
            }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) break
            delay(remaining.coerceAtMost(IFELSE_POLL_MS))
        }
        return ifElse.elseSteps
    }

    private fun branchMatches(bridge: AutomationBridge, branch: Branch): Boolean =
        when (val c = branch.condition) {
            Condition.None -> true
            is Condition.Delay -> true
            is Condition.TextAppear -> bridge.findNodes(c.query).isNotEmpty()
            is Condition.TextDisappear -> bridge.findNodes(c.query).isEmpty()
        }

    /**
     * Respiro entre um toque e o próximo. Usa sempre o intervalo da rotina:
     * é o único controle de tempo que o usuário vê. Sem ele, apps ignoram cliques.
     */
    private suspend fun pauseBetweenActions(macro: Macro) {
        if (macro.intervalMs > 0) delay(macro.intervalMs)
    }

    private fun applyFailure(step: Step, error: RunState.Error): StepOutcome = when (val f = step.onFailure) {
        FailurePolicy.Stop -> StepOutcome.StopWithError(error)
        FailurePolicy.Skip -> StepOutcome.Skip
        is FailurePolicy.Retry -> StepOutcome.StopWithError(error) // retries esgotados
        is FailurePolicy.GotoStep -> StepOutcome.JumpTo(f.stepIndex)
    }

    private fun defaultTimeout(step: Step): Long = when (val action = step.action) {
        is Action.WaitText -> action.timeoutMs
        else -> when (step.condition) {
            is Condition.TextAppear, is Condition.TextDisappear -> 15_000
            else -> 5_000
        }
    }

    private suspend fun waitForForeground(
        bridge: AutomationBridge,
        pkg: String,
        ms: Long
    ): Boolean = withTimeoutOrNull(ms) {
        while (currentCoroutineContext().isActive) {
            if (bridge.foregroundPackage() == pkg) return@withTimeoutOrNull true
            withTimeoutOrNull(POLL_INTERVAL_MS) { bridge.wakeupFlow().first() }
        }
        false
    } ?: false

    private suspend fun waitForText(
        bridge: AutomationBridge,
        query: com.breasyclick.model.TextQuery,
        ms: Long,
        wantPresent: Boolean
    ): Boolean = withTimeoutOrNull(ms) {
        while (currentCoroutineContext().isActive) {
            val present = bridge.findNodes(query).isNotEmpty()
            if (present == wantPresent) return@withTimeoutOrNull true
            withTimeoutOrNull(POLL_INTERVAL_MS) { bridge.wakeupFlow().first() }
        }
        false
    } ?: false

    companion object {
        const val POLL_INTERVAL_MS = 400L
        const val FIRE_COOLDOWN_MS = 1500L
        const val FOREGROUND_WAKE_TIMEOUT_MS = 2000L

        /** Intervalo de checagem da condição da regra "Se...". */
        const val IFELSE_POLL_MS = 250L

        /** Tempo para o usuário abrir o app alvo antes de começar a rotina. */
        const val START_FOREGROUND_TIMEOUT_MS = 15_000L

        /** Respiro após iniciar, para os marcadores saírem da frente dos toques. */
        const val START_SETTLE_MS = 350L

        /** Checagem curta por passo; se o app alvo já está na frente, não espera. */
        const val STEP_FOREGROUND_TIMEOUT_MS = 3_000L
    }
}

