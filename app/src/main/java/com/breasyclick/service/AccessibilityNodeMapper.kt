package com.breasyclick.service

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

object AccessibilityNodeMapper {
    /** Pure read. Does NOT recycle — caller owns `node`. */
    fun map(node: AccessibilityNodeInfo?): NodeHit? {
        node ?: return null
        val b = Rect()
        node.getBoundsInScreen(b)
        return NodeHit(
            bounds = b,
            text = node.text?.toString(),
            contentDesc = node.contentDescription?.toString(),
            viewId = node.viewIdResourceName,
            packageName = node.packageName?.toString()
        )
    }
}
