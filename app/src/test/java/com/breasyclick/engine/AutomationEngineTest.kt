package com.breasyclick.engine

import android.graphics.Rect
import com.breasyclick.billing.ExecutionCounter
import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.LoopMode
import com.breasyclick.model.Macro
import com.breasyclick.model.MatchMode
import com.breasyclick.model.Plan
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import com.breasyclick.service.AutomationBridge
import com.breasyclick.service.BridgeRegistry
import com.breasyclick.service.GestureResult
import com.breasyclick.service.NodeHit
import com.breasyclick.util.MacroValidator
import com.breasyclick.util.ScreenProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Aceitação do interpretador estruturado, sem dependência de dispositivo Android. */
class AutomationEngineTest {

    private val target = "com.alvo"
    private lateinit var scope: CoroutineScope
    private lateinit var bridge: FakeBridge
    private lateinit var engine: AutomationEngine
    private val routines = mutableMapOf<String, Macro>()
    private val states = mutableListOf<RunState>()

    @Before
    fun setUp() {
        // Dispatchers.Default (e não Unconfined) é necessário para que delay()
        // (usado por Action.Wait e pausa entre ações) retorne nos testes JVM.
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        bridge = FakeBridge(target)
        BridgeRegistry.register(bridge)
        routines.clear()
        engine = AutomationEngine(
            counter = FakeCounter(),
            planProvider = { Plan.PLUS },
            validate = { MacroValidator.Result.Ok },
            screen = FakeScreen(),
            gestures = GestureExecutor(FakeScreen()),
            scope = scope,
            routineLookup = { routines[it] },
            settleMs = 0L
        )
        scope.launch { engine.state.collect { states += it } }
    }

    @After
    fun tearDown() {
        BridgeRegistry.clear()
        scope.cancel()
    }

    private fun macro(
        steps: List<Step>,
        repeat: RepeatPolicy = RepeatPolicy.Once,
        pkg: String = target,
        id: String = "macro-1"
    ) = Macro(name = "Teste", targetPackage = pkg, steps = steps, repeat = repeat, intervalMs = 0L, id = id)

    private val tap = Step(action = Action.TapPoint(0.5f, 0.5f))

    private fun until(text: String, body: List<Step>, maxIterations: Int = 20, timeoutMs: Long = 5_000L) = Step(
        action = Action.Loop(
            mode = LoopMode.UNTIL,
            condition = Condition.TextAppear(TextQuery(text)),
            body = body,
            maxIterations = maxIterations,
            timeoutMs = timeoutMs
        )
    )

    // ------------------------------------------------------------ Repetir ATÉ

    @Test
    fun `repetir ate a condicao ser aceita para no momento certo`() = runBlocking {
        bridge.onTap = { count -> if (count == 3) bridge.addText("Aceitar") }

        val result = engine.startAndWait(macro(listOf(until("Aceitar", listOf(tap)))))

        assertEquals(StartResult.Started, result)
        assertEquals(3, bridge.taps.size)
        assertEquals(RunState.Completed("macro-1", 1), engine.state.value)
    }

    @Test
    fun `repetir ate respeita limite maximo de tentativas`() = runBlocking {
        val result = engine.startAndWait(macro(listOf(until("Nunca aparece", listOf(tap), maxIterations = 4))))

        assertEquals(StartResult.Started, result)
        assertEquals(4, bridge.taps.size)
        assertTrue(engine.state.value is RunState.Completed)
    }

    @Test
    fun `repetir ate respeita tempo limite`() = runBlocking {
        val body = listOf(Step(action = Action.Wait(80)), tap)
        val loop = until("Nunca aparece", body, maxIterations = 100, timeoutMs = 300L)

        val result = engine.startAndWait(macro(listOf(loop)))

        assertEquals(StartResult.Started, result)
        assertTrue(bridge.taps.size in 1..6)
        assertTrue(engine.state.value is RunState.Completed)
    }

    // ------------------------------------------------------------ Repetir ENQUANTO / N / TEMPO

    @Test
    fun `repetir enquanto para quando a condicao deixa de valer`() = runBlocking {
        bridge.addText("Carregando")
        bridge.onTap = { count -> if (count == 2) bridge.removeText("Carregando") }
        val loop = Step(
            action = Action.Loop(
                mode = LoopMode.WHILE,
                condition = Condition.TextAppear(TextQuery("Carregando")),
                body = listOf(tap),
                maxIterations = 20,
                timeoutMs = 5_000L
            )
        )

        engine.startAndWait(macro(listOf(loop)))

        assertEquals(2, bridge.taps.size)
    }

