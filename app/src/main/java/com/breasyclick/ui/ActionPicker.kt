package com.breasyclick.ui

import android.app.Activity
import android.widget.Toast
import com.breasyclick.App
import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.GlobalKind
import com.breasyclick.model.LoopMode
import com.breasyclick.model.MatchMode
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import com.breasyclick.util.StepDescriber

sealed class StepEdit {
    data class Changed(val step: Step) : StepEdit()
    data class Capture(val step: Step) : StepEdit()
    data object OpenRule : StepEdit()
    data object OpenLoop : StepEdit()
    data object MoveUp : StepEdit()
    data object MoveDown : StepEdit()
    data object Remove : StepEdit()
}

sealed class ActionPick {
    data class Chosen(val action: Action) : ActionPick()
    data object CaptureTap : ActionPick()
}

/** Menu único para criar e editar ações — usado na rotina, dentro de regras e loops. */
object ActionPicker {

    data class Options(
        val canCapture: Boolean = false,
        val canMoveUp: Boolean = false,
        val canMoveDown: Boolean = false,
        val inLoop: Boolean = false
    )

    fun chooseAction(activity: Activity, options: Options, onPick: (ActionPick) -> Unit) {
        val choices = mutableListOf<BigDialogs.Choice>()
        choices += BigDialogs.Choice("Repetir...", "Até uma condição, N vezes ou por tempo") {
            LoopWizard.show(activity, options.canCapture) { loop -> onPick(ActionPick.Chosen(loop)) }
        }
        if (options.canCapture) {
            choices += BigDialogs.Choice("Tocar na tela", "Marque o ponto no aplicativo") {
                onPick(ActionPick.CaptureTap)
            }
        }
        choices += BigDialogs.Choice("Tocar em um texto", "Ex.: botão \"Aceitar\"") {
            promptTapNode(activity) { onPick(ActionPick.Chosen(it)) }
        }
        choices += BigDialogs.Choice("Esperar um tempo", "Pausa antes da próxima ação") {
            promptWait(activity) { onPick(ActionPick.Chosen(it)) }
        }
        choices += BigDialogs.Choice("Deslizar a tela", "Rolar para cima, baixo ou para os lados") {
            chooseSwipe(activity) { onPick(ActionPick.Chosen(it)) }
        }
        choices += BigDialogs.Choice("Se / Senão", "Se acontecer, fazer... senão fazer...") {
            RuleEditorDialog(activity, Action.IfElse(), null, options.canCapture, onSave = { rule, name ->
                onPick(ActionPick.Chosen(rule.copy(branches = rule.branches)))
            }).show()
        }
        choices += BigDialogs.Choice("Mais opções", "Esperar texto, botão do celular, parar...") {
            chooseMoreActions(activity, options, onPick)
        }
        BigDialogs.choices(activity, "O que fazer?", choices).show()
    }

    private fun chooseMoreActions(activity: Activity, options: Options, onPick: (ActionPick) -> Unit) {
        val choices = mutableListOf<BigDialogs.Choice>()
        choices += BigDialogs.Choice("Esperar um texto", "Continua quando o texto aparecer ou sumir") {
            chooseWaitText(activity) { onPick(ActionPick.Chosen(it)) }
        }
        choices += BigDialogs.Choice("Botão do celular", "Voltar, tela inicial ou notificações") {
            chooseGlobal(activity) { onPick(ActionPick.Chosen(it)) }
        }
        if (options.inLoop) {
            choices += BigDialogs.Choice("Sair do loop", "Encerra a repetição atual") {
                onPick(ActionPick.Chosen(Action.BreakLoop))
            }
            choices += BigDialogs.Choice("Próxima tentativa", "Vai para a próxima tentativa do loop") {
                onPick(ActionPick.Chosen(Action.ContinueLoop))
            }
        }
        choices += BigDialogs.Choice("Parar a rotina", "Termina tudo na hora") {
            onPick(ActionPick.Chosen(Action.Stop))
        }
        choices += BigDialogs.Choice("Ações Plus (Variáveis, Apps, Webhook)", "Ler tela, variáveis, abrir app, notificar...") {
            choosePlusActions(activity, onPick)
        }
        BigDialogs.choices(activity, "Mais opções", choices).show()
    }

