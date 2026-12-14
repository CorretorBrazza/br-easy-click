package com.breasyclick.data

import com.breasyclick.model.Action
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.Trigger
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * Fotografia do rascunho salva em disco (sem o pedido de captura, que é de curta duração).
 */
@Serializable
data class DraftSnapshot(
    val id: String,
    val name: String = "",
    val targetPackage: String = "",
    val startTrigger: Trigger = Trigger.Manual,
    val repeat: RepeatPolicy = RepeatPolicy.Once,
    val intervalMs: Long = Macro.DEFAULT_INTERVAL_MS,
    val steps: List<Step> = emptyList(),
    val isNew: Boolean = true
) {
    fun toDraft(): Draft = Draft(
        id = id,
        name = name,
        targetPackage = targetPackage,
        startTrigger = startTrigger,
        repeat = repeat,
        intervalMs = intervalMs,
        steps = steps,
        isNew = isNew
    )
}

/**
 * Rotina em edição. É a única fonte de verdade compartilhada entre o aplicativo
 * (MacroEditorActivity) e o painel flutuante (OverlayService).
 */
data class Draft(
    val id: String,
    val name: String = "",
    val targetPackage: String = "",
    val startTrigger: Trigger = Trigger.Manual,
    val repeat: RepeatPolicy = RepeatPolicy.Once,
    val intervalMs: Long = Macro.DEFAULT_INTERVAL_MS,
    val steps: List<Step> = emptyList(),
    val isNew: Boolean = true,
    /** Passo que aguarda o usuário arrastar um marcador na tela. */
    val pendingCaptureStepId: String? = null
) {
    fun snapshot(): DraftSnapshot = DraftSnapshot(
        id = id,
        name = name,
        targetPackage = targetPackage,
        startTrigger = startTrigger,
        repeat = repeat,
        intervalMs = intervalMs,
        steps = steps,
        isNew = isNew
    )

    /** Macro pronta para validar/executar, sem gravar. */
    fun toMacro(fallbackTargetPackage: String? = null): Macro? {
        if (steps.isEmpty()) return null
        val pkg = targetPackage.ifBlank { fallbackTargetPackage.orEmpty() }
        if (pkg.isBlank()) return null
        return Macro(
            id = id,
            name = name.ifBlank { "Rotina rápida" },
            targetPackage = pkg,
            startTrigger = startTrigger,
            repeat = repeat,
            intervalMs = intervalMs,
            steps = steps
        )
    }
}

/**
 * Mantém a rotina em edição viva durante o uso do aplicativo e do painel flutuante.
 * Uma única instância fica em AppContainer, então Activity e Service veem o mesmo rascunho.
 */
class DraftStore(
    private val prefs: PrefsStore,
    private val repository: MacroRepository
) {
    private val _state = MutableStateFlow(prefs.loadDraft()?.toDraft())
    val state: StateFlow<Draft?> = _state

    fun draft(): Draft? = _state.value

    fun startNew(targetPackage: String? = null, name: String = "") {
        set(
            Draft(
                id = UUID.randomUUID().toString(),
                name = name,
                targetPackage = targetPackage.orEmpty(),
                isNew = true
            )
        )
    }

    /** Abre uma rotina salva para edição (copia os dados para o rascunho). */
    fun load(macroId: String) {
        val macro = repository.get(macroId) ?: return
        set(
            Draft(
                id = macro.id,
                name = macro.name,
                targetPackage = macro.targetPackage,
                startTrigger = macro.startTrigger,
                repeat = macro.repeat,
                intervalMs = macro.intervalMs,
                steps = macro.steps,
                isNew = false
            )
        )
    }

    fun add(step: Step) = mutate { it.copy(steps = it.steps + step) }

    fun update(stepId: String, transform: (Step) -> Step) = mutate { draft ->
        draft.copy(steps = draft.steps.map { if (it.id == stepId) transform(it) else it })
    }

    fun remove(stepId: String) = mutate { draft ->
        draft.copy(steps = draft.steps.filterNot { it.id == stepId })
    }

    fun move(from: Int, to: Int) = mutate { draft ->
        if (from !in draft.steps.indices || to !in draft.steps.indices || from == to) {
            draft
        } else {
            val list = draft.steps.toMutableList()
            val moved = list.removeAt(from)
            list.add(to, moved)
            draft.copy(steps = list)
        }
    }

    fun setName(name: String) = mutate { it.copy(name = name) }

    fun setTarget(packageName: String) = mutate { it.copy(targetPackage = packageName) }

    fun setTrigger(trigger: Trigger) = mutate { it.copy(startTrigger = trigger) }

    fun setRepeat(repeat: RepeatPolicy) = mutate { it.copy(repeat = repeat) }

    /** Intervalo entre ações da rotina inteira, em milissegundos. */
    fun setInterval(ms: Long) = mutate {
        it.copy(intervalMs = ms.coerceIn(Macro.MIN_INTERVAL_MS, Macro.MAX_INTERVAL_MS))
    }

    /** Marca qual passo deve receber o próximo ponto arrastado na tela. */
    fun requestPoint(stepId: String?) = mutate { it.copy(pendingCaptureStepId = stepId) }

    fun clearPendingCapture() = mutate { it.copy(pendingCaptureStepId = null) }

    fun updateTap(stepId: String, xPct: Float, yPct: Float) = update(stepId) { step ->
        val action = step.action
        if (action is Action.TapPoint) {
            step.copy(action = action.copy(xPct = xPct, yPct = yPct))
        } else {
            step
        }
    }

    fun updateSwipe(
        stepId: String,
        isEnd: Boolean,
        xPct: Float,
        yPct: Float
    ) = update(stepId) { step ->
        val action = step.action
        if (action is Action.Swipe) {
            step.copy(
                action = if (isEnd) {
                    action.copy(x2Pct = xPct, y2Pct = yPct)
                } else {
                    action.copy(x1Pct = xPct, y1Pct = yPct)
                }
            )
        } else {
            step
        }
    }

    /** Aplica um atraso/duração novos em todos os passos de toque e deslize. */
    fun applyTimingToAll(postDelayMs: Long, durationMs: Long) = mutate { draft ->
        draft.copy(
            steps = draft.steps.map { step ->
                when (val action = step.action) {
                    is Action.TapPoint -> step.copy(
                        postDelayMs = postDelayMs,
                        action = action.copy(pressMs = durationMs)
                    )
                    is Action.Swipe -> step.copy(
                        postDelayMs = postDelayMs,
                        action = action.copy(durationMs = durationMs)
                    )
                    else -> step
                }
            }
        )
    }

    /** Valida e grava a rotina em edição. Em caso de sucesso, o rascunho é encerrado. */
    fun save(): SaveResult {
        val current = _state.value ?: return SaveResult.Invalid("Nada para salvar")
        val macro = Macro(
            id = current.id,
            name = current.name,
            targetPackage = current.targetPackage,
            startTrigger = current.startTrigger,
            repeat = current.repeat,
            intervalMs = current.intervalMs,
            steps = current.steps
        )
        val result = repository.save(macro)
        if (result is SaveResult.Ok || result is SaveResult.WarnButSaved) {
            prefs.setSelectedMacroId(macro.id)
            discard()
        }
        return result
    }

    fun discard() = set(null)

    fun hasContent(): Boolean {
        val current = _state.value ?: return false
        return current.steps.isNotEmpty() || current.name.isNotBlank()
    }

    private fun mutate(transform: (Draft) -> Draft) {
        val current = _state.value ?: return
        set(transform(current))
    }

    private fun set(next: Draft?) {
        _state.value = next
        prefs.saveDraft(next?.snapshot())
    }
}
