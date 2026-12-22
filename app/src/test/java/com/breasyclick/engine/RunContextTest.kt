package com.breasyclick.engine

import com.breasyclick.model.CompareOp
import com.breasyclick.model.Condition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunContextTest {

    @Test
    fun `interpola variaveis dentro de texto`() {
        val ctx = RunContext()
        ctx.set("posicao_atual", "2")
        ctx.set("total_ativos", "10")
        assertEquals("Posição 2 de 10", ctx.interpolate("Posição {posicao_atual} de {total_ativos}"))
    }

    @Test
    fun `persiste apenas quando pedido`() {
        val persisted = mutableMapOf<String, String>()
        val ctx = RunContext(
            readPersistent = { persisted[it] },
            writePersistent = { k, v -> if (v != null) persisted[k] = v }
        )
        ctx.set("a", "1")
        ctx.set("b", "2", persist = true)
        assertFalse(persisted.containsKey("a"))
        assertEquals("2", persisted["b"])
        assertEquals("2", ctx.get("b"))
    }

    @Test
    fun `compara variaveis e literais com operadores configuraveis`() {
        val ctx = RunContext()
        ctx.set("posicao", "2,5")
        ctx.set("total", "10")
        assertTrue(ctx.compare(Condition.Compare("posicao", CompareOp.GT, "2", leftIsVar = true, rightIsVar = false)))
        assertTrue(ctx.compare(Condition.Compare("posicao", CompareOp.LT, "total", leftIsVar = true, rightIsVar = true)))
        assertTrue(ctx.compare(Condition.Compare("posicao", CompareOp.NEQ, "anterior", leftIsVar = true, rightIsVar = false)))
        assertTrue(ctx.compare(Condition.Compare("posicao", CompareOp.REGEX, "\\d,\\d", leftIsVar = true, rightIsVar = false)))
        assertTrue(ctx.compare(Condition.Compare("vazia", CompareOp.IS_EMPTY, "", leftIsVar = true, rightIsVar = false)))
        assertFalse(ctx.compare(Condition.Compare("posicao", CompareOp.EQ, "3", leftIsVar = true, rightIsVar = false)))
    }
}