    private fun choosePlusActions(activity: Activity, onPick: (ActionPick) -> Unit) {
        BigDialogs.choices(
            activity,
            "Ações Plus",
            listOf(
                BigDialogs.Choice("Ler texto da tela", "Extrai texto/número (ex.: \"X de Y\") para variáveis") {
                    PlusActionDialogs.promptGetText(activity) { onPick(ActionPick.Chosen(it)) }
                },
                BigDialogs.Choice("Definir variável", "Guarda valor em memória ou persistente") {
                    PlusActionDialogs.promptSetVariable(activity) { onPick(ActionPick.Chosen(it)) }
                },
                BigDialogs.Choice("Abrir aplicativo", "Abre outro app no celular") {
                    PlusActionDialogs.promptLaunchApp(activity) { onPick(ActionPick.Chosen(it)) }
                },
                BigDialogs.Choice("Enviar notificação", "Alerta com {variavel} no texto") {
                    PlusActionDialogs.promptNotify(activity) { onPick(ActionPick.Chosen(it)) }
                },
                BigDialogs.Choice("Enviar Webhook (HTTP)", "POST/GET com JSON e {variavel}") {
                    PlusActionDialogs.promptHttpRequest(activity) { onPick(ActionPick.Chosen(it)) }
                },
                BigDialogs.Choice("Executar outra rotina", "Encadeia uma rotina salva") {
                    PlusActionDialogs.promptStartRoutine(activity) { onPick(ActionPick.Chosen(it)) }
                }
            )
        ).show()
    }

