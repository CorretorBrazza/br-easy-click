package com.breasyclick.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.breasyclick.data.LogStore
import com.breasyclick.engine.ClickOutcome
import com.breasyclick.engine.TextFinder
import com.breasyclick.model.TextQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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
        seedForegroundPackage()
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
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                event.packageName?.toString()?.let { fgPkg = it }
                seedForegroundPackage()
                _wakeup.tryEmit(Unit)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                seedForegroundPackage()
                _wakeup.tryEmit(Unit)
            }
        }
    }

    override fun onInterrupt() {
        Timber.w("AccessibilityService onInterrupt")
    }

    override val isReady: Boolean get() = BridgeRegistry.isConnected.value

    /**
     * Consulta a janela ativa de verdade. O cache de eventos pode ficar preso
     * no próprio BR Easy Click (painel/diálogo) e derrubar a rotina por engano.
     */
    override fun foregroundPackage(): String? {
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString()
        if (root != null) recycleIfNeeded(root)
        if (!pkg.isNullOrBlank()) {
            fgPkg = pkg
            return pkg
        }
        return fgPkg
    }

    override fun wakeupFlow(): Flow<Unit> = _wakeup.asSharedFlow()

    override fun findNodes(query: TextQuery): List<NodeHit> {
        val root = rootInActiveWindow ?: return emptyList()
        return try {
            TextFinder.findAll(root, query)
        } finally {
            recycleIfNeeded(root)
        }
    }

    override fun captureScreenTexts(): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        return try {
            if (root.packageName?.toString() == packageName) return emptyList()
            val out = LinkedHashSet<String>()
            queue.add(root)
            while (queue.isNotEmpty() && out.size < 60) {
                val node = queue.removeFirst()
                try {
                    node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
                    node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
                    for (i in 0 until node.childCount) {
                        node.getChild(i)?.let { queue.add(it) }
                    }
                } finally {
                    if (node !== root) recycleIfNeeded(node)
                }
            }
            out.toList()
        } finally {
            while (queue.isNotEmpty()) {
                val leftover = queue.removeFirst()
                if (leftover !== root) recycleIfNeeded(leftover)
            }
            recycleIfNeeded(root)
        }
    }

        override suspend fun dispatchTap(xPx: Int, yPx: Int, pressMs: Long): GestureResult {
        if (AdGate.playing) return GestureResult.Failed("anuncio em exibicao")
        val (x, y) = clampToScreen(xPx, yPx)
        // Pequeno deslocamento (+1px) para garantir path valido em devices Samsung/Android.
        val path = Path().apply {
            moveTo(x.toFloat(), y.toFloat())
            lineTo((x + 1).coerceAtMost((screenWidth() - 1).coerceAtLeast(0)).toFloat(), y.toFloat())
        }
        val press = pressMs.coerceIn(50L, 1_500L)
        val stroke = GestureDescription.StrokeDescription(path, 0, press)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        Timber.d("dispatchTap x=%d y=%d pressMs=%d", x, y, press)
        val result = dispatchGestureSuspend(gesture)
        LogStore.d("Gesto", "Toque em ($x, $y), ${press}ms → $result")
        return result
    }
    override suspend fun dispatchSwipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long
    ): GestureResult {
        if (AdGate.playing) return GestureResult.Failed("anuncio em exibicao")
        val (sx, sy) = clampToScreen(x1, y1)
        val (ex, ey) = clampToScreen(x2, y2)
        val path = Path().apply {
            moveTo(sx.toFloat(), sy.toFloat())
            lineTo(ex.toFloat(), ey.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(50))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        Timber.d("dispatchSwipe (%d,%d)->(%d,%d) dur=%d", sx, sy, ex, ey, durationMs)
        val result = dispatchGestureSuspend(gesture)
        LogStore.d("Gesto", "Deslize ($sx, $sy)→($ex, $ey), ${durationMs}ms → $result")
        return result
    }
    override suspend fun performNodeClick(query: TextQuery): Boolean {
        if (AdGate.playing) return false
        val root = rootInActiveWindow ?: return false
        return try {
            if (TextFinder.findAndClick(root, query) == ClickOutcome.Clicked) {
                LogStore.d("Gesto", "Clique por texto: \"${query.value}\"")
                return true
            }
            // Muitos apps expõem o texto num nó sem ACTION_CLICK. Toque no
            // centro do nó (coordenadas de tela) resolve esses casos.
            val hit = TextFinder.findAll(root, query).firstOrNull { !it.bounds.isEmpty }
                ?: return false
            val result = dispatchTap(hit.bounds.centerX(), hit.bounds.centerY(), 60)
            LogStore.d("Gesto", "Clique por coordenadas: \"${query.value}\" → $result")
            result is GestureResult.Success
        } finally {
            recycleIfNeeded(root)
        }
    }

    override fun performGlobal(action: Int): Boolean {
        if (AdGate.playing) return false
        return performGlobalAction(action)
    }

    /**
     * `dispatchGesture` é mais confiável quando chamado na thread principal.
     * O callback também volta nela, então a coroutine é retomada sem travar nada.
     */
    private suspend fun dispatchGestureSuspend(gesture: GestureDescription): GestureResult =
        withContext(Dispatchers.Main.immediate) {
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
        }

    private fun seedForegroundPackage(): String? {
        val root = rootInActiveWindow ?: return fgPkg
        return try {
            val pkg = root.packageName?.toString()
            if (!pkg.isNullOrBlank()) fgPkg = pkg
            pkg
        } finally {
            recycleIfNeeded(root)
        }
    }

    private fun screenWidth(): Int = realScreenSize().first

    private fun screenHeight(): Int = realScreenSize().second

    private fun realScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun clampToScreen(xPx: Int, yPx: Int): Pair<Int, Int> {
        val maxX = (screenWidth() - 1).coerceAtLeast(0)
        val maxY = (screenHeight() - 1).coerceAtLeast(0)
        return xPx.coerceIn(0, maxX) to yPx.coerceIn(0, maxY)
    }

    private fun recycleIfNeeded(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) {
            @Suppress("DEPRECATION")
            node.recycle()
        }
    }
}
