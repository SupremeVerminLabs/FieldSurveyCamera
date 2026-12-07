package com.fieldsurvey.app.data

import java.util.ArrayDeque

/** Small in-memory event log shown on the Diagnostics screen (capture timing decisions, errors). Not persisted. */
object DiagnosticLog {
    private const val MAX = 200
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun add(message: String) {
        val t = java.time.LocalTime.now().withNano(0)
        lines.addLast("$t  $message")
        while (lines.size > MAX) lines.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList().asReversed()
}
