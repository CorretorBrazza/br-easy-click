package com.breasyclick.model

import kotlinx.serialization.Serializable

/**
 * Template de nicho (white-label): tudo que define o comportamento é dado/config.
 * O motor não conhece C2S nem qualquer outro nicho — apenas executa [macros]
 * com variáveis, regras, extração e saídas configuráveis.
 */
@Serializable
data class TemplateMetadata(
    val id: String,
    val name: String,
    val niche: String = "generic",
    val version: String = "1.0.0",
    val author: String = "",
    val language: String = "pt-BR",
    val description: String = ""
)

@Serializable
data class TemplateVariable(
    val name: String,
    val defaultValue: String = "",
    val persist: Boolean = false,
    val description: String = ""
)

@Serializable
data class MonitorConfig(
    val macroId: String,
    val intervalMs: Long = 180_000L,
    val busyVar: String = "ocupado",
    val targetPackage: String = ""
)

@Serializable
data class NicheTemplate(
    val schemaVersion: Int = 3,
    val metadata: TemplateMetadata,
    /** Valores configuráveis substituídos em `${chave}` dentro das macros na aplicação. */
    val settings: Map<String, String> = emptyMap(),
    val targetPackage: String = "",
    val variables: List<TemplateVariable> = emptyList(),
    val monitor: MonitorConfig? = null,
    val macros: List<Macro> = emptyList()
)
