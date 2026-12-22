package com.breasyclick.data

import android.content.Context
import android.content.SharedPreferences
import com.breasyclick.BuildConfig
import com.breasyclick.model.Macro
import com.breasyclick.util.MacroMigration
import com.breasyclick.util.StepTree
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber

@Serializable
data class MacroEnvelope(
    val schemaVersion: Int = MacroMigration.CURRENT_SCHEMA,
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
    private val keyDebugPlus = "debug_plus"
    private val keyDraft = "draft_macro"

    fun loadMacros(): List<Macro> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val envelope = json.decodeFromString<MacroEnvelope>(raw)
            val needsUpgrade = envelope.schemaVersion < MacroMigration.CURRENT_SCHEMA
            val base = if (needsUpgrade) MacroMigration.upgrade(envelope.macros) else envelope.macros
            // Reparo defensivo: macros antigas já foram gravadas com ids repetidos
            // (o migrador criava dois passos com o mesmo id, e editar um mexia no outro).
            val repaired = base.map { macro ->
                if (StepTree.duplicateIds(macro.steps).isEmpty()) {
                    macro
                } else {
                    macro.copy(steps = StepTree.ensureUniqueIds(macro.steps))
                }
            }
            if (needsUpgrade || repaired != base) {
                saveAll(repaired)
                Timber.i("Macros migradas/reparadas para schema %d", MacroMigration.CURRENT_SCHEMA)
            }
            repaired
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

    /** Rascunho da rotina em edição; sobrevive a recriação de Activity. */
    fun loadDraft(): DraftSnapshot? {
        val raw = prefs.getString(keyDraft, null) ?: return null
        return try {
            val snapshot = json.decodeFromString<DraftSnapshot>(raw)
            val steps = StepTree.ensureUniqueIds(snapshot.steps)
            if (steps != snapshot.steps) {
                snapshot.copy(steps = steps).also { saveDraft(it) }
            } else {
                snapshot
            }
        } catch (e: Exception) {
            Timber.e(e, "Rascunho corrompido; descartando")
            prefs.edit().remove(keyDraft).apply()
            null
        }
    }

    fun saveDraft(draft: DraftSnapshot?) {
        val editor = prefs.edit()
        if (draft == null) {
            editor.remove(keyDraft)
        } else {
            editor.putString(keyDraft, json.encodeToString(DraftSnapshot.serializer(), draft))
        }
        editor.apply()
    }

    fun isDebugPaid(): Boolean = BuildConfig.DEBUG && settingsPrefs.getBoolean(keyDebugPaid, false)

    fun setDebugPaid(enabled: Boolean) {
        if (!BuildConfig.DEBUG) return
        settingsPrefs.edit().putBoolean(keyDebugPaid, enabled).apply()
    }

    fun isDebugPlus(): Boolean = BuildConfig.DEBUG && settingsPrefs.getBoolean(keyDebugPlus, false)

    fun setDebugPlus(enabled: Boolean) {
        if (!BuildConfig.DEBUG) return
        settingsPrefs.edit().putBoolean(keyDebugPlus, enabled).apply()
    }

    fun isLifetimePro(): Boolean = settingsPrefs.getBoolean("is_lifetime_pro", false)

    fun setLifetimePro(enabled: Boolean) {
        settingsPrefs.edit().putBoolean("is_lifetime_pro", enabled).apply()
    }

    fun proExpiryDate(): Long = settingsPrefs.getLong("pro_expiry_date", 0L)

    fun saveProExpiryDate(millis: Long) {
        settingsPrefs.edit().putLong("pro_expiry_date", millis).apply()
    }

    fun isProActive(): Boolean = isLifetimePro() || proExpiryDate() > System.currentTimeMillis()

    fun activateProCode(code: String): Pair<Boolean, String> {
        // Códigos promocionais existem apenas em builds de desenvolvimento.
        if (!BuildConfig.DEBUG) return false to "Código inválido!"
        val codeUpper = code.uppercase().trim()
        if (codeUpper == "PRO-VITALICIO-CC") {
            setLifetimePro(true)
            return true to "Versão PRO Vitalícia ativada!"
        }
        if (codeUpper.startsWith("CC-") && codeUpper.length == 9) {
            val datePart = codeUpper.substring(3)
            val day = datePart.substring(0, 2).toIntOrNull()
            val month = datePart.substring(2, 4).toIntOrNull()
            val year = datePart.substring(4, 6).toIntOrNull()?.let { 2000 + it }
            if (day != null && month != null && year != null && month in 1..12 && day in 1..31) {
                val cal = java.util.Calendar.getInstance().apply {
                    set(year, month - 1, day, 23, 59, 59)
                }
                return if (cal.timeInMillis > System.currentTimeMillis()) {
                    saveProExpiryDate(cal.timeInMillis)
                    true to "Ativado até %02d/%02d/%04d".format(day, month, year)
                } else {
                    false to "Este código já expirou!"
                }
            }
        }
        return false to "Código inválido!"
    }

    // --- Variáveis (Plus / white-label) ---

    fun getVar(name: String): String? = settingsPrefs.getString("var_$name", null)

    fun setVar(name: String, value: String?) {
        val e = settingsPrefs.edit()
        if (value == null) e.remove("var_$name") else e.putString("var_$name", value)
        e.apply()
    }

    fun getAllVars(prefix: String = "var_"): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for ((k, v) in settingsPrefs.all) {
            if (k.startsWith(prefix) && v is String) out[k.removePrefix(prefix)] = v
        }
        return out
    }

    /** Configurações aditivas genéricas (ex.: monitor ativo, templates importados). */
    fun getRawSetting(key: String): String? = settingsPrefs.getString("raw_$key", null)

    fun setRawSetting(key: String, value: String?) {
        val e = settingsPrefs.edit()
        if (value == null) e.remove("raw_$key") else e.putString("raw_$key", value)
        e.apply()
    }
}