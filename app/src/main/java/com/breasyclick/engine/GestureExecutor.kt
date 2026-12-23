package com.breasyclick.engine

import android.accessibilityservice.AccessibilityService
import com.breasyclick.model.Action
import com.breasyclick.model.GlobalKind
import com.breasyclick.service.AutomationBridge
import com.breasyclick.service.GestureResult
import com.breasyclick.util.ScreenProvider

class GestureExecutor(private val screen: ScreenProvider) {

    suspend fun execute(bridge: AutomationBridge, action: Action): GestureResult {
        val w = screen.width()
        val h = screen.height()
        return when (action) {
            is Action.TapPoint -> {
                if (!screen.isReady()) return GestureResult.Failed("métricas de tela indisponíveis")
                bridge.dispatchTap(
                    xPx = (action.xPct * w).toInt().coerceIn(0, w - 1),
                    yPx = (action.yPct * h).toInt().coerceIn(0, h - 1),
                    pressMs = action.pressMs
                )
            }

            is Action.TapNode -> {
                if (bridge.performNodeClick(action.query)) GestureResult.Success
                else GestureResult.Failed("nó não encontrado/clicável para a query")
            }

            is Action.Swipe -> {
                if (!screen.isReady()) return GestureResult.Failed("métricas de tela indisponíveis")
                bridge.dispatchSwipe(
                    x1 = (action.x1Pct * w).toInt().coerceIn(0, w - 1),
                    y1 = (action.y1Pct * h).toInt().coerceIn(0, h - 1),
                    x2 = (action.x2Pct * w).toInt().coerceIn(0, w - 1),
                    y2 = (action.y2Pct * h).toInt().coerceIn(0, h - 1),
                    durationMs = action.durationMs
                )
            }

            is Action.Global -> {
                val actionId = when (action.kind) {
                    GlobalKind.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
                    GlobalKind.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
                    GlobalKind.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                }
                if (bridge.performGlobal(actionId)) GestureResult.Success
                else GestureResult.Failed("ação global recusada pelo sistema")
            }

            // Essas ações são tratadas pelo AutomationEngine.
            is Action.Wait, is Action.WaitText, is Action.GetText, is Action.SetVariable,
            is Action.LaunchApp, is Action.HttpRequest, is Action.Notify, is Action.StartRoutine,
            Action.Stop, Action.GoToStart, is Action.GoToStep,
            Action.BreakLoop, Action.ContinueLoop,
            is Action.IfElse, is Action.Loop -> GestureResult.Success
        }
    }
}