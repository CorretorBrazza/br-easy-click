package com.breasyclick.data

import java.util.concurrent.ConcurrentLinkedDeque

data class LogEntry(
    val ts: Long = System.currentTimeMillis(),
    val level: Char,
    val tag: String,
    val msg: String
)

object LogStore {
    private const val CAP = 500
    private val ring = ConcurrentLinkedDeque<LogEntry>()

    fun add(level: Char, tag: String, msg: String) {
        ring.addLast(LogEntry(level = level, tag = tag, msg = msg))
        while (ring.size > CAP) ring.pollFirst()
    }

    fun d(tag: String, msg: String) = add('D', tag, msg)
    fun i(tag: String, msg: String) = add('I', tag, msg)
    fun w(tag: String, msg: String) = add('W', tag, msg)
    fun e(tag: String, msg: String) = add('E', tag, msg)

    fun entries(): List<LogEntry> = ring.toList()
    fun clear() = ring.clear()
}
