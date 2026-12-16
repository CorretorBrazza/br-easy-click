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

    private fun tap(id: String) = Step(
        id = id,
        name = "Toque $id",
        action = Action.TapPoint(xPct = 0.2f, yPct = 0.8f)
    )

    private fun wait(id: String) = Step(
        id = id,
        name = "Espera $id",
        action = Action.Wait(1000)
    )

    private fun rule(
        id: String,
        then: List<Step> = emptyList(),
        elseSteps: List<Step> = emptyList()
    ) = Step(
        id = id,
        name = "Regra",
        action = Action.IfElse(
            branches = listOf(
                Branch(Condition.TextAppear(TextQuery("Aceitar")), then)
            ),
            elseSteps = elseSteps
        )
    )

    // ------------------------------------------------------------- leitura

    @Test
    fun `encontra passo dentro da regra`() {
        val steps = listOf(rule("r", then = listOf(tap("a"))))
        assertEquals("a", StepTree.find(steps, "a")?.id)
    }

    @Test
    fun `nao confunde passos de ramos diferentes`() {
        val steps = listOf(
            rule("r", then = listOf(tap("then")), elseSteps = listOf(tap("else")))
        )
        assertEquals("then", StepTree.find(steps, "then")?.id)
        assertEquals("else", StepTree.find(steps, "else")?.id)
    }

    @Test
    fun `caminho do passo aninhado tem dois niveis`() {
        val steps = listOf(rule("r", then = listOf(tap("a"))))
        val path = StepTree.pathOf(steps, "a")
        assertNotNull(path)
        assertEquals(2, path!!.depth)
        assertEquals(0, path.index)
        assertTrue(path.owner is StepTree.Owner.Branch)
    }

    @Test
    fun `linhas mostram Se e Senao`() {
        val steps = listOf(rule("r", then = listOf(tap("a")), elseSteps = listOf(tap("b"))))
        val rows = StepTree.rows(steps)
        assertTrue(rows[0] is StepTree.Row.Action)
        val headers = rows.filterIsInstance<StepTree.Row.Header>().map { it.label }
        assertEquals(2, headers.size)
        assertTrue(headers[0].startsWith("Se"))
        assertEquals("Senão", headers[1])
    }

    @Test
    fun `regra sem senao nao mostra titulo Senao`() {
        val steps = listOf(rule("r", then = listOf(tap("a"))))
        val headers = StepTree.rows(steps)
            .filterIsInstance<StepTree.Row.Header>()
            .map { it.label }

        assertEquals(1, headers.size)
    }

    // ------------------------------------------------------------- escrita

    @Test
    fun `editar passo aninhado nao altera o irmao`() {
        val steps = listOf(rule("r", then = listOf(tap("a"), tap("b"))))
        val path = StepTree.pathOf(steps, "a")!!
        val edited = StepTree.update(steps, path) { it.copy(name = "mudado") }

        assertEquals("mudado", StepTree.find(edited, "a")?.name)
        assertEquals("Toque b", StepTree.find(edited, "b")?.name)
        assertEquals(2, (StepTree.find(edited, "r")?.action as Action.IfElse).branches[0].steps.size)
    }

    @Test
    fun `remover passo aninhado preserva a regra`() {
        val steps = listOf(rule("r", then = listOf(tap("a"), tap("b"))))
        val path = StepTree.pathOf(steps, "a")!!
        val removed = StepTree.remove(steps, path)

        assertNull(StepTree.find(removed, "a"))
        assertEquals("b", StepTree.find(removed, "b")?.id)
        assertNotNull(StepTree.find(removed, "r"))
    }

    @Test
    fun `mover passo aninhado fica dentro do ramo`() {
        val steps = listOf(rule("r", then = listOf(tap("a"), tap("b"))))
        val path = StepTree.pathOf(steps, "b")!!
        val moved = StepTree.move(steps, path, -1)

        val then = (StepTree.find(moved, "r")!!.action as Action.IfElse).branches[0].steps
        assertEquals(listOf("b", "a"), then.map { it.id })
    }

    @Test
    fun `inserir depois mantem a posicao original`() {
        val steps = listOf(tap("a"), tap("b"), tap("c"))
        val path = StepTree.pathOf(steps, "b")!!
        val result = StepTree.insertAfter(steps, path, tap("novo"))

        assertEquals(listOf("a", "b", "novo", "c"), result.map { it.id })
    }

    @Test
    fun `inserir depois dentro da regra`() {
        val steps = listOf(rule("r", then = listOf(tap("a"))))
        val path = StepTree.pathOf(steps, "a")!!
        val result = StepTree.insertAfter(steps, path, tap("novo"))

        val then = (StepTree.find(result, "r")!!.action as Action.IfElse).branches[0].steps
        assertEquals(listOf("a", "novo"), then.map { it.id })
    }

    @Test
    fun `replace troca a acao e mantem o id`() {
        val steps = listOf(tap("a"))
        val path = StepTree.pathOf(steps, "a")!!
        val result = StepTree.replace(steps, path, wait("outro"))

        assertEquals("a", result[0].id)
        assertEquals(Action.Wait(1000), result[0].action)
    }

    // ------------------------------------------------------------- ids

    @Test
    fun `caminho antigo nao altera outro passo`() {
        val steps = listOf(tap("a"), tap("b"))
        val oldPath = StepTree.pathOf(steps, "a")!!
        val afterRemoval = StepTree.remove(steps, oldPath)

        // O caminho aponta para o índice 0, que agora é o passo "b".
        val result = StepTree.update(afterRemoval, oldPath) { it.copy(name = "errado") }

        assertEquals("Toque b", StepTree.find(result, "b")?.name)
        assertEquals(1, result.size)
    }

    @Test
    fun `caminho antigo dentro da regra nao altera o irmao`() {
        val steps = listOf(rule("r", then = listOf(tap("a"), tap("b"))))
        val oldPath = StepTree.pathOf(steps, "a")!!
        val afterRemoval = StepTree.remove(steps, oldPath)

        val result = StepTree.update(afterRemoval, oldPath) { it.copy(name = "errado") }
        val then = (StepTree.find(result, "r")!!.action as Action.IfElse).branches[0].steps

        assertEquals(listOf("b"), then.map { it.id })
        assertEquals("Toque b", then[0].name)
    }

    @Test
    fun `ids duplicados sao corrigidos preservando a primeira ocorrencia`() {
        val steps = listOf(tap("mesmo"), wait("mesmo"))
        val fixed = StepTree.ensureUniqueIds(steps)

        assertEquals("mesmo", fixed[0].id)
        assertEquals(2, fixed.map { it.id }.toSet().size)
        assertEquals(emptyList<String>(), StepTree.duplicateIds(fixed))
    }

    @Test
    fun `ids duplicados dentro da regra sao corrigidos`() {
        val steps = listOf(rule("r", then = listOf(tap("x")), elseSteps = listOf(tap("x"))))
        assertTrue(StepTree.duplicateIds(steps).isNotEmpty())

        val fixed = StepTree.ensureUniqueIds(steps)
        assertEquals(emptyList<String>(), StepTree.duplicateIds(fixed))
        // A regra + o toque do "se" + o toque do "senão".
        assertEquals(3, StepTree.flattenSteps(fixed).size)
    }

    @Test
    fun `flatten conta todos os passos inclusive aninhados`() {
        val steps = listOf(
            tap("a"),
            rule("r", then = listOf(tap("b"), rule("r2", then = listOf(tap("c")))))
        )
        assertEquals(5, StepTree.flattenSteps(steps).size)
    }
}
