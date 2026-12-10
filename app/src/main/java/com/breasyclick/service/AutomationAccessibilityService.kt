package com.breasyclick.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.breasyclick.engine.ClickOutcome
import com.breasyclick.engine.TextFinder
import com.breasyclick.model.TextQuery
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import timber.log.Timber
import kotlin.coroutines.resume

class AutomationAccessibilityService : AccessibilityService(), AutomationBridge {

    @Volatile
    private var fgPkg: String? = null

    private val _wakeup = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        BridgeRegistry.register(this)
        Timber.i("AccessibilityService conectado")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        BridgeRegistry.clear()
        Timber.w("AccessibilityService onUnbind")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        BridgeRegistry.clear()
        Timber.w("AccessibilityService onDestroy")
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                fgPkg = event.packageName?.toString()
                _wakeup.tryEmit(Unit)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                _wakeup.tryEmit(Unit)
            }
        }
    }

    override fun onInterrupt() {
        Timber.w("AccessibilityService onInterrupt")
    }

    override val isReady: Boolean get() = BridgeRegistry.isConnected.value

    override fun foregroundPackage(): String? = fgPkg

    override fun wakeupFlow(): Flow<Unit> = _wakeup.asSharedFlow()

    override fun findNodes(query: TextQuery): List<NodeHit> {
        val root = rootInActiveWindow ?: return emptyList()
        return try {
            TextFinder.findAll(root, query)
        } finally {
            recycleIfNeeded(root)
        }
    }

    override suspend fun dispatchTap(xPx: Int, yPx: Int, pressMs: Long): GestureResult {
        if (AdGate.playing) return GestureResult.Failed("anúncio em exibição")
        val path = Path().apply { moveTo(xPx.toFloat(), yPx.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, pressMs.coerceAtLeast(1))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSuspend(gesture)
    }

    override suspend fun dispatchSwipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long
    ): GestureResult {
        if (AdGate.playing) return GestureResult.Failed("anúncio em exibição")
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureSuspend(gesture)
    }

    override suspend fun performNodeClick(query: TextQuery): Boolean {
        if (AdGate.playing) return false
        val root = rootInActiveWindow ?: return false
        return try {
            TextFinder.findAndClick(root, query) == ClickOutcome.Clicked
        } finally {
            recycleIfNeeded(root)
        }
    }

    override fun performGlobalAction(action: Int): Boolean {
        if (AdGate.playing) return false
        return super.performGlobalAction(action)
    }

    private suspend fun dispatchGestureSuspend(gesture: GestureDescription): GestureResult =
        suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(GestureResult.Success)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(GestureResult.Cancelled)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) {
                cont.resume(GestureResult.Failed("dispatchGesture retornou false"))
            }
        }

    private fun recycleIfNeeded(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) {
            @Suppress("DEPRECATION")
            node.recycle()
        }
    }
}
