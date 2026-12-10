package com.breasyclick.engine

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.breasyclick.model.Field
import com.breasyclick.model.MatchMode
import com.breasyclick.model.TextQuery
import com.breasyclick.service.AccessibilityNodeMapper
import com.breasyclick.service.NodeHit

enum class ClickOutcome { Clicked, NotClickable, NotFound }

object TextFinder {

    /**
     * Traversal de leitura. NÃO recicla `root` (chamador é dono).
     * Recicla apenas os filhos obtidos via getChild().
     */
    fun findAll(root: AccessibilityNodeInfo?, q: TextQuery): List<NodeHit> {
        if (root == null) return emptyList()
        val out = mutableListOf<NodeHit>()
        walk(root, q, out)
        return out
    }

    private fun walk(node: AccessibilityNodeInfo, q: TextQuery, out: MutableList<NodeHit>) {
        if (matches(node, q)) {
            AccessibilityNodeMapper.map(node)?.let(out::add)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                walk(child, q, out)
            } finally {
                recycleIfNeeded(child)
            }
        }
    }

    /**
     * Traversal único que localiza + clica. NÃO recicla `root`.
     * Recicla filhos de getChild() e ancestrais obtidos via .parent.
     */
    fun findAndClick(root: AccessibilityNodeInfo?, q: TextQuery): ClickOutcome {
        root ?: return ClickOutcome.NotFound
        return findAndClickRec(root, q) ?: ClickOutcome.NotFound
    }

    private fun findAndClickRec(node: AccessibilityNodeInfo, q: TextQuery): ClickOutcome? {
        if (matches(node, q)) {
            return if (clickSelfOrAncestor(node)) ClickOutcome.Clicked else ClickOutcome.NotClickable
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                val result = findAndClickRec(child, q)
                if (result != null) return result
            } finally {
                recycleIfNeeded(child)
            }
        }
        return null
    }

    private fun clickSelfOrAncestor(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        while (parent != null) {
            val clicked = parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val next = parent.parent
            recycleIfNeeded(parent)
            if (clicked) return true
            parent = next
        }
        return false
    }

    private fun matches(node: AccessibilityNodeInfo, q: TextQuery): Boolean {
        val fields = when (q.field) {
            Field.Text -> listOf(node.text?.toString())
            Field.ContentDesc -> listOf(node.contentDescription?.toString())
            Field.ViewId -> listOf(node.viewIdResourceName)
            Field.Any -> listOf(
                node.text?.toString(),
                node.contentDescription?.toString(),
                node.viewIdResourceName
            )
        }
        return fields.any { it != null && strMatch(it, q.value, q.match, q.ignoreCase) }
    }

    private fun strMatch(s: String, p: String, m: MatchMode, ic: Boolean): Boolean = when (m) {
        MatchMode.Contains -> s.contains(p, ignoreCase = ic)
        MatchMode.Exact -> s.equals(p, ignoreCase = ic)
        MatchMode.Regex -> runCatching {
            Regex(p, if (ic) setOf(RegexOption.IGNORE_CASE) else emptySet()).containsMatchIn(s)
        }.getOrDefault(false)
    }

    private fun recycleIfNeeded(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) {
            @Suppress("DEPRECATION")
            node.recycle()
        }
    }
}
