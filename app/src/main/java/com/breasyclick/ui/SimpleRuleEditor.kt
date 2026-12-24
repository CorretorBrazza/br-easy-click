package com.breasyclick.ui

import android.app.Activity
import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.GlobalKind
import com.breasyclick.model.Step
import com.breasyclick.util.StepDescriber

/**
 * Fluxo de 3 passos para montar uma regra simples ("clique aqui, se aparece
 * isso, clique; senão volte") com botões grandes e texto direto (público 50+).
 *
 * Nenhum ponto é inventado: todos vêm da captura real feita pelo OverlayService
 * e entregues por [Host.requestTapCapture]. A regra gerada é um [Action.IfElse]
 * normal, executado pelo mesmo motor das demais rotinas.
 */
object SimpleRuleEditor {

    /** Espera para o aplicativo responder ao primeiro clique antes do "senão". */
    private const val WAIT_FOR_TEXT_MS = 5_000L

    interface Host {
        /** Abre o app alvo e devolve os pontos reais marcados na tela. */
        fun requestTapCapture(onTaps: (List<Action.TapPoint>) -> Unit)

        /** Adiciona o primeiro clique e a regra pronta ao rascunho da rotina. */
        fun applySimpleRule(
            firstTap: Action.TapPoint,
            text: String,
            rule: Action.IfElse,
            restart: Boolean
        )
    }

    fun start(activity: Activity, host: Host) {
        BigDialogs.confirm(
            activity,
            "Regra simples · passo 1 de 3",
            "Primeiro, marque ONDE a rotina deve clicar.\n\n" +
                "O aplicativo escolhido vai abrir e você toca no lugar certo.",
            "Marcar o 1º clique"
        ) {
            host.requestTapCapture { taps ->
                val first = taps.firstOrNull()
                if (first == null) {
                    BigDialogs.toast(activity, "Nenhum clique marcado. Tente novamente.")
                    return@requestTapCapture
                }
                askText(activity, host, first)
            }
        }.show()
    }

    private fun askText(activity: Activity, host: Host, first: Action.TapPoint) {
        BigDialogs.promptText(
            activity,
            "Regra simples · passo 2 de 3",
            "Se aparecer qual texto? Ex.: Aceitar"
        ) { text ->
            BigDialogs.confirm(
                activity,
                "Clique quando o texto aparecer",
                "Se aparecer \"$text\", aonde a rotina deve clicar?\n\n" +
                    "Vamos abrir o aplicativo para você marcar esse ponto.",
                "Marcar o clique do \"se\""
            ) {
                host.requestTapCapture { taps ->
                    val thenTap = taps.firstOrNull()
                    if (thenTap == null) {
                        BigDialogs.toast(activity, "Nenhum clique marcado. Tente novamente.")
                        return@requestTapCapture
                    }
                    askElse(activity, host, first, text, thenTap)
                }
            }.show()
        }.show()
    }

    private fun askElse(
        activity: Activity,
        host: Host,
        first: Action.TapPoint,
        text: String,
        thenTap: Action.TapPoint
    ) {
        val finish = { elseSteps: List<Step>, restart: Boolean ->
            val rule = Action.IfElse(
                waitMs = WAIT_FOR_TEXT_MS,
                branches = listOf(
                    Branch(
                        condition = Condition.TextAppear(StepDescriber.query(text)),
                        steps = listOf(
                            Step(name = "Clique se apareceu \"$text\"", action = thenTap)
                        )
                    )
                ),
                elseSteps = elseSteps
            )
            host.applySimpleRule(first, text, rule, restart)
            BigDialogs.toast(activity, "Regra pronta! Agora toque em Salvar rotina.")
        }

        BigDialogs.choices(
            activity,
            "Regra simples · passo 3 de 3",
            listOf(
                BigDialogs.Choice(
                    "Voltar ao começo",
                    "Se \"$text\" não aparecer, recomeça desde o 1º clique"
                ) {
                    finish(
                        listOf(Step(name = "Voltar ao começo", action = Action.GoToStart)),
                        true
                    )
                },
                BigDialogs.Choice(
                    "Apertar Voltar do celular",
                    "Se \"$text\" não aparecer, volta uma tela"
                ) {
                    finish(
                        listOf(
                            Step(name = "Apertar Voltar", action = Action.Global(GlobalKind.BACK))
                        ),
                        false
                    )
                },
                BigDialogs.Choice(
                    "Clicar em outro ponto",
                    "Se \"$text\" não aparecer, marca outro lugar para clicar"
                ) {
                    host.requestTapCapture { taps ->
                        val points = taps.mapNotNull { it as? Action.TapPoint }
                        if (points.isEmpty()) {
                            BigDialogs.toast(activity, "Nenhum clique marcado. Tente novamente.")
                            return@requestTapCapture
                        }
                        finish(
                            points.map { Step(name = "Clique do senão", action = it) },
                            false
                        )
                    }
                },
                BigDialogs.Choice(
                    "Parar a rotina",
                    "Se \"$text\" não aparecer, encerra tudo"
                ) {
                    finish(
                        listOf(Step(name = "Parar a rotina", action = Action.Stop)),
                        false
                    )
                },
                BigDialogs.Choice("Não fazer nada", "Só espera o texto aparecer") {
                    finish(emptyList(), false)
                }
            )
        ).show()
    }
}
