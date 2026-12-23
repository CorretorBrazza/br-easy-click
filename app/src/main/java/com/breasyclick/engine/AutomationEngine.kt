package com.breasyclick.engine

import com.breasyclick.billing.ExecutionCounter
import com.breasyclick.data.LogStore
import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.FailurePolicy
import com.breasyclick.model.LoopMode
import com.breasyclick.model.Macro
import com.breasyclick.model.Plan
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.Trigger
import com.breasyclick.service.AutomationBridge
import com.breasyclick.service.BridgeRegistry
import com.breasyclick.service.GestureResult
import com.breasyclick.util.MacroFeatures
import com.breasyclick.util.MacroValidator
import com.breasyclick.util.ScreenProvider
import com.breasyclick.util.StepDescriber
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
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

class AutomationEngine(
    private val counter: ExecutionCounter,
    private val planProvider: () -> Plan,
    private val validate: (Macro) -> MacroValidator.Result,
    private val screen: ScreenProvider,
    private val gestures: GestureExecutor,
    private val scope: CoroutineScope,
    private val readVar: (String) -> String? = { null },
    private val writeVar: (String, String?) -> Unit = { _, _ -> },
    private val routineLookup: (String) -> Macro? = { null },
    private val notifier: (title: String, message: String, importance: String) -> Unit = { _, _, _ -> },
    private val appLauncher: (String) -> Boolean = { false },
    private val busyVarName: String = "ocupado",
    private val settleMs: Long = START_SETTLE_MS
) {
    private val _state = MutableStateFlow<RunState>(RunState.Idle)
    val state: StateFlow<RunState> = _state

    /** Trava global "ocupado": impede sobreposição entre monitor e execuções manuais. */
    private val runLock = AtomicBoolean(false)
    val isBusy: Boolean get() = runLock.get()

    private var job: Job? = null
    private var armedJob: Job? = null
    private var armedLastFireTs: Long = 0L
    private var runGeneration = 0L

    fun start(macro: Macro): StartResult {
        if (!runLock.compareAndSet(false, true)) {
            return StartResult.Invalid("Ocupado: outra rotina está em execução")
        }
        val generation = ++runGeneration
        writeVar(busyVarName, "1")
        when (val check = preflight(macro, consume = false)) {
            StartResult.Started -> Unit
            else -> {
                releaseBusy(generation)
                return check
            }
        }

        job?.cancel()
        job = scope.launch {
            try {
                runMacro(macro)
            } finally {
                releaseBusy(generation)
            }
        }
        return StartResult.Started
    }

    /** Inicia e aguarda o término; usado pelo modo monitor para respeitar a trava. */
    suspend fun startAndWait(macro: Macro): StartResult {
        val started = start(macro)
        if (started == StartResult.Started) job?.join()
        return started
    }

    private fun releaseBusy(generation: Long) {
        if (generation != runGeneration) return
        runLock.set(false)
        writeVar(busyVarName, "0")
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
        if (plan != Plan.PLUS && MacroFeatures.usesPlus(macro)) {
            return StartResult.Invalid("Esta rotina usa recursos Plus. Ative o plano Plus para executá-la.")
        }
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
                    is StartResult.LimitReached -> {
                        Timber.w("arm: limite diário atingido; desarmando")
                        _state.value = RunState.Stopped(macro.id)
                        return@launch
                    }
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
            // Garante que o app alvo está na frente ANTES de debitar cota e do primeiro toque.
            if (!waitForForeground(bridge, macro.targetPackage, START_FOREGROUND_TIMEOUT_MS)) {
                _state.value = RunState.Error.TargetNotForeground(macro.id)
                return
            }
            if (!counter.tryConsume(planProvider())) {
                _state.value = RunState.Stopped(macro.id)
                return
            }
            delay(settleMs)

            val ctx = RunContext(readPersistent = readVar, writePersistent = writeVar)
            val callStack = linkedSetOf(macro.id)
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
                if (isDeadlineReached(durationEnd)) break
                iter++
                when (val outcome = execSteps(macro, macro.steps, bridge, ctx, callStack, iter, durationEnd, emptyList())) {
                    is StepOutcome.Continue -> Unit
                    is StepOutcome.RestartMacro -> {
                        LogStore.i("Decisão", "Voltando ao início da rotina (legado)")
                        continue
                    }
                    is StepOutcome.StopRoutine -> {
                        _state.value = RunState.Completed(macro.id, iter)
                        return
                    }
                    is StepOutcome.Cancelled -> {
                        _state.value = RunState.Stopped(macro.id)
                        return
                    }
                    is StepOutcome.Error -> {
                        _state.value = outcome.error
                        return
                    }
                    is StepOutcome.JumpTo -> {
                        val target = outcome.targetIndex
                        if (target !in macro.steps.indices) {
                            _state.value = RunState.Error.Timeout(macro.id, target.coerceAtLeast(0), "Passo ${target + 1}")
                            return
                        }
                        LogStore.i("Decisão", "Indo para passo ${target + 1} (legado)")
                        when (val tail = execSteps(macro, macro.steps.drop(target), bridge, ctx, callStack, iter, durationEnd, emptyList(), baseIndex = target)) {
                            is StepOutcome.Continue -> Unit
                            is StepOutcome.RestartMacro -> continue
                            is StepOutcome.StopRoutine -> { _state.value = RunState.Completed(macro.id, iter); return }
                            is StepOutcome.Cancelled -> { _state.value = RunState.Stopped(macro.id); return }
                            is StepOutcome.Error -> { _state.value = tail.error; return }
                            is StepOutcome.JumpTo -> {
                                // legacy chained jump: treat as stop with clear error to avoid infinite hidden jumps
                                _state.value = RunState.Error.Timeout(macro.id, tail.targetIndex, "Passo ${tail.targetIndex + 1} (salto encadeado não suportado)")
                                return
                            }
                            StepOutcome.BreakLoop, StepOutcome.ContinueLoop -> Unit
                        }
                    }
                    StepOutcome.BreakLoop, StepOutcome.ContinueLoop -> Unit
                }
            }
            if (currentCoroutineContext().isActive) _state.value = RunState.Completed(macro.id, iter)
        } finally {
            watcher.cancel()
        }
    }

    private sealed class StepOutcome {
        data object Continue : StepOutcome()
        data object BreakLoop : StepOutcome()
        data object ContinueLoop : StepOutcome()
        data object RestartMacro : StepOutcome()
        data object StopRoutine : StepOutcome()
        data object Cancelled : StepOutcome()
        data class JumpTo(val targetIndex: Int) : StepOutcome()
        data class Error(val error: RunState.Error) : StepOutcome()
    }

    private data class ExecContext(
        val macro: Macro,
        val bridge: AutomationBridge,
        val vars: RunContext,
        val callStack: MutableSet<String>,
        val iteration: Int,
        val durationEnd: Long?,
        val path: List<String> = emptyList(),
        val baseIndex: Int = 0
    )

    private fun isDeadlineReached(durationEnd: Long?): Boolean =
        durationEnd != null && System.currentTimeMillis() >= durationEnd

    private fun currentStepLabel(step: Step, fallbackIndex: Int): String =
        step.name?.takeIf { it.isNotBlank() } ?: StepDescriber.defaultName(step.action).let { "Passo ${fallbackIndex + 1}: $it" }

    private fun publish(phase: RunState.Running.Phase, ec: ExecContext, step: Step, idx: Int) {
        _state.value = RunState.Running(
            macroId = ec.macro.id,
            stepIndex = idx,
            phase = phase,
            iteration = ec.iteration,
            stepLabel = ec.path.joinToString(" > ").ifBlank { currentStepLabel(step, idx) }
        )
    }

    private suspend fun execSteps(
        macro: Macro,
        steps: List<Step>,
        bridge: AutomationBridge,
        vars: RunContext,
        callStack: MutableSet<String>,
        iteration: Int,
        durationEnd: Long?,
        path: List<String>,
        baseIndex: Int = 0
    ): StepOutcome {
        for ((localIdx, step) in steps.withIndex()) {
            if (!currentCoroutineContext().isActive) return StepOutcome.Cancelled
            if (isDeadlineReached(durationEnd)) return StepOutcome.StopRoutine
            if (!step.enabled) continue
            val globalIdx = baseIndex + localIdx
            val label = currentStepLabel(step, globalIdx)
            val ec = ExecContext(macro, bridge, vars, callStack, iteration, durationEnd, path + label, globalIdx)
            when (val out = execStep(ec, step, globalIdx)) {
                StepOutcome.Continue -> Unit
                else -> return out
            }
        }
        return StepOutcome.Continue
    }

    private suspend fun execStep(ec: ExecContext, step: Step, idx: Int): StepOutcome {
        val macro = ec.macro
        val bridge = ec.bridge
        val ctx = ec.vars
        val timeout = step.timeoutMs ?: defaultTimeout(step)
        LogStore.d("Engine", "${ec.path.joinToString(" > ")}: ${step.action::class.simpleName}")

        if (bridge.foregroundPackage() != macro.targetPackage) {
            publish(RunState.Running.Phase.WAITING_TARGET_FOREGROUND, ec, step, idx)
            if (!waitForForeground(bridge, macro.targetPackage, STEP_FOREGROUND_TIMEOUT_MS)) {
                return fail(ec, step, idx, RunState.Error.TargetNotForeground(macro.id))
            }
        }

        publish(RunState.Running.Phase.WAITING_CONDITION, ec, step, idx)
        val condOk = when (val c = step.condition) {
            Condition.None -> true
            is Condition.Delay -> { delay(c.ms.coerceAtLeast(0)); true }
            is Condition.TextAppear -> waitForText(bridge, c.query, timeout, wantPresent = true)
            is Condition.TextDisappear -> waitForText(bridge, c.query, timeout, wantPresent = false)
            is Condition.Compare -> ctx.compare(c)
        }
        if (!condOk) return fail(ec, step, idx, RunState.Error.Timeout(macro.id, idx, ec.path.joinToString(" > ")))

        return when (val action = step.action) {
            is Action.Wait -> {
                publish(RunState.Running.Phase.EXECUTING_ACTION, ec, step, idx)
                delay(action.ms.coerceAtLeast(0L)); StepOutcome.Continue
            }
            is Action.WaitText -> {
                publish(RunState.Running.Phase.EXECUTING_ACTION, ec, step, idx)
                val ok = waitForText(bridge, action.query, action.timeoutMs.coerceAtLeast(1L), wantPresent = !action.absent)
                if (!ok) return fail(ec, step, idx, RunState.Error.Timeout(macro.id, idx, ec.path.joinToString(" > ")))
                publish(RunState.Running.Phase.POST_DELAY, ec, step, idx)
                pauseBetweenActions(macro)
                StepOutcome.Continue
            }
            is Action.GetText -> {
                publish(RunState.Running.Phase.EXECUTING_ACTION, ec, step, idx)
                val found = extractText(bridge, action, ctx)
                LogStore.i("Decisão", if (found) "Leu tela: ${action.saveTo.joinToString { "$it=${ctx.get(it)}" }}" else "Não encontrou texto/regex (${action.regex ?: action.query.value})")
                if (!found) return fail(ec, step, idx, RunState.Error.Timeout(macro.id, idx, ec.path.joinToString(" > ")))
                publish(RunState.Running.Phase.POST_DELAY, ec, step, idx); pauseBetweenActions(macro); StepOutcome.Continue
            }
            is Action.SetVariable -> {
                val value = if (action.valueFromVar) (ctx.get(action.value) ?: "") else ctx.interpolate(action.value)
                ctx.set(action.name, value, persist = action.persist)
                LogStore.i("Decisão", "Variável {${action.name}} = \"$value\"${if (action.persist) " (salva)" else ""}")
                StepOutcome.Continue
            }
            is Action.LaunchApp -> {
                val pkg = ctx.interpolate(action.packageName)
                val ok = appLauncher(pkg)
                LogStore.i("Decisão", if (ok) "Abriu app $pkg" else "Falha ao abrir app $pkg")
                if (!ok) fail(ec, step, idx, RunState.Error.GestureFailed(macro.id, idx, "não foi possível abrir $pkg", ec.path.joinToString(" > "))) else StepOutcome.Continue
            }
            is Action.HttpRequest -> {
                val ok = performHttp(action, ctx)
                LogStore.i("Decisão", "Webhook ${action.method} => ${if (ok) "OK" else "falhou"}")
                if (!ok) fail(ec, step, idx, RunState.Error.GestureFailed(macro.id, idx, "falha HTTP", ec.path.joinToString(" > "))) else StepOutcome.Continue
            }
            is Action.Notify -> {
                val title = ctx.interpolate(action.title); val msg = ctx.interpolate(action.message)
                notifier(title, msg, action.importance)
                LogStore.i("Decisão", "Notificação: \"$title\" - $msg")
                StepOutcome.Continue
            }
            is Action.StartRoutine -> execStartRoutine(ec, step, idx, action)
            is Action.IfElse -> execIfElse(ec, step, idx, action)
            is Action.Loop -> execLoop(ec, step, idx, action)
            Action.BreakLoop -> StepOutcome.BreakLoop
            Action.ContinueLoop -> StepOutcome.ContinueLoop
            Action.GoToStart -> { LogStore.w("Engine", "Ação legada GoToStart usada"); StepOutcome.RestartMacro }
            is Action.GoToStep -> { LogStore.w("Engine", "Ação legada GoToStep usada: ${action.stepIndex}"); StepOutcome.JumpTo(action.stepIndex) }
            Action.Stop -> StepOutcome.StopRoutine
            else -> execGestureAction(ec, step, idx, action)
        }
    }

    private suspend fun execGestureAction(ec: ExecContext, step: Step, idx: Int, action: Action): StepOutcome {
        val macro = ec.macro
        val maxAttempts = when (val f = step.onFailure) {
            is FailurePolicy.Retry -> (f.n + 1).coerceAtLeast(1)
            else -> 1
        }
        var attempt = 0
        var lastError: RunState.Error? = null
        while (attempt < maxAttempts && currentCoroutineContext().isActive) {
            attempt++
            publish(RunState.Running.Phase.EXECUTING_ACTION, ec, step, idx)
            when (val r = gestures.execute(ec.bridge, action)) {
                is GestureResult.Success -> {
                    publish(RunState.Running.Phase.POST_DELAY, ec, step, idx)
                    pauseBetweenActions(macro)
                    return StepOutcome.Continue
                }
                is GestureResult.Cancelled -> return StepOutcome.Cancelled
                is GestureResult.Failed -> {
                    LogStore.w("Engine", "Passo ${idx + 1} falhou: ${r.reason}")
                    lastError = RunState.Error.GestureFailed(macro.id, idx, r.reason, ec.path.joinToString(" > "))
                    if (attempt < maxAttempts) {
                        val interval = (step.onFailure as? FailurePolicy.Retry)?.intervalMs ?: 500
                        delay(interval)
                    }
                }
            }
        }
        return fail(ec, step, idx, lastError ?: RunState.Error.GestureFailed(macro.id, idx, "falha desconhecida", ec.path.joinToString(" > ")))
    }

    private suspend fun execIfElse(ec: ExecContext, step: Step, idx: Int, action: Action.IfElse): StepOutcome {
        publish(RunState.Running.Phase.WAITING_CONDITION, ec, step, idx)
        val (branchIndex, branch) = selectIfElseBranch(ec.bridge, ec.vars, action)
        val matched = branch != null
        val branchSteps = branch?.steps ?: action.elseSteps
        val label = branch?.let { StepDescriber.describeCondition(it.condition) ?: "Condição ${branchIndex + 1}" } ?: "condição"
        LogStore.i("Decisão", "Se/Senão \"$label\" => ${if (matched) "ENTÃO" else "SENÃO"} (${branchSteps.size} ação(ões))")
        when (val out = execSteps(ec.macro, branchSteps, ec.bridge, ec.vars, ec.callStack, ec.iteration, ec.durationEnd, ec.path + if (matched) "Então" else "Senão", baseIndex = 0)) {
            StepOutcome.Continue -> Unit
            else -> return out
        }
        publish(RunState.Running.Phase.POST_DELAY, ec, step, idx)
        pauseBetweenActions(ec.macro)
        return StepOutcome.Continue
    }

    /** Avalia todas as condições em ordem durante waitMs; primeira verdadeira vence, senão cai no Senão. */
    private suspend fun selectIfElseBranch(
        bridge: AutomationBridge,
        ctx: RunContext,
        action: Action.IfElse
    ): Pair<Int, Branch?> {
        val deadline = System.currentTimeMillis() + action.waitMs.coerceAtLeast(0L)
        while (currentCoroutineContext().isActive) {
            for ((index, branch) in action.branches.withIndex()) {
                if (evalCondition(bridge, ctx, branch.condition)) return index to branch
            }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) break
            delay(remaining.coerceAtMost(IFELSE_POLL_MS))
        }
        return -1 to null
    }

    private fun evalCondition(bridge: AutomationBridge, ctx: RunContext, condition: Condition): Boolean = when (condition) {
        Condition.None -> true
        is Condition.Delay -> true
        is Condition.TextAppear -> bridge.findNodes(condition.query).isNotEmpty()
        is Condition.TextDisappear -> bridge.findNodes(condition.query).isEmpty()
        is Condition.Compare -> ctx.compare(condition)
    }

    private suspend fun execLoop(ec: ExecContext, step: Step, idx: Int, action: Action.Loop): StepOutcome {
        val maxIterations = when {
            action.maxIterations > 0 -> action.maxIterations
            action.mode == LoopMode.FOREVER -> MAX_LOOP_ITERATIONS_FOREVER
            action.mode == LoopMode.TIMES -> maxOf(MAX_LOOP_ITERATIONS_DEFAULT, action.times)
            else -> MAX_LOOP_ITERATIONS_DEFAULT
        }
        val timeoutMs = when {
            action.timeoutMs > 0 -> action.timeoutMs
            action.mode == LoopMode.UNTIL || action.mode == LoopMode.WHILE -> DEFAULT_LOOP_TIMEOUT_MS
            action.mode == LoopMode.DURATION -> 0L
            else -> 0L
        }
        val deadline = when {
            action.mode == LoopMode.DURATION && action.timeoutMs > 0 -> System.currentTimeMillis() + action.timeoutMs
            timeoutMs > 0 -> System.currentTimeMillis() + timeoutMs
            else -> null
        }
        var iter = 0
        while (currentCoroutineContext().isActive) {
            if (isDeadlineReached(ec.durationEnd)) return StepOutcome.StopRoutine
            if (deadline != null && System.currentTimeMillis() >= deadline) {
                LogStore.w("Engine", "Loop encerrou por tempo limite")
                return StepOutcome.Continue
            }
            if (iter >= maxIterations) {
                LogStore.w("Engine", "Loop encerrou por limite de tentativas ($maxIterations)")
                return StepOutcome.Continue
            }

            val condNow = when (action.mode) {
                LoopMode.UNTIL, LoopMode.WHILE -> evalCondition(ec.bridge, ec.vars, action.condition)
                else -> true
            }
            when (action.mode) {
                LoopMode.UNTIL -> if (condNow) { LogStore.i("Decisão", "Loop UNTIL: condição atendida, saindo"); return StepOutcome.Continue }
                LoopMode.WHILE -> if (!condNow) { LogStore.i("Decisão", "Loop WHILE: condição deixou de ser verdadeira, saindo"); return StepOutcome.Continue }
                LoopMode.TIMES -> if (iter >= action.times.coerceAtLeast(0)) return StepOutcome.Continue
                LoopMode.DURATION, LoopMode.FOREVER -> Unit
            }

            iter++
            LogStore.i("Decisão", "Loop ${action.mode} tentativa $iter")
            when (val out = execSteps(ec.macro, action.body, ec.bridge, ec.vars, ec.callStack, ec.iteration, ec.durationEnd, ec.path + "Tentativa $iter", baseIndex = 0)) {
                StepOutcome.Continue -> Unit
                StepOutcome.ContinueLoop -> Unit
                StepOutcome.BreakLoop -> return StepOutcome.Continue
                StepOutcome.RestartMacro, StepOutcome.StopRoutine, StepOutcome.Cancelled, is StepOutcome.Error, is StepOutcome.JumpTo -> return out
            }

            if (isDeadlineReached(ec.durationEnd)) return StepOutcome.StopRoutine
            if (deadline != null && System.currentTimeMillis() >= deadline) return StepOutcome.Continue
            val pauseMs = if (action.intervalMs > 0) action.intervalMs else ec.macro.intervalMs
            if (pauseMs > 0) {
                publish(RunState.Running.Phase.POST_DELAY, ec, step, idx)
                delay(pauseMs)
            }
        }
        return StepOutcome.Cancelled
    }

    private suspend fun execStartRoutine(ec: ExecContext, step: Step, idx: Int, action: Action.StartRoutine): StepOutcome {
        val targetId = action.macroId
        if (targetId in ec.callStack) {
            return fail(ec, step, idx, RunState.Error.GestureFailed(ec.macro.id, idx, "ciclo detectado na chamada de rotina: $targetId", ec.path.joinToString(" > ")))
        }
        val target = routineLookup(targetId)
            ?: return fail(ec, step, idx, RunState.Error.GestureFailed(ec.macro.id, idx, "rotina não encontrada: $targetId", ec.path.joinToString(" > ")))
        LogStore.i("Decisão", "Chamando rotina: \"${target.name}\"")
        ec.callStack.add(target.id)
        try {
            val bridge = ec.bridge
            // garante app alvo da rotina chamada
            if (target.targetPackage.isNotBlank() && bridge.foregroundPackage() != target.targetPackage) {
                publish(RunState.Running.Phase.WAITING_TARGET_FOREGROUND, ec, step, idx)
                if (!waitForForeground(bridge, target.targetPackage, STEP_FOREGROUND_TIMEOUT_MS)) {
                    return fail(ec, step, idx, RunState.Error.TargetNotForeground(target.id))
                }
            }
            val targetEc = ec.copy(macro = target, path = ec.path + "Rotina ${target.name}")
            when (val out = execSteps(target, target.steps, ec.bridge, ec.vars, ec.callStack, ec.iteration, ec.durationEnd, targetEc.path, baseIndex = 0)) {
                StepOutcome.Continue -> return StepOutcome.Continue
                StepOutcome.BreakLoop, StepOutcome.ContinueLoop -> return out
                StepOutcome.RestartMacro -> return out // bubbles up (legacy)
                StepOutcome.StopRoutine -> return StepOutcome.StopRoutine
                StepOutcome.Cancelled -> return StepOutcome.Cancelled
                is StepOutcome.Error -> return out
                is StepOutcome.JumpTo -> {
                    LogStore.w("Engine", "GoToStep legado dentro de rotina chamada não é suportado; ignorado")
                    return StepOutcome.Continue
                }
            }
        } finally {
            ec.callStack.remove(target.id)
        }
    }

    private fun extractText(bridge: AutomationBridge, action: Action.GetText, ctx: RunContext): Boolean {
        val pattern = action.regex?.takeIf { it.isNotBlank() }
        // Sem query específica (ou com regex), varre os textos visíveis da tela:
        // permite templates white-label que não dependem de um rótulo fixo.
        val candidates = if (action.query.value.isBlank()) {
            bridge.captureScreenTexts().mapNotNull { it.takeIf(String::isNotBlank) }
        } else {
            bridge.findNodes(action.query).mapNotNull { it.text ?: it.contentDesc }
        }
        if (candidates.isEmpty()) return false

        if (pattern == null) {
            val raw = candidates.first()
            action.saveRawTo?.takeIf { it.isNotBlank() }?.let { ctx.set(it, raw, persist = true) }
            val target = action.saveTo.firstOrNull() ?: return action.saveRawTo?.isNotBlank() == true
            ctx.set(target, raw, persist = true)
            return true
        }

        val re = runCatching { Regex(pattern) }.getOrNull() ?: return false
        for (text in candidates) {
            val m = re.find(text) ?: continue
            action.saveRawTo?.takeIf { it.isNotBlank() }?.let { ctx.set(it, text, persist = true) }
            if (action.saveTo.isEmpty()) return true
            val groups = m.groupValues.drop(1) // capture groups
            for ((i, name) in action.saveTo.withIndex()) {
                val value = groups.getOrNull(i) ?: if (i == 0) m.value else ""
                ctx.set(name, value, persist = true)
            }
            return true
        }
        return false
    }

    private fun performHttp(action: Action.HttpRequest, ctx: RunContext): Boolean {
        return runCatching {
            val url = URL(ctx.interpolate(action.url))
            require(url.protocol == "https" || url.protocol == "http") {
                "Esquema de URL não permitido: ${url.protocol}"
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = action.method.uppercase()
                connectTimeout = action.timeoutMs.toInt().coerceAtLeast(1000)
                readTimeout = action.timeoutMs.toInt().coerceAtLeast(1000)
                doInput = true
                action.headers.forEach { (k, v) -> setRequestProperty(k, ctx.interpolate(v)) }
                val body = action.body?.let { ctx.interpolate(it) }
                if (body != null && requestMethod != "GET") {
                    doOutput = true
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }
            try {
                val code = conn.responseCode
                val body = runCatching {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    stream?.use { s ->
                        val buf = ByteArray(256 * 1024)
                        val read = s.read(buf)
                        if (read > 0) String(buf, 0, read, Charsets.UTF_8) else ""
                    }.orEmpty()
                }.getOrDefault("")
                action.saveStatusTo?.takeIf { it.isNotBlank() }?.let { ctx.set(it, code.toString(), persist = false) }
                action.saveBodyTo?.takeIf { it.isNotBlank() }?.let { ctx.set(it, body, persist = false) }
                code in 200..299
            } finally {
                conn.disconnect()
            }
        }.onFailure { Timber.w(it, "HTTP falhou") }.getOrDefault(false)
    }

    /**
     * Respiro entre um toque e o próximo. Usa o intervalo da rotina.
     */
    private suspend fun pauseBetweenActions(macro: Macro) {
        if (macro.intervalMs > 0) delay(macro.intervalMs)
    }

    private fun fail(ec: ExecContext, step: Step, idx: Int, error: RunState.Error): StepOutcome = when (val f = step.onFailure) {
        FailurePolicy.Stop -> StepOutcome.Error(error)
        FailurePolicy.Skip -> {
            LogStore.w("Engine", "Falha ignorada (Skip): ${ec.path.joinToString(" > ")}")
            StepOutcome.Continue
        }
        is FailurePolicy.Retry -> StepOutcome.Error(error) // retries esgotados
        is FailurePolicy.GotoStep -> StepOutcome.JumpTo(f.stepIndex) // legado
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

        /** Limites de segurança para loops estruturados. */
        const val MAX_LOOP_ITERATIONS_DEFAULT = 500
        const val MAX_LOOP_ITERATIONS_FOREVER = 10_000
        const val DEFAULT_LOOP_TIMEOUT_MS = 5 * 60 * 1000L

        /** Tempo para o usuário abrir o app alvo antes de começar a rotina. */
        const val START_FOREGROUND_TIMEOUT_MS = 15_000L

        /** Respiro após iniciar, para os marcadores saírem da frente dos toques. */
        const val START_SETTLE_MS = 350L

        /** Checagem curta por passo; se o app alvo já está na frente, não espera. */
        const val STEP_FOREGROUND_TIMEOUT_MS = 3_000L
    }
}
