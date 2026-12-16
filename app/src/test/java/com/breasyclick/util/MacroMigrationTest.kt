package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.Macro
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroMigrationTest {

    private val tap = Action.TapPoint(xPct = 0.3f, yPct = 0.7f)

    @Test
    fun `delay sintetico do editor antigo vira apenas uma espera`() {
        val step = Step(
            name = "Delay 2s",
            condition = Condition.Delay(2000),
            action = Action.TapPoint(xPct = 0.5f, yPct = 0.5f)
        )

        val migrated = MacroMigration.migrateSteps(listOf(step))

        assertEquals(1, migrated.size)
        val action = migrated[0].action
        assertTrue(action is Action.Wait)
        assertEquals(2000L, (action as Action.Wait).ms)
        assertEquals(Condition.None, migrated[0].condition)
    }

    @Test
    fun `delay com acao real preserva espera e acao`() {
        val step = Step(
            name = "Delay 1s",
            condition = Condition.Delay(1000),
            action = tap
        )

        val migrated = MacroMigration.migrateSteps(listOf(step))

        assertEquals(2, migrated.size)
        assertEquals(Action.Wait(1000), migrated[0].action)
        assertEquals(tap, migrated[1].action)
    }

    @Test
    fun `texto que aparece vira espera de texto mais acao`() {
        val query = TextQuery("Aceitar")
        val step = Step(
            name = "Esperar botão",
            condition = Condition.TextAppear(query),
            action = tap,
            timeoutMs = 8000
        )

        val migrated = MacroMigration.migrateSteps(listOf(step))

        assertEquals(2, migrated.size)
        val wait = migrated[0].action as Action.WaitText
        assertEquals(query, wait.query)
        assertEquals(8000L, wait.timeoutMs)
        assertFalse(wait.absent)
        assertEquals(tap, migrated[1].action)
    }

    @Test
    fun `texto que some vira espera de texto ausente`() {
        val query = TextQuery("Carregando")
        val step = Step(
            name = "Esperar sumir",
            condition = Condition.TextDisappear(query),
            action = tap
        )

        val migrated = MacroMigration.migrateSteps(listOf(step))

        val wait = migrated[0].action as Action.WaitText
        assertEquals(query, wait.query)
        assertEquals(15_000L, wait.timeoutMs)
        assertTrue(wait.absent)
    }

    @Test
    fun `passos derivados recebem ids proprios`() {
        val step = Step(
            id = "original",
            name = "Delay 1s",
            condition = Condition.Delay(1000),
            action = tap
        )

        val migrated = MacroMigration.migrateSteps(listOf(step))

        assertEquals(2, migrated.size)
        assertEquals("original", migrated[1].id)
        assertEquals(2, migrated.map { it.id }.toSet().size)
    }

    @Test
    fun `upgrade tambem migra passos dentro de regras condicionais`() {
        val inner = Step(
            name = "Regra interna",
            condition = Condition.Delay(500),
            action = tap
        )
        val rule = Step(
            name = "Regra",
            action = Action.IfElse(
                branches = listOf(
                    com.breasyclick.model.Branch(
                        condition = Condition.TextAppear(TextQuery("OK")),
                        steps = listOf(inner)
                    )
                )
            )
        )
        val macro = Macro(name = "Teste", targetPackage = "com.exemplo", steps = listOf(rule))

        val upgraded = MacroMigration.upgrade(listOf(macro))

        val ifElse = upgraded[0].steps[0].action as Action.IfElse
        val innerSteps = ifElse.branches[0].steps
        assertEquals(2, innerSteps.size)
        assertEquals(Action.Wait(500), innerSteps[0].action)
        assertEquals(tap, innerSteps[1].action)
        // Derivar passos não pode repetir id: era o que fazia editar um e mudar outro.
        assertEquals(emptyList<String>(), StepTree.duplicateIds(upgraded[0].steps))
    }
}
