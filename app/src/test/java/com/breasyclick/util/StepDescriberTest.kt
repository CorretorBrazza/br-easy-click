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

    @Test fun `repeticao por tempo usa segundos`() {
        assertEquals("Por 30s", StepDescriber.repeatLabel(RepeatPolicy.ForDuration(30_000)))
    }

    @Test fun `repeticao por tempo usa minutos quando fecha`() {
        assertEquals("Por 5min", StepDescriber.repeatLabel(RepeatPolicy.ForDuration(5 * 60_000L)))
    }

    @Test fun `repeticao por tempo mostra minutos com decimal`() {
        assertEquals("Por 1.5min", StepDescriber.repeatLabel(RepeatPolicy.ForDuration(90_000)))
    }

    @Test fun `parar e voltar ao inicio tem descricao propria`() {
        assertEquals("Parar a rotina", StepDescriber.describeAction(Action.Stop))
        assertEquals("Voltar ao início (legado)", StepDescriber.describeAction(Action.GoToStart))
    }

    @Test fun `loop ate condicao`() {
        val loop = Action.Loop(
            mode = com.breasyclick.model.LoopMode.UNTIL,
            condition = Condition.TextAppear(TextQuery("Aceitar")),
            body = listOf(Step(action = Action.Wait(500)))
        )
        assertEquals("Repetir ATÉ aparecer \"Aceitar\" (1 ação(ões))", StepDescriber.describeAction(loop))
    }

    @Test fun `se e senao`() {
        val rule = Action.IfElse(
            branches = listOf(Branch(Condition.TextAppear(TextQuery("OK")), listOf(Step(action = Action.Stop)))),
            elseSteps = listOf(Step(action = Action.Wait(1_000))),
            waitMs = 3_000
        )
        assertEquals(
            "Se aparecer \"OK\" (até 3s) então 1 ação(ões), senão 1",
            StepDescriber.describeAction(rule)
        )
    }

    @Test fun `nome padrao acompanha o tipo da acao`() {
        assertEquals("Esperar 2s", StepDescriber.defaultName(Action.Wait(2_000)))
        assertEquals("Parar rotina", StepDescriber.defaultName(Action.Stop))
        assertEquals("Repetir até condição", StepDescriber.defaultName(Action.Loop()))
    }
}
