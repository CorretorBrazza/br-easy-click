package com.breasyclick.data

import com.breasyclick.billing.Limits
import com.breasyclick.model.Macro
import com.breasyclick.model.Plan
import com.breasyclick.util.MacroMigration
import com.breasyclick.util.MacroValidator
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

sealed class SaveResult {
    data object Ok : SaveResult()
    data class WarnButSaved(val warning: String) : SaveResult()
    data class LimitReached(val max: Int) : SaveResult()
    data class Invalid(val reason: String) : SaveResult()
}

class MacroRepository(
    private val store: PrefsStore,
    private val planProvider: () -> Plan,
    private val validator: (Macro) -> MacroValidator.Result
) {
    fun all(): List<Macro> = store.loadMacros()
    fun get(id: String): Macro? = all().firstOrNull { it.id == id }
    fun delete(id: String) = store.deleteMacro(id)

    fun save(macro: Macro): SaveResult {
        val v = validator(macro)
        if (v is MacroValidator.Result.Error) return SaveResult.Invalid(v.reason)

        val existing = all()
        val isNew = existing.none { it.id == macro.id }
        val max = when (planProvider()) {
            Plan.FREE -> Limits.FREE_MAX_MACROS
            Plan.PRO -> Limits.PRO_MAX_MACROS
            Plan.PLUS -> Limits.PLUS_MAX_MACROS
        }
        if (isNew && existing.size >= max) return SaveResult.LimitReached(max)

        store.upsertMacro(macro)
        return if (v is MacroValidator.Result.Warn) SaveResult.WarnButSaved(v.reason) else SaveResult.Ok
    }

    private val jsonCodec = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun exportAllJson(): String = jsonCodec.encodeToString(all())

    fun importFromJson(raw: String): Int {
        val trimmed = raw.trim()
        val decoded: List<Macro> = if (trimmed.startsWith("[")) {
            jsonCodec.decodeFromString(trimmed)
        } else {
            listOf(jsonCodec.decodeFromString(trimmed))
        }
        // Aceita exportações antigas (schema 1) e converte para o modelo atual.
        val list = MacroMigration.upgrade(decoded)
        var imported = 0
        for (m in list) {
            val res = save(m)
            if (res is SaveResult.Ok || res is SaveResult.WarnButSaved) {
                imported++
            }
        }
        return imported
    }
}
