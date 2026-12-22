package com.breasyclick.data

import com.breasyclick.model.NicheTemplate
import com.breasyclick.util.MacroFeatures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Valida que o preset C2S é pura configuração (white-label), não código. */
class TemplateConfigTest {

    @Test
    fun `preset c2s e um template valido e configuravel`() {
        val file = listOf(
            File("src/main/assets/templates/c2s.json"),
            File("app/src/main/assets/templates/c2s.json")
        ).first { it.exists() }
        val raw = file.readText(Charsets.UTF_8)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        val settingsMatch = Regex("\"settings\"\\s*:\\s*(\\{[^{}]*\\})").find(raw)!!
        val settings = json.parseToJsonElement(settingsMatch.groupValues[1]).jsonObject
            .mapNotNull { (k, v) -> k to (v.jsonPrimitive.contentOrNull ?: v.toString()) }.toMap()

        var resolved = raw
        for ((k, v) in settings) {
            val escaped = v.replace("\\", "\\\\").replace("\"", "\\\"")
            resolved = resolved.replace("\${$k}", escaped)
        }
        val template = json.decodeFromString<NicheTemplate>(resolved)

        assertEquals("c2s", template.metadata.niche)
        assertEquals("c2s_fila", template.metadata.id)
        assertEquals(180_000L, template.monitor?.intervalMs)
        assertTrue(template.macros.isNotEmpty())
        assertTrue(template.macros.all { MacroFeatures.usesPlus(it) })
        assertEquals("3", template.settings["leads_limite"])
        assertTrue(raw.contains("\${leads_limite}"))
        assertTrue(raw.contains("\${webhook_token}"))

        val regex = Regex(template.settings.getValue("texto_regex"))
        val m = regex.find("Fila atual: 12 de 40")
        assertEquals("12", m?.groupValues?.get(1))
        assertEquals("40", m?.groupValues?.get(2))
        val upper = regex.find("12 DE 40")
        assertEquals("12", upper?.groupValues?.get(1))
    }
}