    @Test
    fun `repetir N vezes executa exatamente N vezes`() = runBlocking {
        val loop = Step(action = Action.Loop(mode = LoopMode.TIMES, times = 4, body = listOf(tap)))

        engine.startAndWait(macro(listOf(loop)))

        assertEquals(4, bridge.taps.size)
    }

    @Test
    fun `repetir por tempo termina dentro do prazo`() = runBlocking {
        val loop = Step(
            action = Action.Loop(
                mode = LoopMode.DURATION,
                timeoutMs = 260L,
                body = listOf(Step(action = Action.Wait(60)), tap),
                maxIterations = 100
            )
        )

        engine.startAndWait(macro(listOf(loop)))

        assertTrue(bridge.taps.size in 1..8)
        assertTrue(engine.state.value is RunState.Completed)
    }

    // ------------------------------------------------------------ Se / Senão

    @Test
    fun `se espera a condicao antes de escolher o entao`() = runBlocking {
        val thenTap = Step(action = Action.TapPoint(0.2f, 0.2f))
        val elseTap = Step(action = Action.TapPoint(0.8f, 0.8f))
        val rule = Step(
            action = Action.IfElse(
                branches = listOf(Branch(Condition.TextAppear(TextQuery("OK")), listOf(thenTap))),
                elseSteps = listOf(elseTap),
                waitMs = 1_000L
            )
        )
        scope.launch {
            kotlinx.coroutines.delay(150L)
            bridge.addText("OK")
        }

        engine.startAndWait(macro(listOf(rule)))

        assertEquals(listOf(200 to 200), bridge.taps)
    }

    @Test
    fun `se cai no senao quando a condicao nao acontece no tempo`() = runBlocking {
        val thenTap = Step(action = Action.TapPoint(0.2f, 0.2f))
        val elseTap = Step(action = Action.TapPoint(0.8f, 0.8f))
        val rule = Step(
            action = Action.IfElse(
                branches = listOf(Branch(Condition.TextAppear(TextQuery("OK")), listOf(thenTap))),
                elseSteps = listOf(elseTap),
                waitMs = 150L
            )
        )

        engine.startAndWait(macro(listOf(rule)))

        assertEquals(listOf(800 to 800), bridge.taps)
    }

    // ------------------------------------------------------------ Break / Continue

    @Test
    fun `prxima tentativa pula o resto do corpo`() = runBlocking {
        val second = Step(action = Action.TapPoint(0.9f, 0.9f))
        val loop = Step(
            action = Action.Loop(
                mode = LoopMode.TIMES,
                times = 3,
                body = listOf(tap, Step(action = Action.ContinueLoop), second)
            )
        )

        engine.startAndWait(macro(listOf(loop)))

        assertEquals(3, bridge.taps.size)
        assertTrue(bridge.taps.all { it == 500 to 500 })
    }

    @Test
    fun `sair do loop encerra a repeticao`() = runBlocking {
        val loop = Step(
            action = Action.Loop(
                mode = LoopMode.TIMES,
                times = 5,
                body = listOf(tap, Step(action = Action.BreakLoop), tap)
            )
        )

        engine.startAndWait(macro(listOf(loop)))

        assertEquals(1, bridge.taps.size)
    }

    // ------------------------------------------------------------ ForDuration / legado

    @Test
    fun `repeticao por tempo da rotina e respeitada mesmo com salto legado`() = runBlocking {
        val steps = listOf(tap, Step(action = Action.Wait(20)), Step(action = Action.GoToStart))
        val result = engine.startAndWait(macro(steps, repeat = RepeatPolicy.ForDuration(250L)))

        assertEquals(StartResult.Started, result)
        assertTrue(bridge.taps.size in 1..30)
        assertTrue(engine.state.value is RunState.Completed)
    }

    @Test
    fun `salto legado goto step continua funcionando`() = runBlocking {
        val a = Step(action = Action.TapPoint(0.1f, 0.1f))
        val b = Step(action = Action.TapPoint(0.2f, 0.2f))
        val c = Step(action = Action.TapPoint(0.3f, 0.3f))
        val steps = listOf(a, Step(action = Action.GoToStep(2)), b, c)

        engine.startAndWait(macro(steps))

        assertEquals(listOf(100 to 100, 200 to 200, 300 to 300), bridge.taps)
    }

    // ------------------------------------------------------------ StartRoutine / rótulos

