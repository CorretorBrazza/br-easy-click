package com.breasyclick

import android.content.Context
import com.breasyclick.billing.DailyCounter
import com.breasyclick.data.DraftStore
import com.breasyclick.data.MacroRepository
import com.breasyclick.data.PrefsStore
import com.breasyclick.engine.AutomationEngine
import com.breasyclick.engine.GestureExecutor
import com.breasyclick.model.Plan
import com.breasyclick.util.MacroValidator
import com.breasyclick.util.ScreenMetrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Container simples de dependências (MVP). Substituir por DI quando crescer.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _plan = MutableStateFlow(Plan.FREE)
    val plan: StateFlow<Plan> = _plan

    val screenMetrics = ScreenMetrics(appContext)
    val prefsStore = PrefsStore(appContext)
    val dailyCounter = DailyCounter(appContext)

    private val planProvider: () -> Plan = {
        if (prefsStore.isDebugPaid() || prefsStore.isProActive()) Plan.PAID else _plan.value
    }

    val macroRepository = MacroRepository(
        store = prefsStore,
        planProvider = planProvider,
        validator = { macro -> MacroValidator.validate(macro, appContext.packageManager) }
    )
    val draftStore = DraftStore(prefsStore, macroRepository)
    val gestureExecutor = GestureExecutor(screenMetrics)
    val engine = AutomationEngine(
        counter = dailyCounter,
        planProvider = planProvider,
        validate = { macro -> MacroValidator.validate(macro, appContext.packageManager) },
        screen = screenMetrics,
        gestures = gestureExecutor,
        scope = appScope
    )

    fun setPlan(plan: Plan) {
        _plan.value = plan
    }

    fun effectivePlan(): Plan = planProvider()

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun get(context: Context): AppContainer {
            return instance ?: synchronized(this) {
                instance ?: AppContainer(context).also { instance = it }
            }
        }
    }
}
