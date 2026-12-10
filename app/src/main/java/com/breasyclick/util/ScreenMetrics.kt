package com.breasyclick.util

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager

class ScreenMetrics(private val ctx: Context) {
    fun width(): Int = realSize().first
    fun height(): Int = realSize().second
    fun isReady(): Boolean = width() > 0 && height() > 0

    private fun realSize(): Pair<Int, Int> {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }
}
