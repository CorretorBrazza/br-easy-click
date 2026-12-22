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
import com.breasyclick.util.MacroFeatures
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
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

class AutomationEngine(
    private val counter: DailyCounter,
    private val planProvider: () -> Plan,
    private val validate: (Macro) -> MacroValidator.Result,
    private val screen: ScreenMetrics,
    private val gestures: GestureExecutor,
    private val scope: CoroutineScope,
    private val readVar: (String) -> String? = { null },
    private val writeVar: (String, String?) -> Unit = { _, _ -> },
    private val routineLookup: (String) -> Macro? = { null },
    private val notifier: (title: String, message: String, importance: String) -> Unit = { _, _, _ -> },
    private val appLauncher: (String) -> Boolean = { false },
    private val busyVarName: String = "ocupado"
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
            delay(START_SETTLE_MS)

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
                    when (val o = runStep(macro, step, idx, iter, ctx, callStack)) {
                        StepOutcome.Ok, StepOutcome.Skip -> idx++
                        is StepOutcome.JumpTo -> {
                            val maxJumps = (step.onFailure as? FailurePolicy.GotoStep)?.maxJumps ?: MAX_FLOW_JUMPS
                            if (o.targetIndex in macro.steps.indices && jumps < maxJumps) {
                                jumps++
                                LogStore.i("Decisão", "Pulando para o passo ${o.targetIndex + 1} (salto $jumps)")
                                idx = o.targetIndex
                            } else {
                                LogStore.w("Engine", "Salto inválido ou limite atingido (${o.targetIndex + 1}, saltos=$jumps)")
                                _state.value = RunState.Error.Timeout(macro.id, idx)
                                return
                            }
                        }
                        // "Voltar ao início": volta para o passo 1 mesmo quando repetição = Uma vez.
                        StepOutcome.Restart -> {
                            if (jumps < MAX_FLOW_JUMPS) {
                                jumps++
                                LogStore.i("Decisão", "Voltando ao início da rotina (salto $jumps)")
                                idx = 0
                            } else {
                                LogStore.w("Engine", "Limite de voltas ao início atingido ($MAX_FLOW_JUMPS)")
                                _state.value = RunState.Completed(macro.id, iter)
                                return
                            }
                        }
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

    private suspend fun runStep(
        macro: Macro,
        step: Step,
        idx: Int,
        iter: Int,
        ctx: RunContext,
        callStack: MutableSet<String> = linkedSetOf(macro.id)
    ): StepOutcome {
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
            is Condition.Compare -> ctx.compare(c)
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

            is Action.GetText -> {
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.EXECUTING_ACTION, iter)
                val found = extractText(bridge, action, ctx)
                LogStore.i(
                    "Decisão",
                    if (found) {
                        val saved = action.saveTo.map { "$it=${ctx.get(it)}" }.joinToString(", ")
                        "Leu tela → ${saved.ifBlank { action.saveRawTo?.let { "$it=${ctx.get(it)}" }.orEmpty() }}"
                    } else {
                        "Não encontrou texto/regex (${action.regex ?: action.query.value})"
                    }
                )
                if (!found) return applyFailure(step, RunState.Error.Timeout(macro.id, idx))
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.POST_DELAY, iter)
                pauseBetweenActions(macro)
                return StepOutcome.Ok
            }

            is Action.SetVariable -> {
                val value = if (action.valueFromVar) (ctx.get(action.value) ?: "") else ctx.interpolate(action.value)
                ctx.set(action.name, value, persist = action.persist)
                LogStore.i("Decisão", "Variável {${action.name}} = \"$value\"${if (action.persist) " (salva)" else ""}")
                return StepOutcome.Ok
            }

            is Action.LaunchApp -> {
                val pkg = ctx.interpolate(action.packageName)
                val ok = appLauncher(pkg)
                LogStore.i("Decisão", if (ok) "Abriu app $pkg" else "Falha ao abrir app $pkg")
                if (!ok) return applyFailure(step, RunState.Error.GestureFailed(macro.id, idx, "não foi possível abrir $pkg"))
                return StepOutcome.Ok
            }

            is Action.HttpRequest -> {
                val ok = performHttp(action, ctx)
                val st = action.saveStatusTo?.let { ctx.get(it) } ?: "?"
                LogStore.i("Decisão", "Webhook ${action.method} → HTTP $st (${if (ok) "OK" else "falhou"})")
                if (!ok) return applyFailure(step, RunState.Error.GestureFailed(macro.id, idx, "falha HTTP"))
                return StepOutcome.Ok
            }

            is Action.Notify -> {
                val title = ctx.interpolate(action.title)
                val msg = ctx.interpolate(action.message)
                notifier(title, msg, action.importance)
                LogStore.i("Decisão", "Notificação enviada: \"$title\" — $msg")
                return StepOutcome.Ok
            }

            is Action.StartRoutine -> {
                if (action.macroId in callStack) {
                    return applyFailure(
                        step,
                        RunState.Error.GestureFailed(macro.id, idx, "ciclo detectado na chamada de rotina: ${action.macroId}")
                    )
                }
                val target = routineLookup(action.macroId)
                    ?: return applyFailure(step, RunState.Error.GestureFailed(macro.id, idx, "rotina não encontrada: ${action.macroId}"))
                LogStore.i("Decisão", "Chamando rotina: \"${target.name}\"")
                // Executa a rotina alvo inline (mesmo contexto de execução).
                val result = runRoutineInline(macro, target, idx, iter, ctx, callStack)
                if (result != StepOutcome.Ok) return result
                return StepOutcome.Ok
            }

            is Action.IfElse -> {
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.WAITING_CONDITION, iter)
                val (branchLabel, branchSteps) = selectIfElseBranch(bridge, action, ctx)
                LogStore.i("Decisão", "Regra \"${step.name ?: "Se/Senão"}\" → $branchLabel (${branchSteps.size} ação(ões))")
                for ((bIdx, bStep) in branchSteps.withIndex()) {
                    if (!currentCoroutineContext().isActive) return StepOutcome.Cancelled
                    when (val outcome = runStep(macro, bStep, bIdx, iter, ctx, callStack)) {
                        StepOutcome.Ok, StepOutcome.Skip -> Unit
                        is StepOutcome.JumpTo, StepOutcome.Cancelled, StepOutcome.Restart, StepOutcome.StopMacro -> return outcome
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

            is Action.GoToStep -> {
                _state.value = RunState.Running(macro.id, idx, RunState.Running.Phase.EXECUTING_ACTION, iter)
                return StepOutcome.JumpTo(action.stepIndex)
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

    private suspend fun runRoutineInline(
        parent: Macro,
        target: Macro,
        parentIdx: Int,
        iter: Int,
        ctx: RunContext,
        callStack: MutableSet<String>
    ): StepOutcome {
        callStack.add(target.id)
        try {
            for ((i, step) in target.steps.withIndex()) {
                if (!step.enabled) continue
                if (!currentCoroutineContext().isActive) return StepOutcome.Cancelled
                when (val outcome = runStep(parent, step, i, iter, ctx, callStack)) {
                    StepOutcome.Ok, StepOutcome.Skip -> Unit
                    is StepOutcome.JumpTo -> Unit // jump interno simples ignorado no inline MVP
                    StepOutcome.Cancelled, StepOutcome.Restart, StepOutcome.StopMacro -> return outcome
                    is StepOutcome.StopWithError -> if (target.stopOnError) return outcome
                }
            }
        } finally {
            callStack.remove(target.id)
        }
        return StepOutcome.Ok
    }

    private suspend fun selectIfElseBranch(
        bridge: AutomationBridge,
        ifElse: Action.IfElse,
        ctx: RunContext
    ): Pair<String, List<Step>> {
        val waitMs = ifElse.waitMs.coerceAtLeast(0L)
        val deadline = System.currentTimeMillis() + waitMs
        while (currentCoroutineContext().isActive) {
            for ((index, branch) in ifElse.branches.withIndex()) {
                if (branchMatches(bridge, branch, ctx)) {
                    val label = com.breasyclick.util.StepDescriber.describeCondition(branch.condition)
                        ?: "Condição ${index + 1}"
                    return "VERDADEIRO ($label)" to branch.steps
                }
            }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) break
            delay(remaining.coerceAtMost(IFELSE_POLL_MS))
        }
        return "SENÃO" to ifElse.elseSteps
    }

    private fun branchMatches(bridge: AutomationBridge, branch: Branch, ctx: RunContext): Boolean =
        when (val c = branch.condition) {
            Condition.None -> true
            is Condition.Delay -> true
            is Condition.TextAppear -> bridge.findNodes(c.query).isNotEmpty()
            is Condition.TextDisappear -> bridge.findNodes(c.query).isEmpty()
            is Condition.Compare -> ctx.compare(c)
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

        /** Proteção contra loop infinito acidental em "Ir para passo" / "Voltar ao início". */
        const val MAX_FLOW_JUMPS = 100

        /** Tempo para o usuário abrir o app alvo antes de começar a rotina. */
        const val START_FOREGROUND_TIMEOUT_MS = 15_000L

        /** Respiro após iniciar, para os marcadores saírem da frente dos toques. */
        const val START_SETTLE_MS = 350L

        /** Checagem curta por passo; se o app alvo já está na frente, não espera. */
        const val STEP_FOREGROUND_TIMEOUT_MS = 3_000L
    }
}