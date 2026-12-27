package com.example.backgroundkiller

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
    private const val HISTORY_FILE = "command_history.json"
    private const val HISTORY_TMP = "command_history.json.tmp"

    private val lock = Any()
    private val initialized = AtomicBoolean(false)
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LogManagerWriter").apply { isDaemon = true }
    }

    @Volatile
    private var appContextRef: Context? = null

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

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (!initialized.compareAndSet(false, true)) return

        ioExecutor.execute {
            val loaded = readHistoryFromDisk(appCtx)
            if (loaded.isNotEmpty()) {
                synchronized(lock) {
                    val existing = buffer.toList()
                    buffer.clear()
                    var maxLoadedId = 0L
                    for (entry in loaded) {
                        val assignedId = if (entry.id > maxLoadedId) entry.id else maxLoadedId + 1L
                        maxLoadedId = assignedId
                        buffer.add(entry.copy(id = assignedId))
                    }
                    nextId = maxLoadedId + 1L
                    // Append any runtime entries logged before disk load finished
                    for (runtimeEntry in existing) {
                        if (runtimeEntry.command != "SYSTEM_INIT") {
                            if (buffer.size >= MAX_LOGS) {
                                buffer.removeAt(0)
                            }
                            buffer.add(runtimeEntry.copy(id = nextId++))
                        }
                    }
                    while (buffer.size > MAX_LOGS) {
                        buffer.removeAt(0)
                    }
                    _entries.value = buffer.toList()
                }
            }
        }
    }

    fun addLog(message: String) {
        val isError = message.contains("Error", ignoreCase = true) ||
            message.contains("Failed", ignoreCase = true) ||
            message.contains("Denied", ignoreCase = true)
        val entryType = when {
            message.contains("(Root)", ignoreCase = true) -> CommandType.ROOT
            message.contains("(Shizuku)", ignoreCase = true) -> CommandType.SHIZUKU
            else -> CommandType.APP_API
        }
        val cleanMsg = message.trim().removePrefix(">").trim()
        appendEntry(
            command = "APP_EVENT",
            success = !isError,
            type = entryType,
            result = cleanMsg,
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
            result = cleanResult.ifEmpty { if (success) "OK" else "Failed" },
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
        val snapshotToSave: List<LogEntry>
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
            snapshotToSave = buffer.toList()
            _entries.value = snapshotToSave
        }
        schedulePersist(snapshotToSave)
    }

    fun clear() {
        val snapshotToSave: List<LogEntry>
        synchronized(lock) {
            buffer.clear()
            snapshotToSave = emptyList()
            _entries.value = snapshotToSave
        }
        schedulePersist(snapshotToSave)
    }

    private fun schedulePersist(snapshot: List<LogEntry>) {
        val ctx = appContextRef ?: return
        ioExecutor.execute {
            writeHistoryToDisk(ctx, snapshot)
        }
    }

    private fun readHistoryFromDisk(context: Context): List<LogEntry> {
        return try {
            val file = File(context.filesDir, HISTORY_FILE)
            if (!file.exists() || file.length() == 0L) return emptyList()
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            val result = ArrayList<LogEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val type = try {
                    CommandType.valueOf(obj.optString("type", CommandType.APP_API.name))
                } catch (_: Throwable) {
                    CommandType.APP_API
                }
                result.add(
                    LogEntry(
                        id = obj.optLong("id", (i + 1).toLong()),
                        timestamp = obj.optLong("timestamp", 0L),
                        command = obj.optString("command", "LOG"),
                        success = obj.optBoolean("success", true),
                        type = type,
                        result = obj.optString("result", ""),
                        displayLine = obj.optString("displayLine", "")
                    )
                )
            }
            result
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun writeHistoryToDisk(context: Context, entries: List<LogEntry>) {
        try {
            val arr = JSONArray()
            for (e in entries) {
                arr.put(
                    JSONObject().apply {
                        put("id", e.id)
                        put("timestamp", e.timestamp)
                        put("command", e.command)
                        put("success", e.success)
                        put("type", e.type.name)
                        put("result", e.result)
                        put("displayLine", e.displayLine)
                    }
                )
            }
            val tmp = File(context.filesDir, HISTORY_TMP)
            val dst = File(context.filesDir, HISTORY_FILE)
            FileOutputStream(tmp).use { fos ->
                fos.write(arr.toString().toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            if (!tmp.renameTo(dst)) {
                try { tmp.delete() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
        }
    }
}
