package com.breasyclick.data

import android.content.Context
import android.content.SharedPreferences
import com.breasyclick.model.Macro
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber

@Serializable
data class MacroEnvelope(
    val schemaVersion: Int = 1,
    val macros: List<Macro> = emptyList()
)

class PrefsStore(ctx: Context) {
    private val prefs: SharedPreferences =
        ctx.getSharedPreferences("breasyclick_macros", Context.MODE_PRIVATE)
    private val settingsPrefs: SharedPreferences =
        ctx.getSharedPreferences("breasyclick_settings", Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val key = "macros_envelope"
    private val keySelectedMacroId = "selected_macro_id"
    private val keyDebugPaid = "debug_paid"

    fun loadMacros(): List<Macro> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            json.decodeFromString<MacroEnvelope>(raw).macros
        } catch (e: Exception) {
            val backupKey = "${key}_corrupt_${System.currentTimeMillis()}"
            prefs.edit()
                .putString(backupKey, raw)
                .remove(key)
                .apply()
            Timber.e(e, "Macro JSON corrompido; backup em %s; chave limpa", backupKey)
            emptyList()
        }
    }

    fun upsertMacro(m: Macro) {
        val cur = loadMacros().toMutableList()
        val i = cur.indexOfFirst { it.id == m.id }
        if (i >= 0) cur[i] = m else cur.add(m)
        saveAll(cur)
    }

    fun deleteMacro(id: String) {
        saveAll(loadMacros().filterNot { it.id == id })
    }

    private fun saveAll(list: List<Macro>) {
        prefs.edit()
            .putString(key, json.encodeToString(MacroEnvelope.serializer(), MacroEnvelope(macros = list)))
            .apply()
    }

    fun getSelectedMacroId(): String? = settingsPrefs.getString(keySelectedMacroId, null)

    fun setSelectedMacroId(id: String?) {
        settingsPrefs.edit().putString(keySelectedMacroId, id).apply()
    }

    fun isDebugPaid(): Boolean = settingsPrefs.getBoolean(keyDebugPaid, false)

    fun setDebugPaid(enabled: Boolean) {
        settingsPrefs.edit().putBoolean(keyDebugPaid, enabled).apply()
    }
}
