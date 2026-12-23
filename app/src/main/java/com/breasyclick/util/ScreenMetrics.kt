package com.breasyclick.util

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager

/** Projeção mínima das métricas de tela usada pelo motor e pelos gestos. */
interface ScreenProvider {
    fun width(): Int
    fun height(): Int
    fun isReady(): Boolean
}

class ScreenMetrics(private val ctx: Context) : ScreenProvider {
    override fun width(): Int = realSize().first
    override fun height(): Int = realSize().second
    override fun isReady(): Boolean = width() > 0 && height() > 0

    private fun realSize(): Pair<Int, Int> {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }
}
