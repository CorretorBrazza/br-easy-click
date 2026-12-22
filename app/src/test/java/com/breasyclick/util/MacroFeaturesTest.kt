package com.breasyclick.util

import com.breasyclick.model.Action
import com.breasyclick.model.Branch
import com.breasyclick.model.Condition
import com.breasyclick.model.Macro
import com.breasyclick.model.Step
import com.breasyclick.model.TextQuery
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroFeaturesTest {

    @Test
    fun `macro basica nao exige plus`() {
        val macro = Macro(
            name = "Básica",
            targetPackage = "com.example",
            steps = listOf(
                Step(action = Action.TapNode(TextQuery("OK"))),
                Step(action = Action.Wait(1_000))
            )
        )
        assertFalse(MacroFeatures.usesPlus(macro))
    }

    @Test
    fun `leitura com regex exige plus`() {
        val macro = Macro(
            name = "Leitura",
            targetPackage = "com.example",
            steps = listOf(Step(action = Action.GetText(regex = "(\\d+)", saveTo = listOf("posicao"))))
        )
        assertTrue(MacroFeatures.usesPlus(macro))
    }

    @Test
    fun `comparacao dentro de regra aninhada exige plus`() {
        val macro = Macro(
            name = "Decisão",
            targetPackage = "com.example",
            steps = listOf(
                Step(
                    action = Action.IfElse(
                        branches = listOf(
                            Branch(
                                condition = Condition.Compare("posicao", com.breasyclick.model.CompareOp.NEQ, "anterior"),
                                steps = listOf(Step(action = Action.Notify("Mudou")))
                            )
                        )
                    )
                )
            )
        )
        assertTrue(MacroFeatures.usesPlus(macro))
    }
}