    @Test
    fun `start routine compartilha variaveis e usa contexto da rotina chamada`() = runBlocking {
        val child = Macro(
            id = "child",
            name = "Filha",
            targetPackage = "com.outro",
            steps = listOf(tap)
        )
        val parent = macro(
            listOf(
                Step(action = Action.SetVariable("sinal", "ok")),
                Step(action = Action.StartRoutine("child"))
            ),
            id = "parent"
        )
        val switched = mutableListOf<String>()
        bridge.appLauncher = { pkg ->
            switched += pkg
            bridge.foreground = pkg
            true
        }

        routines["child"] = child
        val result = engine.startAndWait(parent)

        assertEquals(StartResult.Started, result)
        assertEquals(listOf("com.outro"), switched)
        assertEquals(1, bridge.taps.size)
    }

    @Test
    fun `rotulos de execucao mostram o caminho real dentro de regra e loop`() = runBlocking {
        bridge.onTap = { count -> if (count == 2) bridge.addText("Aceitar") }
        val rule = Step(
            action = Action.IfElse(
                branches = listOf(Branch(Condition.TextAppear(TextQuery("Aceitar")), listOf(tap))),
                elseSteps = listOf(tap),
                waitMs = 0L
            )
        )
        engine.startAndWait(macro(listOf(until("Aceitar", listOf(rule)))))

        val labels = states.filterIsInstance<RunState.Running>().map { it.stepLabel }
        assertTrue(labels.any { "Tentativa" in it })
        assertTrue(labels.any { "Então" in it || "Senão" in it })
    }

    @Test
    fun `erro de timeout informa o caminho real do passo`() = runBlocking {
        val inner = Step(action = Action.WaitText(TextQuery("Nunca"), timeoutMs = 100L))
        val rule = Step(
            action = Action.IfElse(
                branches = listOf(Branch(Condition.None, listOf(inner))),
                waitMs = 0L
            )
        )

        engine.startAndWait(macro(listOf(rule)))

        val error = engine.state.value as? RunState.Error.Timeout
        assertTrue(error != null)
        assertTrue(error!!.stepLabel.contains("Então"))
    }

    // ------------------------------------------------------------ fakes

    private class FakeScreen : ScreenProvider {
        override fun width(): Int = 1000
        override fun height(): Int = 1000
        override fun isReady(): Boolean = true
    }

    private class FakeCounter : ExecutionCounter {
        override fun remainingToday(plan: Plan): Int = Int.MAX_VALUE
        override fun canWatchReward(plan: Plan): Boolean = false
        override fun canExecute(plan: Plan): Boolean = true
        override fun tryConsume(plan: Plan): Boolean = true
    }

    private class FakeBridge(private val initialTarget: String) : AutomationBridge {
        override val isReady: Boolean = true
        var foreground: String? = initialTarget
        var appLauncher: (String) -> Boolean = { false }
        var onTap: ((Int) -> Unit)? = null
        val visible = mutableSetOf<String>()
        val taps = mutableListOf<Pair<Int, Int>>()
        val nodes = mutableListOf<String>()
        val globals = mutableListOf<Int>()
        private val wakeups = MutableSharedFlow<Unit>(extraBufferCapacity = 128)

        override fun foregroundPackage(): String? = foreground

        override fun findNodes(query: TextQuery): List<NodeHit> {
            val found = visible.any { matches(it, query) }
            return if (found) listOf(NodeHit(Rect(), null, null, null, null)) else emptyList()
        }

        override fun captureScreenTexts(): List<String> = visible.toList()

        override suspend fun dispatchTap(xPx: Int, yPx: Int, pressMs: Long): GestureResult {
            taps += xPx to yPx
            onTap?.invoke(taps.size)
            return GestureResult.Success
        }

        override suspend fun dispatchSwipe(
            x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long
        ): GestureResult = GestureResult.Success

        override suspend fun performNodeClick(query: TextQuery): Boolean {
            nodes += query.value
            return findNodes(query).isNotEmpty()
        }

        override fun performGlobal(action: Int): Boolean {
            globals += action
            return true
        }

        override fun wakeupFlow(): Flow<Unit> = wakeups

        fun addText(s: String) {
            visible += s
            wakeups.tryEmit(Unit)
        }

        fun removeText(s: String) {
            visible -= s
            wakeups.tryEmit(Unit)
        }

        private fun matches(text: String, query: TextQuery): Boolean = when (query.match) {
            MatchMode.Exact -> text.equals(query.value, ignoreCase = query.ignoreCase)
            MatchMode.Contains -> text.contains(query.value, ignoreCase = query.ignoreCase)
            MatchMode.Regex -> runCatching {
                Regex(query.value, if (query.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
                    .containsMatchIn(text)
            }.getOrDefault(false)
        }
    }
}