    fun editStep(activity: Activity, step: Step, options: Options, onResult: (StepEdit) -> Unit) {
        val choices = mutableListOf<BigDialogs.Choice>()
        val action = step.action

        when (action) {
            is Action.TapPoint -> {
                if (options.canCapture) {
                    choices += BigDialogs.Choice("Marcar um novo ponto", "Abre o marcador na tela") {
                        onResult(StepEdit.Capture(step))
                    }
                }
                choices += BigDialogs.Choice("Duração do toque", "Hoje: ${action.pressMs} ms") {
                    BigDialogs.promptNumber(activity, "Duração do toque (ms)", "Ex.: 50", action.pressMs.coerceAtLeast(1L)) { ms ->
                        onResult(StepEdit.Changed(step.copy(action = action.copy(pressMs = ms.coerceIn(1L, 10_000L)))))
                    }.show()
                }
            }

            is Action.TapNode -> {
                choices += BigDialogs.Choice("Trocar o texto", "Hoje: \"${action.query.value}\"") {
                    BigDialogs.promptText(activity, "Texto para tocar", "Ex.: Aceitar", action.query.value) { text ->
                        onResult(StepEdit.Changed(step.copy(name = "Tocar em \"$text\"", action = action.copy(query = action.query.copy(value = text.trim())))))
                    }.show()
                }
                choices += BigDialogs.Choice("Como encontrar o texto", "Hoje: ${matchLabel(action.query)}") {
                    chooseMatchMode(activity, action.query) { query ->
                        onResult(StepEdit.Changed(step.copy(action = action.copy(query = query))))
                    }
                }
            }

            is Action.Wait -> {
                choices += BigDialogs.Choice("Mudar o tempo", "Hoje: ${StepDescriber.describeAction(action)}") {
                    BigDialogs.promptNumber(activity, "Segundos de espera", "Ex.: 2", (action.ms / 1000L).coerceAtLeast(1L)) { seconds ->
                        val ms = (seconds * 1000L).coerceAtLeast(100L)
                        onResult(StepEdit.Changed(step.copy(name = StepDescriber.defaultName(Action.Wait(ms)), action = Action.Wait(ms))))
                    }.show()
                }
            }

            is Action.WaitText -> {
                val verb = if (action.absent) "sumir" else "aparecer"
                choices += BigDialogs.Choice("Trocar o texto", "Hoje: \"${action.query.value}\"") {
                    BigDialogs.promptText(activity, "Texto que deve $verb", "Ex.: Carregando", action.query.value) { text ->
                        onResult(StepEdit.Changed(step.copy(action = action.copy(query = action.query.copy(value = text.trim())))))
                    }.show()
                }
                choices += BigDialogs.Choice("Mudar o tempo máximo", "Hoje: ${action.timeoutMs / 1000L}s") {
                    BigDialogs.promptNumber(activity, "Tempo máximo (segundos)", "Ex.: 15", (action.timeoutMs / 1000L).coerceAtLeast(1L)) { seconds ->
                        onResult(StepEdit.Changed(step.copy(action = action.copy(timeoutMs = (seconds * 1000L).coerceIn(1000L, 10 * 60_000L)))))
                    }.show()
                }
                choices += BigDialogs.Choice(if (action.absent) "Esperar o texto aparecer" else "Esperar o texto sumir", "Hoje: esperar $verb") {
                    onResult(StepEdit.Changed(step.copy(action = action.copy(absent = !action.absent))))
                }
            }

            is Action.Swipe -> {
                choices += BigDialogs.Choice("Mudar a direção", "Hoje: ${StepDescriber.describeAction(action)}") {
                    chooseSwipe(activity) { newAction ->
                        val swipe = newAction as Action.Swipe
                        onResult(StepEdit.Changed(step.copy(name = StepDescriber.defaultName(swipe), action = swipe.copy(durationMs = action.durationMs))))
                    }
                }
            }

            is Action.Global -> choices += BigDialogs.Choice("Trocar o botão", "Hoje: ${StepDescriber.describeAction(action)}") {
                chooseGlobal(activity) { newAction -> onResult(StepEdit.Changed(step.copy(name = null, action = newAction))) }
            }

            is Action.IfElse -> choices += BigDialogs.Choice("Editar a regra", "Ver e mudar as condições e as ações") {
                onResult(StepEdit.OpenRule)
            }

            is Action.Loop -> choices += BigDialogs.Choice("Editar o loop", "Condição, ações e limites") {
                onResult(StepEdit.OpenLoop)
            }

            Action.BreakLoop, Action.ContinueLoop -> Unit

            is Action.GetText -> choices += BigDialogs.Choice("Editar leitura de tela", StepDescriber.describeAction(action)) {
                PlusActionDialogs.promptGetText(activity, action) { updated -> onResult(StepEdit.Changed(step.copy(name = null, action = updated))) }
            }
            is Action.SetVariable -> choices += BigDialogs.Choice("Editar variável", StepDescriber.describeAction(action)) {
                PlusActionDialogs.promptSetVariable(activity, action) { updated -> onResult(StepEdit.Changed(step.copy(name = null, action = updated))) }
            }
            is Action.LaunchApp -> choices += BigDialogs.Choice("Trocar aplicativo", StepDescriber.describeAction(action)) {
                PlusActionDialogs.promptLaunchApp(activity, action) { updated -> onResult(StepEdit.Changed(step.copy(name = null, action = updated))) }
            }
            is Action.HttpRequest -> choices += BigDialogs.Choice("Editar Webhook (HTTP)", StepDescriber.describeAction(action)) {
                PlusActionDialogs.promptHttpRequest(activity, action) { updated -> onResult(StepEdit.Changed(step.copy(name = null, action = updated))) }
            }
            is Action.Notify -> choices += BigDialogs.Choice("Editar notificação", StepDescriber.describeAction(action)) {
                PlusActionDialogs.promptNotify(activity, action) { updated -> onResult(StepEdit.Changed(step.copy(name = null, action = updated))) }
            }
            is Action.StartRoutine -> choices += BigDialogs.Choice("Trocar rotina chamada", StepDescriber.describeAction(action)) {
                PlusActionDialogs.promptStartRoutine(activity, action) { updated -> onResult(StepEdit.Changed(step.copy(name = null, action = updated))) }
            }
            Action.Stop, Action.GoToStart, is Action.GoToStep -> Unit
        }

        choices += BigDialogs.Choice("Trocar o tipo de ação", "Vira esperar, deslizar, tocar em texto...") {
            chooseAction(activity, options) { pick ->
                when (pick) {
                    is ActionPick.Chosen -> onResult(StepEdit.Changed(step.copy(name = null, action = pick.action)))
                    ActionPick.CaptureTap -> onResult(StepEdit.Capture(step))
                }
            }
        }
        choices += BigDialogs.Choice("Alterar o nome do passo", "Só o texto que aparece na lista") {
            BigDialogs.promptText(activity, "Nome do passo", StepDescriber.defaultName(step.action), step.name.orEmpty(), allowEmpty = true) { name ->
                onResult(StepEdit.Changed(step.copy(name = name.ifBlank { null })))
            }.show()
        }
        if (options.canMoveUp) choices += BigDialogs.Choice("Mover para cima") { onResult(StepEdit.MoveUp) }
        if (options.canMoveDown) choices += BigDialogs.Choice("Mover para baixo") { onResult(StepEdit.MoveDown) }
        choices += BigDialogs.Choice("Excluir esta ação", "Remove só este passo") { onResult(StepEdit.Remove) }
        BigDialogs.choices(activity, "Editar: ${stepTitle(step)}", choices).show()
    }

