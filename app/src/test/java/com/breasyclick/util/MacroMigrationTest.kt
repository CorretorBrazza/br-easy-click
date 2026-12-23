package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.Macro
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroMigrationTest {

    private val tap = Action.TapPoint(xPct = 0.3f, yPct = 0.7f)

    @Test fun `delay sintetico do editor antigo vira apenas uma espera`() {
        val step = Step(name = "Delay 2s", condition = Condition.Delay(2000), action = Action.TapPoint(0.5f, 0.5f))
        val migrated = MacroMigration.migrateSteps(listOf(step))
        assertEquals(1, migrated.size)
        assertEquals(Action.Wait(2000), migrated[0].action)
        assertEquals(Condition.None, migrated[0].condition)
    }

    @Test fun `delay com acao real preserva espera e acao`() {
        val migrated = MacroMigration.migrateSteps(listOf(Step(condition = Condition.Delay(1000), action = tap)))
        assertEquals(2, migrated.size)
        assertEquals(Action.Wait(1000), migrated[0].action)
        assertEquals(tap, migrated[1].action)
    }

    @Test fun `texto que aparece vira espera de texto mais acao`() {
        val query = TextQuery("Aceitar")
        val migrated = MacroMigration.migrateSteps(listOf(Step(condition = Condition.TextAppear(query), action = tap, timeoutMs = 8000)))
        assertEquals(2, migrated.size)
        val wait = migrated[0].action as Action.WaitText
        assertEquals(query, wait.query)
        assertEquals(8000L, wait.timeoutMs)
        assertTrue(!wait.absent)
        assertEquals(tap, migrated[1].action)
    }

    @Test fun `passos derivados recebem ids proprios`() {
        val migrated = MacroMigration.migrateSteps(listOf(Step(id = "original", condition = Condition.Delay(1000), action = tap)))
        assertEquals(2, migrated.size)
        assertEquals("original", migrated[1].id)
        assertEquals(2, migrated.map { it.id }.toSet().size)
    }

    @Test fun `upgrade migra dentro de regras e loops`() {
        val inner = Step(condition = Condition.Delay(500), action = tap)
        val rule = Step(action = Action.IfElse(branches = listOf(com.breasyclick.model.Branch(Condition.TextAppear(TextQuery("OK")), listOf(inner)))))
        val loop = Step(action = Action.Loop(body = listOf(inner.copy())))
        val macro = Macro(name = "Teste", targetPackage = "com.exemplo", steps = listOf(rule, loop))
        val upgraded = MacroMigration.upgrade(listOf(macro))
        assertEquals(emptyList<String>(), StepTree.duplicateIds(upgraded[0].steps))
        val ifElse = upgraded[0].steps[0].action as Action.IfElse
        assertEquals(2, ifElse.branches[0].steps.size)
        val migratedLoop = upgraded[0].steps[1].action as Action.Loop
        assertEquals(2, migratedLoop.body.size)
    }
}
