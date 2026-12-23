package com.breasyclick.ui

import android.app.Activity
import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.LoopMode
import com.breasyclick.model.Step
import com.breasyclick.util.StepDescriber

/** Assistente guiado para criar/editar um bloco "Repetir...". */
object LoopWizard {

    fun show(
        activity: Activity,
        canCapture: Boolean = true,
        initial: Action.Loop? = null,
        onCaptureRequested: ((Action.Loop) -> Unit)? = null,
        onDone: (Action.Loop) -> Unit
    ) {
        val current = initial ?: Action.Loop()
        BigDialogs.choices(
            activity,
            "Como a repetição deve terminar?",
            listOf(
                BigDialogs.Choice(
                    "Até uma condição acontecer",
                    "Ex.: repetir até aparecer \"Aceitar\""
                ) { askUntil(activity, current, canCapture, onCaptureRequested, onDone) },
                BigDialogs.Choice(
                    "Enquanto uma condição durar",
                    "Ex.: repetir enquanto \"Carregando\" aparecer"
                ) { askWhile(activity, current, canCapture, onCaptureRequested, onDone) },
                BigDialogs.Choice("Um número de vezes", "Ex.: 10 tentativas") { askTimes(activity, current, canCapture, onCaptureRequested, onDone) },
                BigDialogs.Choice("Por um tempo", "Ex.: durante 30 segundos") { askDuration(activity, current, canCapture, onCaptureRequested, onDone) }
            )
        ).show()
    }

    private fun askCondition(
        activity: Activity,
        title: String,
        onCondition: (Condition) -> Unit
    ) {
        BigDialogs.choices(
            activity,
            title,
            listOf(
                BigDialogs.Choice("Aparecer um texto", "Ex.: \"Aceitar\"") {
                    BigDialogs.promptText(activity, "Qual texto?", "Ex.: Aceitar", "") { text ->
                        if (text.isBlank()) {
                            BigDialogs.toast(activity, "Digite o texto")
                            return@promptText
                        }
                        onCondition(Condition.TextAppear(StepDescriber.query(text)))
                    }.show()
                },
                BigDialogs.Choice("Sumir um texto / não aparecer", "Ex.: \"Carregando\"") {
                    BigDialogs.promptText(activity, "Qual texto?", "Ex.: Carregando", "") { text ->
                        if (text.isBlank()) {
                            BigDialogs.toast(activity, "Digite o texto")
                            return@promptText
                        }
                        onCondition(Condition.TextDisappear(StepDescriber.query(text)))
                    }.show()
                },
                BigDialogs.Choice("Comparar variável (Plus)", "Ex.: tentativas != 3") {
                    PlusActionDialogs.promptCompare(activity) { condition -> onCondition(condition) }
                }
            )
        ).show()
    }

    private fun askUntil(
        activity: Activity, current: Action.Loop, canCapture: Boolean,
        onCaptureRequested: ((Action.Loop) -> Unit)?, onDone: (Action.Loop) -> Unit
    ) {
        askCondition(activity, "Até o que acontecer?") { condition ->
            val loop = current.copy(mode = LoopMode.UNTIL, condition = condition)
            askBody(activity, loop, canCapture, onCaptureRequested, onDone)
        }
    }

    private fun askWhile(
        activity: Activity, current: Action.Loop, canCapture: Boolean,
        onCaptureRequested: ((Action.Loop) -> Unit)?, onDone: (Action.Loop) -> Unit
    ) {
        askCondition(activity, "Enquanto o que acontecer?") { condition ->
            val loop = current.copy(mode = LoopMode.WHILE, condition = condition)
            askBody(activity, loop, canCapture, onCaptureRequested, onDone)
        }
    }

    private fun askTimes(
        activity: Activity, current: Action.Loop, canCapture: Boolean,
        onCaptureRequested: ((Action.Loop) -> Unit)?, onDone: (Action.Loop) -> Unit
    ) {
        BigDialogs.promptNumber(activity, "Quantas tentativas?", "Ex.: 10", current.times.coerceAtLeast(1).toLong()) { times ->
            askBody(
                activity, current.copy(mode = LoopMode.TIMES, times = times.toInt().coerceIn(1, 10_000)),
                canCapture, onCaptureRequested, onDone
            )
        }.show()
    }

    private fun askDuration(
        activity: Activity, current: Action.Loop, canCapture: Boolean,
        onCaptureRequested: ((Action.Loop) -> Unit)?, onDone: (Action.Loop) -> Unit
    ) {
        BigDialogs.promptNumber(activity, "Por quantos segundos?", "Ex.: 30", (current.timeoutMs / 1000L).coerceAtLeast(1L)) { seconds ->
            val ms = (seconds * 1000L).coerceIn(1_000L, 24 * 60 * 60_000L)
            askBody(
                activity, current.copy(mode = LoopMode.DURATION, timeoutMs = ms),
                canCapture, onCaptureRequested, onDone
            )
        }.show()
    }

    private fun askBody(
        activity: Activity, loop: Action.Loop, canCapture: Boolean,
        onCaptureRequested: ((Action.Loop) -> Unit)?, onDone: (Action.Loop) -> Unit
    ) {
        val body = loop.body.toMutableList()
        fun finish() {
            if (body.isEmpty()) {
                BigDialogs.toast(activity, "Adicione pelo menos uma ação dentro da repetição.")
                return
            }
            askSafety(activity, loop.copy(body = body), onDone)
        }
        fun addNext() {
            val choices = mutableListOf(
                BigDialogs.Choice("Adicionar ação", "Tocar, esperar, deslizar, etc.") {
                    val allowCapture = canCapture && onCaptureRequested != null
                    ActionPicker.chooseAction(activity, ActionPicker.Options(canCapture = allowCapture, inLoop = true)) { pick ->
                        when (pick) {
                            is ActionPick.Chosen -> {
                                body += Step(name = StepDescriber.defaultName(pick.action), action = pick.action)
                                finish()
                            }
                            ActionPick.CaptureTap -> onCaptureRequested?.invoke(loop.copy(body = body))
                        }
                    }
                }
            )
            if (body.isNotEmpty()) choices += BigDialogs.Choice("Pronto, usar ${body.size} ação(ões)", "Continuar") { finish() }
            BigDialogs.choices(activity, "O que fazer em cada tentativa?", choices).show()
        }
        addNext()
    }

    private fun askSafety(activity: Activity, loop: Action.Loop, onDone: (Action.Loop) -> Unit) {
        BigDialogs.promptNumber(
            activity,
            "Limite de segurança (tentativas)",
            "Evita repetir para sempre por engano",
            loop.maxIterations.takeIf { it > 0 }?.toLong() ?: 500L
        ) { max ->
            val safe = loop.copy(maxIterations = max.toInt().coerceIn(1, 10_000))
            val timeout = when (safe.mode) {
                LoopMode.UNTIL, LoopMode.WHILE -> 5 * 60_000L
                LoopMode.DURATION -> safe.timeoutMs
                else -> 0L
            }
            onDone(safe.copy(timeoutMs = timeout))
        }.show()
    }
}
