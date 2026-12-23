package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Condition
import com.breasyclick.model.LoopMode
import com.breasyclick.model.Macro
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroFeaturesTest {

    @Test fun `loop com comparacao exige plus`() {
        val macro = Macro(
            name = "Teste", targetPackage = "com.exemplo",
            steps = listOf(Step(action = Action.Loop(
                mode = LoopMode.UNTIL,
                condition = Condition.Compare("x", right = "1"),
                body = listOf(Step(action = Action.Wait(100)))
            )))
        )
        assertTrue(MacroFeatures.usesPlus(macro))
    }

    @Test fun `loop sem recursos plus nao exige plus`() {
        val macro = Macro(
            name = "Teste", targetPackage = "com.exemplo",
            steps = listOf(Step(action = Action.Loop(
                mode = LoopMode.UNTIL,
                condition = Condition.TextAppear(TextQuery("Aceitar")),
                body = listOf(Step(action = Action.Wait(100)))
            )))
        )
        assertEquals(false, MacroFeatures.usesPlus(macro))
    }
}
