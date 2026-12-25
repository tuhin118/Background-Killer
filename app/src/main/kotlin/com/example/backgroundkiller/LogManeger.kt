package com.example.backgroundkiller

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CommandType {
    ROOT,
    SHIZUKU,
    APP_API
}

data class LogEntry(
    val id: Long,
    val timestamp: Long,
    val command: String,
    val success: Boolean,
    val type: CommandType,
    val result: String,
    val displayLine: String
)

object LogManager {

    private const val MAX_LOGS = 200
    private val lock = Any()
    private var nextId = 1L

    private val buffer = ArrayList<LogEntry>(MAX_LOGS).apply {
        add(
            LogEntry(
                id = nextId++,
                timestamp = System.currentTimeMillis(),
                command = "SYSTEM_INIT",
                success = true,
                type = CommandType.APP_API,
                result = "Initialized",
                displayLine = "> System initialized. Ready for Root or Shizuku."
            )
        )
    }

    private val _entries = MutableStateFlow<List<LogEntry>>(buffer.toList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun addLog(message: String) {
        val isError = message.contains("Error", ignoreCase = true) ||
            message.contains("Failed", ignoreCase = true) ||
            message.contains("Denied", ignoreCase = true)
        val entryType = when {
            message.contains("(Root)", ignoreCase = true) -> CommandType.ROOT
            message.contains("(Shizuku)", ignoreCase = true) -> CommandType.SHIZUKU
            else -> CommandType.APP_API
        }
        appendEntry(
            command = "LOG",
            success = !isError,
            type = entryType,
            result = message,
            displayLine = message
        )
    }

    fun logCommand(
        command: String,
        success: Boolean,
        type: CommandType,
        result: String
    ) {
        val statusLabel = if (success) "OK" else "FAIL"
        val cleanResult = result.trim().replace("\n", " | ").take(160)
        val summary = if (cleanResult.isEmpty()) {
            "> [$type][$statusLabel] $command"
        } else {
            "> [$type][$statusLabel] $command -> $cleanResult"
        }
        appendEntry(
            command = command,
            success = success,
            type = type,
            result = cleanResult,
            displayLine = summary
        )
    }

    private fun appendEntry(
        command: String,
        success: Boolean,
        type: CommandType,
        result: String,
        displayLine: String
    ) {
        synchronized(lock) {
            if (buffer.size >= MAX_LOGS) {
                buffer.removeAt(0)
            }
            buffer.add(
                LogEntry(
                    id = nextId++,
                    timestamp = System.currentTimeMillis(),
                    command = command,
                    success = success,
                    type = type,
                    result = result,
                    displayLine = displayLine
                )
            )
            _entries.value = buffer.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }
}
