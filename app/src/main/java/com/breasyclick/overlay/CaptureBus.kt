package com.breasyclick.overlay

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class CapturedPoint(
    val xPct: Float,
    val yPct: Float,
    val packageName: String? = null
)

object CaptureBus {
    private val _capture = MutableStateFlow<CapturedPoint?>(null)
    val capture: StateFlow<CapturedPoint?> = _capture

    fun publish(point: CapturedPoint) {
        _capture.value = point
    }

    fun consume() {
        _capture.value = null
    }
}
