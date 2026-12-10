package com.breasyclick.service

import android.graphics.Rect
import com.breasyclick.model.TextQuery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class NodeHit(
    val bounds: Rect,
    val text: String?,
    val contentDesc: String?,
    val viewId: String?,
    val packageName: String?
)

sealed class GestureResult {
    data object Success : GestureResult()
    data object Cancelled : GestureResult()
    data class Failed(val reason: String) : GestureResult()
}

interface AutomationBridge {
    val isReady: Boolean

    /** Pacote da janela em primeiro plano (cache do último TYPE_WINDOW_STATE_CHANGED). */
    fun foregroundPackage(): String?

    /** Busca nós por TextQuery. NÃO retorna AccessibilityNodeInfo. */
    fun findNodes(query: TextQuery): List<NodeHit>

    /** Captura textos visíveis na janela ativa (excluindo o próprio app). */
    fun captureScreenTexts(): List<String>

    /** Gestos são assíncronos no Android; API deve ser suspend. */
    suspend fun dispatchTap(xPx: Int, yPx: Int, pressMs: Long): GestureResult
    suspend fun dispatchSwipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): GestureResult

    /** Re-resolve a query no momento da ação e tenta ACTION_CLICK no nó/ancestral clicável. */
    suspend fun performNodeClick(query: TextQuery): Boolean

    /** Ação global do sistema (BACK/HOME/NOTIFICATIONS). */
    fun performGlobal(action: Int): Boolean

    /** Emitido em TYPE_WINDOW_STATE_CHANGED e TYPE_WINDOW_CONTENT_CHANGED. */
    fun wakeupFlow(): Flow<Unit>
}

object BridgeRegistry {
    @Volatile
    var current: AutomationBridge? = null
        private set

    private val _connected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _connected

    fun register(b: AutomationBridge) {
        current = b
        _connected.value = true
    }

    fun clear() {
        current = null
        _connected.value = false
    }
}

/** Gate global: bloqueia gestos enquanto anúncio recompensado estiver em exibição. */
object AdGate {
    @Volatile
    var playing: Boolean = false
}
