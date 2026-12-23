package com.breasyclick.data

import android.content.Context
import com.breasyclick.model.Action
import com.breasyclick.model.Macro
import com.breasyclick.model.MonitorConfig
import com.breasyclick.model.NicheTemplate
import com.breasyclick.model.Step
import com.breasyclick.util.MacroMigration
import com.breasyclick.util.MacroValidator
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import timber.log.Timber

/**
 * Catálogo genérico de templates de nicho. Nenhum nicho é conhecido pelo motor:
 * o preset C2S é apenas um JSON em assets/templates/c2s.json.
 */
class TemplateStore(
    private val context: Context,
    private val prefsStore: PrefsStore,
    private val macroRepository: MacroRepository,
    private val validator: (Macro) -> MacroValidator.Result
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    data class StoredTemplate(
        val id: String,
        val rawJson: String,
        val overrides: Map<String, String> = emptyMap()
    )

    data class LoadedTemplate(
        val stored: StoredTemplate,
        val template: NicheTemplate?,
        val builtIn: Boolean,
        val error: String? = null
    )

    sealed class ApplyResult {
        data class Ok(val template: NicheTemplate, val macros: List<Macro>, val monitor: MonitorConfig?) : ApplyResult()
        data class Invalid(val reason: String) : ApplyResult()
    }

    private fun builtInRaw(): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val files = runCatching { context.assets.list("templates")?.toList().orEmpty() }.getOrDefault(emptyList())
        for (name in files.sorted()) {
            if (!name.endsWith(".json")) continue
            runCatching {
                val raw = context.assets.open("templates/$name").bufferedReader().use { it.readText() }
                val id = name.removeSuffix(".json")
                out[id] = raw
            }.onFailure { Timber.w(it, "Template embutido inválido: %s", name) }
        }
        return out
    }

    private fun customStored(): List<StoredTemplate> {
        val raw = prefsStore.getRawSetting("templates_custom") ?: return emptyList()
        return runCatching { json.decodeFromString<List<StoredTemplate>>(raw) }.getOrDefault(emptyList())
    }

    private fun saveCustom(list: List<StoredTemplate>) {
        prefsStore.setRawSetting("templates_custom", json.encodeToString(list))
    }

    fun all(): List<LoadedTemplate> {
        val custom = customStored().associateBy { it.id }
        val builtIns = builtInRaw().map { (id, raw) ->
            val stored = custom[id] ?: StoredTemplate(id, raw)
            load(stored, builtIn = true)
        }
        val extras = custom.filterKeys { it !in builtInRaw() }.values.map { load(it, builtIn = false) }
        return builtIns + extras
    }

    fun get(id: String): LoadedTemplate? = all().firstOrNull { it.stored.id == id }

    fun importJson(raw: String): Result<StoredTemplate> = runCatching {
        val trimmed = raw.trim()
        check(trimmed.startsWith("{")) { "Informe um template JSON (objeto)." }
        val defaults = extractSettings(trimmed)
        val materialized = materialize(trimmed, defaults)
        val parsed = json.decodeFromString<NicheTemplate>(materialized)
        check(parsed.metadata.id.isNotBlank()) { "metadata.id é obrigatório." }
        check(parsed.metadata.name.isNotBlank()) { "metadata.name é obrigatório." }
        check(parsed.macros.isNotEmpty()) { "O template não contém rotinas." }
        val stored = StoredTemplate(id = parsed.metadata.id, rawJson = trimmed)
        val list = customStored().filterNot { it.id == stored.id } + stored
        saveCustom(list)
        stored
    }

    fun deleteCustom(id: String) = saveCustom(customStored().filterNot { it.id == id })

    fun setOverride(id: String, key: String, value: String) {
        val list = customStored().toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) {
            val builtIn = builtInRaw()[id] ?: return
            list.add(StoredTemplate(id, builtIn, mapOf(key to value)))
        } else {
            list[idx] = list[idx].copy(overrides = list[idx].overrides + (key to value))
        }
        saveCustom(list)
    }

    /** Remove placeholders e devolve um JSON autocontido (para exportar/importar). */
    fun exportResolvable(id: String): Result<String> = runCatching {
        val entry = get(id) ?: error("Template não encontrado: $id")
        materialize(entry.stored.rawJson, settingsFor(entry))
    }

    fun apply(id: String, targetPackage: String): ApplyResult {
        val entry = get(id) ?: return ApplyResult.Invalid("Template não encontrado: $id")
        val raw = entry.stored.rawJson
        val settings = settingsFor(entry)
        val resolved = runCatching { materialize(raw, settings) }
            .onFailure { return ApplyResult.Invalid("Configuração inválida: ${it.message}") }
            .getOrThrow()
        val template = runCatching { json.decodeFromString<NicheTemplate>(resolved) }
            .onFailure { return ApplyResult.Invalid("Template inválido: ${it.message}") }
            .getOrThrow()

        val pkg = targetPackage.ifBlank { template.targetPackage }
        val macros = MacroMigration.upgrade(template.macros).map { m ->
            val cleaned = m.copy(
                targetPackage = pkg.ifBlank { m.targetPackage },
                templateId = template.metadata.id,
                templateVersion = template.metadata.version,
                steps = stripBlankHttp(m.steps)
            )
            cleaned
        }
        for (m in macros) {
            when (val v = validator(m)) {
                is MacroValidator.Result.Error -> return ApplyResult.Invalid("${m.name}: ${v.reason}")
                else -> Unit
            }
            when (val saved = macroRepository.save(m)) {
                SaveResult.Ok, is SaveResult.WarnButSaved -> Unit
                is SaveResult.LimitReached ->
                    return ApplyResult.Invalid("Limite de rotinas atingido (${saved.max}).")
                is SaveResult.Invalid ->
                    return ApplyResult.Invalid("${m.name}: ${saved.reason}")
            }
        }
        // Inicializa variáveis declaradas sem sobrescrever valores já coletados.
        for (v in template.variables) {
            if (v.persist && prefsStore.getVar(v.name) == null) {
                prefsStore.setVar(v.name, v.defaultValue)
            }
        }
        val monitor = template.monitor?.copy(targetPackage = pkg.ifBlank { template.monitor.targetPackage })
        return ApplyResult.Ok(template, macros, monitor)
    }

    private fun load(stored: StoredTemplate, builtIn: Boolean): LoadedTemplate = runCatching {
        val settings = settingsFor(LoadedTemplate(stored, null, builtIn))
        val materialized = materialize(stored.rawJson, settings)
        LoadedTemplate(stored, json.decodeFromString(materialized), builtIn)
    }.getOrElse { LoadedTemplate(stored, null, builtIn, it.message) }

    private fun settingsFor(entry: LoadedTemplate): Map<String, String> {
        val defaults = extractSettings(entry.stored.rawJson)
        return defaults + entry.stored.overrides
    }

    /** Lê bloco "settings" antes da substituição de placeholders. */
    private fun extractSettings(raw: String): Map<String, String> {
        val m = Regex("\"settings\"\\s*:\\s*(\\{[^{}]*\\})").find(raw) ?: return emptyMap()
        val obj = runCatching { json.parseToJsonElement(m.groupValues[1]).jsonObject }.getOrNull() ?: return emptyMap()
        return obj.mapNotNull { (k, v) -> k to (v.jsonPrimitive.contentOrNull ?: v.toString()) }.toMap()
    }

    /** Substitui ${chave} com escape JSON, permitindo números e strings. */
    private fun materialize(raw: String, settings: Map<String, String>): String {
        var out = raw
        for ((k, v) in settings) {
            val escaped = v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "\\n")
            out = out.replace("\${$k}", escaped)
        }
        return out
    }

    /** Remove passos HTTP cuja URL ficou vazia (webhook opcional do template). */
    private fun stripBlankHttp(steps: List<Step>): List<Step> = steps.mapNotNull { step ->
        val action = step.action
        when {
            action is Action.HttpRequest -> {
                if (action.url.isBlank()) null else step.copy(
                    action = action.copy(
                        headers = action.headers.filter { (k, v) ->
                            val trimmed = v.trim()
                            trimmed.isNotEmpty() && !(k.equals("Authorization", ignoreCase = true) && trimmed.equals("Bearer", ignoreCase = true))
                        }
                    )
                )
            }
            action is Action.IfElse -> step.copy(
                action = action.copy(
                    branches = action.branches.map { b -> b.copy(steps = stripBlankHttp(b.steps)) },
                    elseSteps = stripBlankHttp(action.elseSteps)
                )
            )
            action is Action.Loop -> step.copy(action = action.copy(body = stripBlankHttp(action.body)))
            else -> step
        }
    }
}
