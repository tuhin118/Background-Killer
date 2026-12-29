package com.example.backgroundkiller

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

data class GameTelemetrySnapshot(
    val ramText: String,
    val batteryTempText: String,
    val fpsText: String,
    val fpsDetail: String,
    val capturedAtMs: Long
)

object GameTelemetryReader {

    private const val MIN_REFRESH_INTERVAL_MS = 1_500L
    private const val MIN_VALID_FRAME_SAMPLES = 10

    private val readMutex = Mutex()

    @Volatile
    private var lastPackage: String? = null

    @Volatile
    private var lastSnapshot: GameTelemetrySnapshot? = null

    suspend fun readTelemetry(
        context: Context,
        targetPackage: String?,
        forceRefresh: Boolean = false
    ): GameTelemetrySnapshot = withContext(Dispatchers.IO) {
        readMutex.withLock {
            val now = System.currentTimeMillis()
            val cached = lastSnapshot
            if (!forceRefresh &&
                cached != null &&
                lastPackage == targetPackage &&
                (now - cached.capturedAtMs) < MIN_REFRESH_INTERVAL_MS
            ) {
                return@withLock cached
            }

            val ram = readRamSummary(context)
            val temp = readBatteryTemp(context)
            val (fps, detail) = readSurfaceFlingerFps(context, targetPackage)

            val snapshot = GameTelemetrySnapshot(
                ramText = ram,
                batteryTempText = temp,
                fpsText = fps,
                fpsDetail = detail,
                capturedAtMs = System.currentTimeMillis()
            )
            lastPackage = targetPackage
            lastSnapshot = snapshot
            snapshot
        }
    }

    private fun readRamSummary(context: Context): String {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return "N/A"
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            if (memInfo.totalMem <= 0L || memInfo.availMem < 0L) {
                return "N/A"
            }
            val availGb = memInfo.availMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
            val totalGb = memInfo.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.US, "%.1f GB free / %.1f GB", availGb, totalGb)
        } catch (_: Throwable) {
            "N/A"
        }
    }

    private fun readBatteryTemp(context: Context): String {
        return try {
            val batteryIntent = context.applicationContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            ) ?: return "N/A"

            val rawTenths = batteryIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (rawTenths <= 0 || rawTenths >= 1200) {
                return "N/A"
            }
            String.format(Locale.US, "%.1f C", rawTenths / 10f)
        } catch (_: Throwable) {
            "N/A"
        }
    }

    private suspend fun readSurfaceFlingerFps(
        context: Context,
        targetPackage: String?
    ): Pair<String, String> {
        if (targetPackage.isNullOrBlank() || !ProtectedPackages.isValidPackageName(targetPackage)) {
            return Pair("N/A", "No valid target game")
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Pair("N/A", "Requires Android 10+")
        }

        val provider = ShellExecutor.detectProvider(context, forceRefreshRoot = false)
        if (provider == PrivilegeProvider.NONE) {
            return Pair("N/A", "Root or Shizuku required")
        }

        var res = ShellExecutor.executeSilentTelemetry(
            context,
            listOf("dumpsys", "SurfaceFlinger", "--timestats", "-dump")
        )
        if (!res.isExitSuccess || res.stdout.isBlank()) {
            res = ShellExecutor.executeSilentTelemetry(
                context,
                listOf("dumpsys", "SurfaceFlinger", "--timestats")
            )
        }

        if (!res.isExitSuccess || res.stdout.isBlank()) {
            return Pair("N/A", "SurfaceFlinger stats unavailable")
        }

        return parseSurfaceFlingerFps(res.stdout, targetPackage)
    }

    // Parses strictly for a matching layer belonging to targetPackage with >= MIN_VALID_FRAME_SAMPLES.
    // Returns N/A if stats are disabled, stale, incomplete, or game is not rendering frames.
    private fun parseSurfaceFlingerFps(stdout: String, targetPackage: String): Pair<String, String> {
        val lowerAll = stdout.lowercase(Locale.US)
        if (lowerAll.contains("timestats enabled = false") ||
            lowerAll.contains("timestats is disabled")
        ) {
            return Pair("N/A", "TimeStats disabled by system")
        }

        val startMatch = Regex("statsStart\\s*=\\s*(\\d+)").find(stdout)?.groupValues?.get(1)?.toLongOrNull()
        val endMatch = Regex("statsEnd\\s*=\\s*(\\d+)").find(stdout)?.groupValues?.get(1)?.toLongOrNull()
        if (startMatch != null && endMatch != null && endMatch <= startMatch) {
            return Pair("N/A", "No active frame interval")
        }

        val framesRegex = Regex("totalFrames\\s*[=:]\\s*(\\d+)")
        val fpsRegex = Regex("averageFPS\\s*[=:]\\s*([0-9]+(?:\\.[0-9]+)?)")

        var currentLayerMatchesPkg = false
        var currentFrames = -1
        var currentFps: Float? = null

        var bestFrames = 0
        var bestFps: Float? = null

        fun commitCurrentLayerIfValid() {
            val fpsVal = currentFps
            if (currentLayerMatchesPkg &&
                currentFrames >= MIN_VALID_FRAME_SAMPLES &&
                fpsVal != null &&
                fpsVal.isFinite() &&
                fpsVal in 1.0f..240.0f &&
                currentFrames > bestFrames
            ) {
                bestFrames = currentFrames
                bestFps = fpsVal
            }
        }

        for (rawLine in stdout.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            val isLayerHeader = line.startsWith("layerName", ignoreCase = true) ||
                line.startsWith("LayerName", ignoreCase = true) ||
                line.startsWith("Layer ", ignoreCase = false)

            if (isLayerHeader) {
                commitCurrentLayerIfValid()
                currentFrames = -1
                currentFps = null
                currentLayerMatchesPkg = matchesPackageBoundary(line, targetPackage)
                continue
            }

            if (line.startsWith("packageName", ignoreCase = true)) {
                if (matchesPackageBoundary(line, targetPackage)) {
                    currentLayerMatchesPkg = true
                }
            }

            if (currentLayerMatchesPkg) {
                framesRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let {
                    currentFrames = it
                }
                fpsRegex.find(line)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                    currentFps = it
                }
            }
        }
        commitCurrentLayerIfValid()

        val finalFps = bestFps
        return if (finalFps != null && bestFrames >= MIN_VALID_FRAME_SAMPLES) {
            Pair(
                String.format(Locale.US, "%.1f FPS", finalFps),
                "SurfaceFlinger ($bestFrames frames)"
            )
        } else {
            Pair("N/A", "No active frame stats for game")
        }
    }

    private fun matchesPackageBoundary(line: String, pkg: String): Boolean {
        return line.contains("$pkg/") ||
            line.contains("[$pkg") ||
            line.endsWith("= $pkg") ||
            line.endsWith("=$pkg") ||
            line.endsWith(": $pkg")
    }
}
