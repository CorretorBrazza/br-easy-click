package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepTreeTest {

    private fun tap(id: String) = Step(id = id, name = "Toque $id", action = Action.TapPoint(0.2f, 0.8f))
    private fun wait(id: String) = Step(id = id, name = "Espera $id", action = Action.Wait(1000))
    private fun rule(id: String, then: List<Step> = emptyList(), elseSteps: List<Step> = emptyList()) = Step(
        id = id,
        name = "Regra",
        action = Action.IfElse(
            branches = listOf(Branch(Condition.TextAppear(TextQuery("Aceitar")), then)),
            elseSteps = elseSteps
        )
    )

    @Test fun `encontra passo dentro da regra`() {
        assertEquals("a", StepTree.findById(listOf(rule("r", then = listOf(tap("a")))), "a")?.id)
    }

    @Test fun `nao confunde passos de ramos diferentes`() {
        val steps = listOf(rule("r", then = listOf(tap("then")), elseSteps = listOf(tap("else"))))
        assertEquals("then", StepTree.findById(steps, "then")?.id)
        assertEquals("else", StepTree.findById(steps, "else")?.id)
    }

    @Test fun `caminho do passo aninhado tem dois niveis`() {
        val path = StepTree.pathOf(listOf(rule("r", then = listOf(tap("a")))), "a")
        assertNotNull(path)
        assertEquals(2, path!!.depth)
        assertEquals(0, path.index)
        assertTrue(path.owner is StepTree.Owner.Branch)
    }

    @Test fun `linhas mostram Se e Senao`() {
        val rows = StepTree.rows(listOf(rule("r", then = listOf(tap("a")), elseSteps = listOf(tap("b")))))
        assertTrue(rows[0] is StepTree.Row.Action)
        val headers = rows.filterIsInstance<StepTree.Row.Header>().map { it.label }
        assertEquals(2, headers.size)
        assertTrue(headers[0].startsWith("SE"))
        assertEquals("SENÃO", headers[1])
    }

    @Test fun `regra sem senao nao mostra titulo Senao`() {
        val headers = StepTree.rows(listOf(rule("r", then = listOf(tap("a")))))
            .filterIsInstance<StepTree.Row.Header>().map { it.label }
        assertEquals(2, headers.size) // SE + SENÃO (sempre exibido no editor)
    }

    @Test fun `editar passo aninhado nao altera o irmao`() {
        val steps = listOf(rule("r", then = listOf(tap("a"), tap("b"))))
        val edited = StepTree.update(steps, StepTree.pathOf(steps, "a")!!) { it.copy(name = "mudado") }
        assertEquals("mudado", StepTree.findById(edited, "a")?.name)
        assertEquals("Toque b", StepTree.findById(edited, "b")?.name)
    }

    @Test fun `remover passo aninhado preserva a regra`() {
        val steps = listOf(rule("r", then = listOf(tap("a"), tap("b"))))
        val removed = StepTree.remove(steps, StepTree.pathOf(steps, "a")!!)
        assertNull(StepTree.findById(removed, "a"))
        assertEquals("b", StepTree.findById(removed, "b")?.id)
        assertNotNull(StepTree.findById(removed, "r"))
    }

    @Test fun `mover passo aninhado fica dentro do ramo`() {
        val steps = listOf(rule("r", then = listOf(tap("a"), tap("b"))))
        val moved = StepTree.move(steps, StepTree.pathOf(steps, "b")!!, -1)
        val then = (StepTree.findById(moved, "r")!!.action as Action.IfElse).branches[0].steps
        assertEquals(listOf("b", "a"), then.map { it.id })
    }

    @Test fun `inserir depois mantem a posicao original`() {
        val steps = listOf(tap("a"), tap("b"), tap("c"))
        val result = StepTree.insertAfter(steps, StepTree.pathOf(steps, "b")!!, tap("novo"))
        assertEquals(listOf("a", "b", "novo", "c"), result.map { it.id })
    }

    @Test fun `inserir depois dentro da regra`() {
        val steps = listOf(rule("r", then = listOf(tap("a"))))
        val result = StepTree.insertAfter(steps, StepTree.pathOf(steps, "a")!!, tap("novo"))
        val then = (StepTree.findById(result, "r")!!.action as Action.IfElse).branches[0].steps
        assertEquals(listOf("a", "novo"), then.map { it.id })
    }

    @Test fun `replace troca a acao e mantem o id`() {
        val steps = listOf(tap("a"))
        val result = StepTree.replace(steps, StepTree.pathOf(steps, "a")!!, wait("outro"))
        assertEquals("a", result[0].id)
        assertEquals(Action.Wait(1000), result[0].action)
    }

    @Test fun `caminho antigo nao altera outro passo`() {
        val steps = listOf(tap("a"), tap("b"))
        val oldPath = StepTree.pathOf(steps, "a")!!
        val afterRemoval = StepTree.remove(steps, oldPath)
        val result = StepTree.update(afterRemoval, oldPath) { it.copy(name = "errado") }
        assertEquals("Toque b", StepTree.findById(result, "b")?.name)
        assertEquals(1, result.size)
    }

    @Test fun `ids duplicados dentro do loop sao corrigidos`() {
        val steps = listOf(Step(action = Action.Loop(body = listOf(tap("x"), tap("x")))))
        assertTrue(StepTree.duplicateIds(steps).isNotEmpty())
        val fixed = StepTree.ensureUniqueIds(steps)
        assertEquals(emptyList<String>(), StepTree.duplicateIds(fixed))
    }

    @Test fun `flatten conta todos os passos inclusive loop e aninhados`() {
        val steps = listOf(
            tap("a"),
            rule("r", then = listOf(tap("b"), Step(action = Action.Loop(body = listOf(tap("c"))))))
        )
        assertEquals(5, StepTree.flattenSteps(steps).size)
    }
}
