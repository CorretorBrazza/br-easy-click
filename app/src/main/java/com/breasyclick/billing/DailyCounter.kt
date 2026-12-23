package com.breasyclick.billing

import android.content.Context
import com.breasyclick.model.Plan
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Limits {
    const val FREE_MAX_MACROS = 5
    const val PRO_MAX_MACROS = 20
    const val PLUS_MAX_MACROS = 50
    const val FREE_BASE_EXECUTIONS = 5
    const val REWARD_EXECUTIONS = 5
    const val MAX_REWARDS_PER_DAY = 2
}

/** Projeção da cota diária usada pelo motor (permite testes JVM sem Android). */
interface ExecutionCounter {
    fun remainingToday(plan: Plan): Int
    fun canWatchReward(plan: Plan): Boolean
    fun canExecute(plan: Plan): Boolean
    fun tryConsume(plan: Plan): Boolean
}

class DailyCounter(ctx: Context) : ExecutionCounter {
    private val prefs = ctx.getSharedPreferences("breasyclick_daily", Context.MODE_PRIVATE)
    private val kDate = "date"
    private val kUsed = "used"
    private val kVideos = "videos"

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun ensureReset() {
        if (prefs.getString(kDate, null) != today()) {
            prefs.edit()
                .putString(kDate, today())
                .putInt(kUsed, 0)
                .putInt(kVideos, 0)
                .apply()
        }
    }

    fun executionsUsed(): Int {
        ensureReset()
        return prefs.getInt(kUsed, 0)
    }

    fun videosWatched(): Int {
        ensureReset()
        return prefs.getInt(kVideos, 0)
    }

    fun dailyCap(plan: Plan): Int = if (plan == Plan.PRO || plan == Plan.PLUS) Int.MAX_VALUE
    else Limits.FREE_BASE_EXECUTIONS + videosWatched() * Limits.REWARD_EXECUTIONS

    override fun remainingToday(plan: Plan): Int = (dailyCap(plan) - executionsUsed()).coerceAtLeast(0)

    override fun canExecute(plan: Plan): Boolean = remainingToday(plan) > 0

    /** Consome 1 execução. Chamar apenas quando a execução realmente vai iniciar. */
    override fun tryConsume(plan: Plan): Boolean {
        if (!canExecute(plan)) return false
        prefs.edit().putInt(kUsed, executionsUsed() + 1).apply()
        return true
    }

    override fun canWatchReward(plan: Plan): Boolean =
        plan == Plan.FREE && videosWatched() < Limits.MAX_REWARDS_PER_DAY

    /** Chamar somente após recompensa confirmada (MVP: onUserEarnedReward client-side). */
    fun grantReward(): Boolean {
        if (!canWatchReward(Plan.FREE)) return false
        prefs.edit().putInt(kVideos, videosWatched() + 1).apply()
        return true
    }
}
