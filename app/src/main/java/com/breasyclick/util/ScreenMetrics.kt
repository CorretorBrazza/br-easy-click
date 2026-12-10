package com.breasyclick.util

import android.content.Context

class ScreenMetrics(private val ctx: Context) {
    fun width(): Int = ctx.resources.displayMetrics.widthPixels
    fun height(): Int = ctx.resources.displayMetrics.heightPixels
    fun isReady(): Boolean = width() > 0 && height() > 0
}
