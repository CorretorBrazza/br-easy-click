package com.breasyclick.data

import com.breasyclick.model.Action
import com.breasyclick.model.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DraftTest {

    private val tap = Step(
        id = "step-1",
        name = "Toque 1",
        action = Action.TapPoint(xPct = 0.5f, yPct = 0.5f)
    )

    @Test
    fun `sem passos nao gera macro`() {
        val draft = Draft(id = "draft-1", targetPackage = "com.exemplo")
        assertNull(draft.toMacro())
    }

    @Test
    fun `usa o pacote do rascunho`() {
        val draft = Draft(id = "draft-1", targetPackage = "com.exemplo", steps = listOf(tap))
        assertEquals("com.exemplo", draft.toMacro()?.targetPackage)
    }

    @Test
    fun `usa pacote de fallback quando o rascunho esta vazio`() {
        val draft = Draft(id = "draft-1", targetPackage = "", steps = listOf(tap))
        assertEquals("com.alvo", draft.toMacro("com.alvo")?.targetPackage)
    }

    @Test
    fun `sem pacote algum nao gera macro`() {
        val draft = Draft(id = "draft-1", targetPackage = "", steps = listOf(tap))
        assertNull(draft.toMacro())
    }

    @Test
    fun `mantem id nome e passos`() {
        val draft = Draft(
            id = "draft-1",
            name = "Minha rotina",
            targetPackage = "com.exemplo",
            steps = listOf(tap)
        )
        val macro = draft.toMacro()!!
        assertEquals("draft-1", macro.id)
        assertEquals("Minha rotina", macro.name)
        assertEquals(1, macro.steps.size)
        assertEquals(tap, macro.steps[0])
    }

    @Test
    fun `nome vazio vira rotina rapida`() {
        val draft = Draft(id = "draft-1", targetPackage = "com.exemplo", steps = listOf(tap))
        assertEquals("Rotina rápida", draft.toMacro()?.name)
    }

    @Test
    fun `leva o intervalo entre toques para a macro`() {
        val draft = Draft(
            id = "draft-1",
            targetPackage = "com.exemplo",
            intervalMs = 1200L,
            steps = listOf(tap)
        )
        assertEquals(1200L, draft.toMacro()?.intervalMs)
    }

    @Test
    fun `intervalo padrao e seguro contra cliques perdidos`() {
        val draft = Draft(id = "draft-1", targetPackage = "com.exemplo", steps = listOf(tap))
        assertEquals(700L, draft.toMacro()?.intervalMs)
    }
}