    fun stepTitle(step: Step): String =
        step.name?.takeIf { it.isNotBlank() } ?: StepDescriber.defaultName(step.action)

    fun promptTapNode(activity: Activity, onDone: (Action) -> Unit) {
        BigDialogs.promptText(activity, "Texto para tocar", "Ex.: Aceitar", "") { text ->
            onDone(Action.TapNode(StepDescriber.query(text)))
        }.show()
    }

    fun promptWait(activity: Activity, onDone: (Action) -> Unit) {
        BigDialogs.promptNumber(activity, "Quanto tempo esperar?", "Segundos (ex.: 2)", 2L) { seconds ->
            onDone(Action.Wait((seconds * 1000L).coerceAtLeast(100L)))
        }.show()
    }

    fun chooseWaitText(activity: Activity, onDone: (Action) -> Unit) {
        BigDialogs.choices(activity, "Esperar o texto...", listOf(
            BigDialogs.Choice("Aparecer na tela") { promptWaitText(activity, absent = false, onDone) },
            BigDialogs.Choice("Sumir da tela") { promptWaitText(activity, absent = true, onDone) }
        )).show()
    }

    private fun promptWaitText(activity: Activity, absent: Boolean, onDone: (Action) -> Unit) {
        val verb = if (absent) "sumir" else "aparecer"
        BigDialogs.promptText(activity, "Texto que deve $verb", "Ex.: Carregando", "") { text ->
            BigDialogs.promptNumber(activity, "Tempo máximo (segundos)", "Ex.: 15", 15L) { seconds ->
                onDone(Action.WaitText(StepDescriber.query(text), (seconds * 1000L).coerceIn(1000L, 10 * 60_000L), absent))
            }.show()
        }.show()
    }

    fun chooseSwipe(activity: Activity, onDone: (Action) -> Unit) {
        BigDialogs.choices(activity, "Deslizar para...", listOf(
            BigDialogs.Choice("Cima", "Rolar a tela para cima") { onDone(Action.Swipe(0.5f, 0.7f, 0.5f, 0.3f, 400)) },
            BigDialogs.Choice("Baixo", "Rolar a tela para baixo") { onDone(Action.Swipe(0.5f, 0.3f, 0.5f, 0.7f, 400)) },
            BigDialogs.Choice("Esquerda") { onDone(Action.Swipe(0.8f, 0.5f, 0.2f, 0.5f, 400)) },
            BigDialogs.Choice("Direita") { onDone(Action.Swipe(0.2f, 0.5f, 0.8f, 0.5f, 400)) }
        )).show()
    }

    fun chooseGlobal(activity: Activity, onDone: (Action) -> Unit) {
        BigDialogs.choices(activity, "Qual botão do celular?", listOf(
            BigDialogs.Choice("Voltar", "Volta para a tela anterior") { onDone(Action.Global(GlobalKind.BACK)) },
            BigDialogs.Choice("Tela inicial", "Vai para a tela inicial") { onDone(Action.Global(GlobalKind.HOME)) },
            BigDialogs.Choice("Notificações", "Abre as notificações") { onDone(Action.Global(GlobalKind.NOTIFICATIONS)) }
        )).show()
    }

    private fun chooseMatchMode(activity: Activity, query: TextQuery, onDone: (TextQuery) -> Unit) {
        BigDialogs.choices(activity, "Como encontrar o texto?", listOf(
            BigDialogs.Choice(if (query.match == MatchMode.Contains) "✓ Contém o texto" else "Contém o texto", "Acha \"Aceitar\" em \"Aceitar e continuar\"") { onDone(query.copy(match = MatchMode.Contains)) },
            BigDialogs.Choice(if (query.match == MatchMode.Exact) "✓ É exatamente" else "É exatamente", "Só o texto igual, letra por letra") { onDone(query.copy(match = MatchMode.Exact)) }
        )).show()
    }

    private fun matchLabel(query: TextQuery): String = when (query.match) {
        MatchMode.Contains -> "contém o texto"
        MatchMode.Exact -> "é exatamente"
        MatchMode.Regex -> "padrão (regex)"
    }
}
