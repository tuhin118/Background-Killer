package com.example.backgroundkiller

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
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
    private const val MIN_SAMPLING_INTERVAL_MS = 500L
    private const val MAX_SAMPLING_INTERVAL_MS = 15_000L

    private data class ParsedSurfaceFlingerLayer(
        val statsStartSec: Long,
        val statsEndSec: Long,
        val totalFrames: Int
    )

    private data class LayerBaseline(
        val statsStartSec: Long,
        val totalFrames: Int,
        val observedElapsedMs: Long
    )

    private val readMutex = Mutex()

    @Volatile
    private var lastPackage: String? = null

    @Volatile
    private var lastSnapshot: GameTelemetrySnapshot? = null

    private val lastObservedLayerByPkg = HashMap<String, LayerBaseline>()

    suspend fun readTelemetry(
        context: Context,
        targetPackage: String?,
        forceRefresh: Boolean = false
    ): GameTelemetrySnapshot = withContext(Dispatchers.IO) {
        readMutex.withLock {
            val now = SystemClock.elapsedRealtime()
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
                capturedAtMs = SystemClock.elapsedRealtime()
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
        val sampleElapsedMs = SystemClock.elapsedRealtime()

        if (!res.isExitSuccess || res.stdout.isBlank()) {
            return Pair("N/A", "SurfaceFlinger stats unavailable")
        }

        val parsed = parseSurfaceFlingerLayer(res.stdout, targetPackage)
            ?: return Pair("N/A", "No valid frame stats for game")

        val sessionStart = parsed.statsStartSec
        val previous = lastObservedLayerByPkg[targetPackage]
        lastObservedLayerByPkg[targetPackage] = LayerBaseline(
            statsStartSec = sessionStart,
            totalFrames = parsed.totalFrames,
            observedElapsedMs = sampleElapsedMs
        )

        if (previous == null) {
            return Pair("N/A", "Baseline captured; awaiting next interval sample")
        }

        if (previous.statsStartSec != sessionStart) {
            return Pair("N/A", "TimeStats session reset; new baseline captured")
        }

        val elapsedMs = sampleElapsedMs - previous.observedElapsedMs
        if (elapsedMs < MIN_SAMPLING_INTERVAL_MS) {
            return Pair("N/A", "Sampling interval too short")
        }
        if (elapsedMs > MAX_SAMPLING_INTERVAL_MS) {
            return Pair("N/A", "Previous sample expired; new baseline captured")
        }

        val deltaFrames = parsed.totalFrames - previous.totalFrames
        if (deltaFrames < MIN_VALID_FRAME_SAMPLES) {
            return Pair("N/A", "Insufficient new frames in interval")
        }

        val elapsedSec = elapsedMs.toDouble() / 1000.0
        val currentFps = deltaFrames.toDouble() / elapsedSec
        if (!currentFps.isFinite() || currentFps < 1.0 || currentFps > 240.0) {
            return Pair("N/A", "Interval FPS out of valid range")
        }

        return Pair(
            String.format(Locale.US, "%.1f FPS", currentFps),
            "Sampled ($deltaFrames frames / ${String.format(Locale.US, "%.1fs", elapsedSec)})"
        )
    }

    private fun parseSurfaceFlingerLayer(
        stdout: String,
        targetPackage: String
    ): ParsedSurfaceFlingerLayer? {
        val lowerAll = stdout.lowercase(Locale.US)
        if (lowerAll.contains("timestats enabled = false") ||
            lowerAll.contains("timestats is disabled")
        ) {
            return null
        }

        val statsStartRegex = Regex("^statsStart\\s*[=:]\\s*(\\d+)")
        val statsEndRegex = Regex("^statsEnd\\s*[=:]\\s*(\\d+)")
        val framesRegex = Regex("^totalFrames\\s*[=:]\\s*(\\d+)")

        var statsStartSec: Long? = null
        var statsEndSec: Long? = null
        var inLayerSection = false
        var currentLayerMatchesPkg = false
        var currentFrames = -1

        var bestFrames = 0

        fun commitCurrentLayerIfValid() {
            if (inLayerSection &&
                currentLayerMatchesPkg &&
                currentFrames >= MIN_VALID_FRAME_SAMPLES &&
                currentFrames > bestFrames
            ) {
                bestFrames = currentFrames
            }
        }

        for (rawLine in stdout.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (!inLayerSection) {
                statsStartRegex.find(line)?.groupValues?.get(1)?.toLongOrNull()?.let {
                    statsStartSec = it
                }
                statsEndRegex.find(line)?.groupValues?.get(1)?.toLongOrNull()?.let {
                    statsEndSec = it
                }
            }

            val isLayerHeader = line.startsWith("layerName", ignoreCase = true) ||
                line.startsWith("Layer ", ignoreCase = false)

            if (isLayerHeader) {
                commitCurrentLayerIfValid()
                inLayerSection = true
                currentFrames = -1
                currentLayerMatchesPkg = matchesPackageBoundary(line, targetPackage)
                continue
            }

            if (inLayerSection && line.startsWith("packageName", ignoreCase = true)) {
                if (matchesPackageBoundary(line, targetPackage)) {
                    currentLayerMatchesPkg = true
                }
            }

            if (inLayerSection && currentLayerMatchesPkg) {
                framesRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let {
                    currentFrames = it
                }
            }
        }
        commitCurrentLayerIfValid()

        // Both statsStartSec and statsEndSec must be present, strictly positive, and end > start
        val startSec = statsStartSec ?: return null
        val endSec = statsEndSec ?: return null
        if (startSec <= 0L || endSec <= 0L || endSec <= startSec) {
            return null
        }

        if (bestFrames < MIN_VALID_FRAME_SAMPLES) return null

        return ParsedSurfaceFlingerLayer(
            statsStartSec = startSec,
            statsEndSec = endSec,
            totalFrames = bestFrames
        )
    }

    private fun matchesPackageBoundary(line: String, pkg: String): Boolean {
        return line.contains("$pkg/") ||
            line.contains("[$pkg") ||
            line.endsWith("= $pkg") ||
            line.endsWith("=$pkg") ||
            line.endsWith(": $pkg")
    }
}
