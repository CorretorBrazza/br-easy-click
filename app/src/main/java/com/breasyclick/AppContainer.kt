package com.breasyclick

import android.content.Context
import com.breasyclick.auth.AuthRepository
import com.breasyclick.auth.EntitlementStore
import com.breasyclick.auth.SessionStore
import com.breasyclick.billing.BillingManager
import com.breasyclick.billing.DailyCounter
import com.breasyclick.data.DraftStore
import com.breasyclick.data.MacroRepository
import com.breasyclick.data.PrefsStore
import com.breasyclick.data.TemplateStore
import com.breasyclick.engine.AutomationEngine
import com.breasyclick.engine.GestureExecutor
import com.breasyclick.engine.MonitorController
import com.breasyclick.model.Plan
import com.breasyclick.util.MacroValidator
import com.breasyclick.util.ScreenMetrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val sessionStore = SessionStore(appContext)
    val authRepository = AuthRepository(sessionStore)
    val entitlementStore = EntitlementStore(appContext, prefsStore, sessionStore)
    val billingManager = BillingManager(appContext)

    private val planProvider: () -> Plan = {
        val userId = sessionStore.load()?.user?.id.orEmpty()
        val localPro = prefsStore.isProActive() || billingManager.plan.value == Plan.PRO
        entitlementStore.effectivePlan(userId, localPro)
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
        scope = appScope,
        readVar = { name -> prefsStore.getVar(name) },
        writeVar = { name, value -> prefsStore.setVar(name, value) },
        routineLookup = { id -> macroRepository.get(id) },
        appLauncher = { pkg ->
            val intent = com.breasyclick.util.Apps.launchIntent(appContext.packageManager, pkg)
            if (intent != null) {
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(intent)
                true
            } else false
        },
        notifier = { title, message, importance ->
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        appContext,
                        android.Manifest.permission.POST_NOTIFICATIONS
                    ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    return@AutomationEngine
                }
                val nm = appContext.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                val channelId = if (importance == "high") "breasyclick_alert_high" else "breasyclick_alert_low"
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    val imp = if (importance == "high") android.app.NotificationManager.IMPORTANCE_HIGH else android.app.NotificationManager.IMPORTANCE_LOW
                    val ch = android.app.NotificationChannel(channelId, if (importance == "high") "Alertas BR Easy Click" else "Alertas silenciosos", imp)
                    nm.createNotificationChannel(ch)
                }
                val n = androidx.core.app.NotificationCompat.Builder(appContext, channelId)
                    .setSmallIcon(com.breasyclick.R.drawable.ic_stat_breasyclick)
                    .setContentTitle(title)
                    .setContentText(message)
                    .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(message))
                    .setPriority(if (importance == "high") androidx.core.app.NotificationCompat.PRIORITY_HIGH else androidx.core.app.NotificationCompat.PRIORITY_LOW)
                    .setAutoCancel(true)
                    .build()
                nm.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), n)
            } catch (_: Exception) { }
        }
    )

    val monitorController = MonitorController(
        engine = engine,
        prefsStore = prefsStore,
        planProvider = planProvider,
        macroLookup = { id -> macroRepository.get(id) },
        validate = { macro -> MacroValidator.validate(macro, appContext.packageManager) },
        scope = appScope,
        writeVar = { name, value -> prefsStore.setVar(name, value) }
    )

    val templateStore = TemplateStore(
        context = appContext,
        prefsStore = prefsStore,
        macroRepository = macroRepository,
        validator = { macro -> MacroValidator.validate(macro, appContext.packageManager) }
    )

    init {
        appScope.launch {
            billingManager.plan.collect { _plan.value = effectivePlan() }
        }
    }

    /** Restaura sessão/entitlement e retoma monitor ao abrir o app. */
    fun bootstrap() {
        billingManager.connect()
        appScope.launch {
            withContext(Dispatchers.IO) {
                authRepository.refreshIfNeeded()
                entitlementStore.refresh()
            }
            _plan.value = effectivePlan()
            monitorController.resumeIfConfigured()
        }
    }

    fun refreshPlan() {
        _plan.value = effectivePlan()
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
