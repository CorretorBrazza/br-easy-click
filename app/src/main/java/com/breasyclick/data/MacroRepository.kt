package com.breasyclick.data

import com.breasyclick.billing.Limits
import com.breasyclick.model.Macro
import com.breasyclick.model.Plan
import com.breasyclick.util.MacroValidator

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
        val max = if (planProvider() == Plan.PAID) Limits.PAID_MAX_MACROS else Limits.FREE_MAX_MACROS
        if (isNew && existing.size >= max) return SaveResult.LimitReached(max)

        store.upsertMacro(macro)
        return if (v is MacroValidator.Result.Warn) SaveResult.WarnButSaved(v.reason) else SaveResult.Ok
    }
}
