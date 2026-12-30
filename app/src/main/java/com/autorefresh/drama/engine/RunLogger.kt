package com.autorefresh.drama.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object RunLogger {
    private const val MAX_ENTRIES = 300
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val entries = ArrayDeque<String>(MAX_ENTRIES)

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs

    @Synchronized
    fun log(tag: String, message: String) {
        val line = "[${fmt.format(Date())}] [$tag] $message"
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast(line)
        _logs.value = entries.toList()
    }

    @Synchronized
    fun clear() {
        entries.clear()
        _logs.value = emptyList()
    }

    @Synchronized
    fun exportText(): String = entries.joinToString("\n")
}
