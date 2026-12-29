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

    private data class ParsedSurfaceFlingerLayer(
        val statsStartSec: Long?,
        val statsEndSec: Long?,
        val totalFrames: Int,
        val averageFps: Float
    )

    private data class LayerBaseline(
        val statsStartSec: Long,
        val totalFrames: Int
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

        val parsed = parseSurfaceFlingerLayer(res.stdout, targetPackage)
            ?: return Pair("N/A", "No valid frame stats for game")

        // AOSP TimeStats has only global statsStart/statsEnd (epoch seconds) and NO per-layer timestamp.
        // A single isolated dump cannot prove that a layer's frames are recent rather than hours old.
        // Require a verified totalFrames increase within the same statsStart session; otherwise return N/A.
        val sessionStart = parsed.statsStartSec
        if (sessionStart == null || sessionStart <= 0L) {
            return Pair("N/A", "Freshness unverified (missing statsStart)")
        }

        val previous = lastObservedLayerByPkg[targetPackage]
        lastObservedLayerByPkg[targetPackage] = LayerBaseline(
            statsStartSec = sessionStart,
            totalFrames = parsed.totalFrames
        )

        if (previous == null || previous.statsStartSec != sessionStart) {
            return Pair("N/A", "Baseline captured; live freshness unverified on single dump")
        }

        val deltaFrames = parsed.totalFrames - previous.totalFrames
        if (deltaFrames <= 0) {
            return Pair("N/A", "Stale stats (no new frames rendered)")
        }

        return Pair(
            String.format(Locale.US, "%.1f FPS", parsed.averageFps),
            "SurfaceFlinger active (+$deltaFrames frames)"
        )
    }

    // Parses AOSP TimeStats.cpp text output:
    // Global header has statsStart / statsEnd (epoch seconds); per-layer blocks contain
    // layerName / packageName / totalFrames / averageFPS.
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
        val fpsRegex = Regex("^averageFPS\\s*[=:]\\s*([0-9]+(?:\\.[0-9]+)?)")

        var statsStartSec: Long? = null
        var statsEndSec: Long? = null
        var inLayerSection = false
        var currentLayerMatchesPkg = false
        var currentFrames = -1
        var currentFps: Float? = null

        var bestFrames = 0
        var bestFps: Float? = null

        fun commitCurrentLayerIfValid() {
            val fpsVal = currentFps
            if (inLayerSection &&
                currentLayerMatchesPkg &&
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
                currentFps = null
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
                fpsRegex.find(line)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                    currentFps = it
                }
            }
        }
        commitCurrentLayerIfValid()

        if (statsStartSec != null && statsEndSec != null && statsEndSec!! <= statsStartSec!!) {
            return null
        }

        val finalFps = bestFps ?: return null
        if (bestFrames < MIN_VALID_FRAME_SAMPLES) return null

        return ParsedSurfaceFlingerLayer(
            statsStartSec = statsStartSec,
            statsEndSec = statsEndSec,
            totalFrames = bestFrames,
            averageFps = finalFps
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
