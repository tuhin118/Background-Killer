package com.example.backgroundkiller

import android.content.Context
import android.util.Log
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

    private const val TAG = "BackgroundKiller"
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

    private var historyLoaded: Boolean = false
    private var clearedGeneration: Long = 0L
    private var nextId = 1L

    private val buffer = ArrayList<LogEntry>(MAX_LOGS)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (!initialized.compareAndSet(false, true)) return

        ioExecutor.execute {
            val genAtStart = synchronized(lock) { clearedGeneration }
            val loaded = readHistoryFromDisk(appCtx)

            val mergedToPersist: List<LogEntry>? = synchronized(lock) {
                historyLoaded = true
                val runtimeEntries = buffer.toList()
                buffer.clear()

                if (clearedGeneration == genAtStart) {
                    val combined = ArrayList<LogEntry>(loaded.size + runtimeEntries.size)
                    combined.addAll(loaded)
                    combined.addAll(runtimeEntries)
                    val trimmed = if (combined.size > MAX_LOGS) {
                        combined.subList(combined.size - MAX_LOGS, combined.size)
                    } else {
                        combined
                    }
                    nextId = 1L
                    for (entry in trimmed) {
                        buffer.add(entry.copy(id = nextId++))
                    }
                    _entries.value = buffer.toList()
                    if (runtimeEntries.isNotEmpty() || loaded.size != buffer.size) {
                        buffer.toList()
                    } else {
                        null
                    }
                } else {
                    // clear() was called before disk load finished: do not resurrect old disk logs
                    nextId = 1L
                    for (entry in runtimeEntries) {
                        buffer.add(entry.copy(id = nextId++))
                    }
                    _entries.value = buffer.toList()
                    buffer.toList()
                }
            }

            if (mergedToPersist != null) {
                writeHistoryToDisk(appCtx, mergedToPersist)
            }
        }
    }

    // Informational events do not have a verified command execution outcome,
    // so they are logged to system logcat without injecting fake True/False rows into the Command Table.
    fun addLog(message: String) {
        Log.i(TAG, message)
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
            val snapshotToSave = buffer.toList()
            _entries.value = snapshotToSave
            // Defer disk writes until startup load & merge finishes so old history is never overwritten
            if (historyLoaded) {
                enqueuePersistLocked(snapshotToSave)
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            clearedGeneration++
            buffer.clear()
            nextId = 1L
            _entries.value = emptyList()
            if (historyLoaded) {
                enqueuePersistLocked(emptyList())
            }
        }
    }

    // Must be called while holding lock so FIFO disk writes match in-memory commit order
    private fun enqueuePersistLocked(snapshot: List<LogEntry>) {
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
                val cmd = obj.optString("command", "")
                // Exclude any legacy non-command event entries persisted by earlier builds
                if (cmd.isBlank() || cmd == "APP_EVENT" || cmd == "SYSTEM_INIT" || cmd == "LOG") {
                    continue
                }
                val type = try {
                    CommandType.valueOf(obj.optString("type", CommandType.APP_API.name))
                } catch (_: Throwable) {
                    CommandType.APP_API
                }
                result.add(
                    LogEntry(
                        id = obj.optLong("id", (i + 1).toLong()),
                        timestamp = obj.optLong("timestamp", 0L),
                        command = cmd,
                        success = obj.optBoolean("success", false),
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
        val tmp = File(context.filesDir, HISTORY_TMP)
        val dst = File(context.filesDir, HISTORY_FILE)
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
            FileOutputStream(tmp).use { fos ->
                fos.write(arr.toString().toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            if (!tmp.renameTo(dst)) {
                try { tmp.delete() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
            try { tmp.delete() } catch (_: Throwable) {}
        }
    }
}
