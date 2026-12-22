package com.breasyclick.engine

import com.breasyclick.model.CompareOp
import com.breasyclick.model.Condition

/**
 * Contexto de execução de uma macro (estado em memória).
 * Variáveis: runtime primeiro; persistência opcional via callbacks.
 */
class RunContext(
    private val readPersistent: (String) -> String? = { null },
    private val writePersistent: (String, String?) -> Unit = { _, _ -> }
) {
    private val vars = mutableMapOf<String, String>()

    fun get(name: String): String? = vars[name] ?: readPersistent(name)

    fun set(name: String, value: String, persist: Boolean = false) {
        vars[name] = value
        if (persist) writePersistent(name, value)
    }

    fun resolve(token: String, isVar: Boolean): String {
        if (!isVar) return interpolate(token)
        return get(token) ?: ""
    }

    /** Substitui {var} dentro de um texto. */
    fun interpolate(text: String): String {
        if (!text.contains('{')) return text
        var out = text
        val re = Regex("\\{([A-Za-z0-9_.-]+)\\}")
        out = re.replace(out) { m -> get(m.groupValues[1]) ?: "" }
        return out
    }

    fun compare(c: Condition.Compare): Boolean {
        val l = resolve(c.left, c.leftIsVar)
        val r = resolve(c.right, c.rightIsVar)
        return when (c.op) {
            CompareOp.EQ -> l == r
            CompareOp.NEQ -> l != r
            CompareOp.GT -> num(l) > num(r)
            CompareOp.LT -> num(l) < num(r)
            CompareOp.GTE -> num(l) >= num(r)
            CompareOp.LTE -> num(l) <= num(r)
            CompareOp.CONTAINS -> l.contains(r, ignoreCase = true)
            CompareOp.NOT_CONTAINS -> !l.contains(r, ignoreCase = true)
            CompareOp.REGEX -> runCatching { Regex(r).containsMatchIn(l) }.getOrDefault(false)
            CompareOp.IS_EMPTY -> l.isBlank()
            CompareOp.NOT_EMPTY -> l.isNotBlank()
        }
    }

    private fun num(s: String): Double = s.trim().replace(',', '.').toDoubleOrNull() ?: Double.NaN
}