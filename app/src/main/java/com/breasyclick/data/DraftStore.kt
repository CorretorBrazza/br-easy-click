package com.breasyclick.data

import com.breasyclick.model.Action
import com.breasyclick.model.Macro
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.Trigger
import com.breasyclick.util.StepTree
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
 *
 * Toda edição de passo passa por [StepTree] e é endereçada por caminho (id), nunca
 * por posição na lista da tela: era isso que fazia "editar um passo e mudar outro"
 * e "a regra recriada ir para o fim da rotina".
 */
class DraftStore(
    private val prefs: PrefsStore,
    private val repository: MacroRepository
) {
    private val _state = MutableStateFlow(prefs.loadDraft()?.toDraft())
    val state: StateFlow<Draft?> = _state

    private val _undoDepth = MutableStateFlow(0)

    /** Quantos passos dá para desfazer (0 = nada). */
    val undoDepth: StateFlow<Int> = _undoDepth

    private val undoStack = ArrayList<Draft>()

    /** Estado como está no disco; serve para saber se há alterações não salvas. */
    private var baseline: DraftSnapshot? = null

    init {
        val restored = _state.value
        if (restored != null) {
            undoStack.clear()
            _undoDepth.value = 0
            baseline = if (restored.isNew) {
                DraftSnapshot(id = restored.id)
            } else {
                repository.get(restored.id)?.let { macroToSnapshot(it) } ?: restored.snapshot()
            }
        }
    }

    fun draft(): Draft? = _state.value

    fun startNew(targetPackage: String? = null, name: String = "") {
        undoStack.clear()
        _undoDepth.value = 0
        val fresh = Draft(
            id = UUID.randomUUID().toString(),
            name = name,
            targetPackage = targetPackage.orEmpty(),
            isNew = true
        )
        baseline = fresh.snapshot()
        set(fresh, recordUndo = false)
    }

    /**
     * Abre uma rotina salva para edição (copia os dados para o rascunho).
     *
     * @return false quando a rotina não existe mais — antes o editor continuava
     * aberto com o rascunho anterior, sem avisar.
     */
    fun load(macroId: String): Boolean {
        val macro = repository.get(macroId) ?: return false
        undoStack.clear()
        _undoDepth.value = 0
        val steps = StepTree.ensureUniqueIds(macro.steps)
        val next = Draft(
            id = macro.id,
            name = macro.name,
            targetPackage = macro.targetPackage,
            startTrigger = macro.startTrigger,
            repeat = macro.repeat,
            intervalMs = macro.intervalMs,
            steps = steps,
            isNew = false
        )
        baseline = next.snapshot()
        set(next, recordUndo = false)
        return true
    }

    /** Há alterações que ainda não foram gravadas? */
    fun isDirty(): Boolean {
        val current = _state.value ?: return false
        val base = baseline ?: return false
        return current.snapshot() != base
    }

    // ------------------------------------------------------------ passos

    fun add(step: Step) = mutate { it.copy(steps = it.steps + step) }

    fun insertAfter(path: StepTree.Path, step: Step) = editSteps { steps ->
        StepTree.insertAfter(steps, path, step)
    }

    fun replace(path: StepTree.Path, step: Step) = editSteps { steps ->
        StepTree.replace(steps, path, step)
    }

    fun updateAt(path: StepTree.Path, transform: (Step) -> Step) = editSteps { steps ->
        StepTree.update(steps, path, transform)
    }

    fun removeAt(path: StepTree.Path) = editSteps { steps ->
        StepTree.remove(steps, path)
    }

    fun moveAt(path: StepTree.Path, delta: Int) = editSteps { steps ->
        StepTree.move(steps, path, delta)
    }

    fun update(stepId: String, transform: (Step) -> Step) = mutate { draft ->
        val path = StepTree.pathOf(draft.steps, stepId) ?: return@mutate draft
        draft.copy(steps = StepTree.update(draft.steps, path, transform))
    }

    fun remove(stepId: String) = mutate { draft ->
        val path = StepTree.pathOf(draft.steps, stepId) ?: return@mutate draft
        draft.copy(steps = StepTree.remove(draft.steps, path))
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

    fun setName(name: String) = mutateQuiet { it.copy(name = name) }

    fun setTarget(packageName: String) = mutateQuiet { it.copy(targetPackage = packageName) }

    fun setTrigger(trigger: Trigger) = mutateQuiet { it.copy(startTrigger = trigger) }

    fun setRepeat(repeat: RepeatPolicy) = mutateQuiet { it.copy(repeat = repeat) }

    /** Intervalo entre ações da rotina inteira, em milissegundos. */
    fun setInterval(ms: Long) = mutateQuiet {
        it.copy(intervalMs = ms.coerceIn(Macro.MIN_INTERVAL_MS, Macro.MAX_INTERVAL_MS))
    }

    /** Marca qual passo deve receber o próximo ponto arrastado na tela. */
    fun requestPoint(stepId: String?) = mutateQuiet { it.copy(pendingCaptureStepId = stepId) }

    fun clearPendingCapture() = mutateQuiet { it.copy(pendingCaptureStepId = null) }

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

    // ------------------------------------------------------------ desfazer

    fun canUndo(): Boolean = undoStack.isNotEmpty()

    /** Volta ao estado anterior à última alteração. */
    fun undo(): Boolean {
        val previous = undoStack.removeLastOrNull() ?: return false
        _state.value = previous
        prefs.saveDraft(previous.snapshot())
        _undoDepth.value = undoStack.size
        return true
    }

    // ------------------------------------------------------------ gravação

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
            baseline = current.snapshot()
            discard()
        }
        return result
    }

    fun discard() {
        undoStack.clear()
        _undoDepth.value = 0
        baseline = null
        set(null, recordUndo = false)
    }

    fun hasContent(): Boolean {
        val current = _state.value ?: return false
        return current.steps.isNotEmpty() || current.name.isNotBlank()
    }

    // ------------------------------------------------------------ interno

    private fun editSteps(transform: (List<Step>) -> List<Step>) = mutate { draft ->
        draft.copy(steps = transform(draft.steps))
    }

    private fun mutate(transform: (Draft) -> Draft) {
        val current = _state.value ?: return
        set(transform(current))
    }

    /** Muda o rascunho sem criar ponto de desfazer (texto, velocidade, repetição). */
    private fun mutateQuiet(transform: (Draft) -> Draft) {
        val current = _state.value ?: return
        set(transform(current), recordUndo = false)
    }

    private fun set(next: Draft?, recordUndo: Boolean = true) {
        val previous = _state.value
        _state.value = next
        prefs.saveDraft(next?.snapshot())
        if (next == null) return
        if (recordUndo && previous != null && previous.withoutPending() != next.withoutPending()) {
            undoStack.add(previous)
            while (undoStack.size > MAX_UNDO) undoStack.removeAt(0)
            _undoDepth.value = undoStack.size
        }
    }

    private fun Draft.withoutPending(): Draft =
        if (pendingCaptureStepId == null) this else copy(pendingCaptureStepId = null)

    private fun macroToSnapshot(macro: Macro): DraftSnapshot = DraftSnapshot(
        id = macro.id,
        name = macro.name,
        targetPackage = macro.targetPackage,
        startTrigger = macro.startTrigger,
        repeat = macro.repeat,
        intervalMs = macro.intervalMs,
        steps = macro.steps,
        isNew = false
    )

    private companion object {
        const val MAX_UNDO = 25
    }
}
