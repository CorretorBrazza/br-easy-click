package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.RepeatPolicy
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import org.junit.Assert.assertEquals
import org.junit.Test

class StepDescriberTest {

    @Test
    fun `repeticao por tempo usa segundos`() {
        assertEquals("Por 30 s", StepDescriber.repeatLabel(RepeatPolicy.ForDuration(30_000)))
    }

    @Test
    fun `repeticao por tempo usa minutos quando fecha`() {
        assertEquals("Por 5 min", StepDescriber.repeatLabel(RepeatPolicy.ForDuration(5 * 60_000L)))
    }

    @Test
    fun `repeticao por tempo mostra minutos com decimal`() {
        assertEquals("Por 1,5 min", StepDescriber.repeatLabel(RepeatPolicy.ForDuration(90_000)))
    }

    @Test
    fun `parar e voltar ao inicio tem descricao propria`() {
        assertEquals("Parar a rotina", StepDescriber.describeAction(Action.Stop))
        assertEquals("Voltar ao início da rotina", StepDescriber.describeAction(Action.GoToStart))
    }

    @Test
    fun `regra com varias acoes e senao`() {
        val rule = Action.IfElse(
            branches = listOf(
                Branch(
                    condition = Condition.TextAppear(TextQuery("xxxx")),
                    steps = listOf(
                        Step(action = Action.TapNode(TextQuery("4"))),
                        Step(action = Action.TapNode(TextQuery("5")))
                    )
                )
            ),
            elseSteps = listOf(Step(action = Action.GoToStart)),
            waitMs = 3_000
        )

        assertEquals(
            "Se aparecer \"xxxx\" (até 3 s) → 2 ações • senão: Voltar ao início da rotina",
            StepDescriber.describeAction(rule)
        )
    }

    @Test
    fun `regra com uma acao no senão`() {
        val rule = Action.IfElse(
            branches = listOf(
                Branch(
                    condition = Condition.TextAppear(TextQuery("OK")),
                    steps = listOf(Step(action = Action.Stop))
                )
            ),
            elseSteps = listOf(Step(action = Action.Wait(1_000)))
        )

        assertEquals(
            "Se aparecer \"OK\" → Parar a rotina • senão: Esperar 1 s",
            StepDescriber.describeAction(rule)
        )
    }

    @Test
    fun `nome padrao acompanha o tipo da acao`() {
        assertEquals("Esperar 2 s", StepDescriber.defaultName(Action.Wait(2_000)))
        assertEquals("Parar a rotina", StepDescriber.defaultName(Action.Stop))
        assertEquals(
            "Se aparecer \"OK\"",
            StepDescriber.describeRuleTitle(
                Action.IfElse(
                    branches = listOf(
                        Branch(Condition.TextAppear(TextQuery("OK")), emptyList())
                    )
                )
            )
        )
    }
}
