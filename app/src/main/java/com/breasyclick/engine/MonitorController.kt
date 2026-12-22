package com.breasyclick.engine

import com.breasyclick.data.LogStore
import com.breasyclick.data.PrefsStore
import com.breasyclick.model.Macro
import com.breasyclick.model.MonitorConfig
import com.breasyclick.model.Plan
import com.breasyclick.service.BridgeRegistry
import com.breasyclick.util.MacroValidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber

/**
 * Modo monitor Plus: executa uma macro configurada a cada [MonitorConfig.intervalMs]
 * (padrão 180s), sem sobrepor capturas (trava `ocupado` do engine) e sem disparar
 * quando o app alvo não está em primeiro plano.
 */
class MonitorController(
    private val engine: AutomationEngine,
    private val prefsStore: PrefsStore,
    private val planProvider: () -> Plan,
    private val macroLookup: (String) -> Macro?,
    private val validate: (Macro) -> MacroValidator.Result,
    private val scope: CoroutineScope,
    private val writeVar: (String, String?) -> Unit
) {
    sealed class State {
        data object Off : State()
        data class Running(val config: MonitorConfig, val lastRunAt: Long = 0L, val lastNote: String = "") : State()
        data class Error(val reason: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var job: Job? = null
    private val wakeup = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun savedConfig(): MonitorConfig? {
        val raw = prefsStore.getRawSetting("monitor_config") ?: return null
        return runCatching { json.decodeFromString<MonitorConfig>(raw) }.getOrNull()
    }

    private fun saveConfig(config: MonitorConfig?) {
        prefsStore.setRawSetting("monitor_config", config?.let { json.encodeToString(it) })
    }

    /** Retoma o monitor salvo após reinício do processo (somente se Plus). */
    fun resumeIfConfigured() {
        val config = savedConfig() ?: return
        if (planProvider() != Plan.PLUS) return
        if (state.value is State.Running) return
        launchLoop(config)
    }

    fun start(config: MonitorConfig): Result<Unit> = runCatching {
        check(planProvider() == Plan.PLUS) { "Modo monitor requer o plano Plus." }
        require(config.intervalMs >= MIN_INTERVAL_MS) { "Intervalo mínimo de 5 segundos." }
        val macro = macroLookup(config.macroId)
            ?: error("Rotina de monitor não encontrada: ${config.macroId}")
        when (val v = validate(macro)) {
            is MacroValidator.Result.Error -> error(v.reason)
            else -> Unit
        }
        job?.cancel()
        saveConfig(config)
        launchLoop(config)
    }

    fun stop() {
        job?.cancel()
        job = null
        savedConfig()?.let { writeVar(it.busyVar, "0") }
        _state.value = State.Off
    }

    /** Solicita uma checagem imediata sem alterar o intervalo agendado. */
    fun kick() {
        wakeup.tryEmit(Unit)
    }

    private fun launchLoop(config: MonitorConfig) {
        job?.cancel()
        job = scope.launch {
            _state.value = State.Running(config)
            Timber.i("Monitor iniciado: %s a cada %d ms", config.macroId, config.intervalMs)
            while (currentCoroutineContext().isActive) {
                val macro = macroLookup(config.macroId)
                if (macro == null) {
                    _state.value = State.Error("Rotina de monitor removida")
                    LogStore.w("Monitor", "Rotina ${config.macroId} não encontrada")
                    break
                }
                val bridge = BridgeRegistry.current
                val inForeground = bridge?.foregroundPackage() == macro.targetPackage
                val note = when {
                    bridge == null || !BridgeRegistry.isConnected.value -> "sem serviço de acessibilidade"
                    !inForeground -> "aguardando app alvo em primeiro plano"
                    engine.isBusy -> "ocupado: execução em andamento"
                    else -> null
                }
                if (note == null) {
                    val started = engine.startAndWait(macro)
                    val msg = when (started) {
                        StartResult.Started -> "verificação concluída"
                        else -> "não executada"
                    }
                    _state.value = State.Running(config, System.currentTimeMillis(), msg)
                    LogStore.i("Monitor", msg)
                } else {
                    _state.value = State.Running(config, (state.value as? State.Running)?.lastRunAt ?: 0L, note)
                    LogStore.d("Monitor", note)
                }
                val wait = if (note == "aguardando app alvo em primeiro plano") {
                    FOREGROUND_RETRY_MS
                } else {
                    config.intervalMs
                }
                withTimeoutOrNull(wait) { wakeup.first() }
            }
        }
    }

    companion object {
        const val MIN_INTERVAL_MS = 5_000L
        const val FOREGROUND_RETRY_MS = 15_000L
        const val DEFAULT_INTERVAL_MS = 180_000L
    }
}
