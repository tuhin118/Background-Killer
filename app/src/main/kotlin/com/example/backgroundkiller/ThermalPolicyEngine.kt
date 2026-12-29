package com.example.backgroundkiller

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

enum class ThermalOutcome(val label: String) {
    SUCCESSFUL("Successful"),
    UNSUCCESSFUL("Unsuccessful"),
    UNSUPPORTED("Unsupported"),
    PERMISSION_REQUIRED("Permission Required"),
    VERIFICATION_FAILED("Verification Failed")
}

data class ThermalActionResult(
    val outcome: ThermalOutcome,
    val message: String,
    val isNowActive: Boolean = false
)

data class GlobalOemInfo(
    val manufacturer: String,
    val brandTitle: String,
    val targetPackage: String?,
    val packageDisplayName: String,
    val isSupported: Boolean,
    val isCurrentlySuspended: Boolean,
    val isOwnedByApp: Boolean,
    val unsupportedReason: String
)

data class SelectorAppItem(
    val packageName: String,
    val label: String,
    val isGame: Boolean,
    val isBoostedByApp: Boolean,
    val currentModeLabel: String,
    val isSupportedForBoost: Boolean,
    val unsupportedReason: String
)

object ThermalNotificationHelper {

    private const val CHANNEL_ID = "ThermalSessionChannel"
    private const val NOTIFICATION_ID = 3105

    fun syncNotification(context: Context) {
        val activeGames = ThermalPolicyCoordinator.getActiveRecordsByFeature(
            context,
            ThermalOwnerFeature.PER_GAME_MODE
        )
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (activeGames.isEmpty()) {
            try {
                manager.cancel(NOTIFICATION_ID)
            } catch (_: Throwable) {
            }
            return
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val perm = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                if (perm != PackageManager.PERMISSION_GRANTED) return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Game Performance Mode",
                    NotificationManager.IMPORTANCE_LOW
                )
                manager.createNotificationChannel(channel)
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                putExtra("OPEN_SCREEN", "fps")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val contentPending = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val restoreIntent = Intent(context, ThermalRestoreReceiver::class.java).apply {
                action = ThermalRestoreReceiver.ACTION_RESTORE_PER_GAME
            }
            val restorePending = PendingIntent.getBroadcast(
                context,
                NOTIFICATION_ID + 1,
                restoreIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Per-Game Boost Active (${activeGames.size})")
                .setContentText("Tap Restore to revert game performance mode back to baseline.")
                .setContentIntent(contentPending)
                .addAction(android.R.drawable.ic_menu_revert, "Restore All", restorePending)
                .setOngoing(true)
                .build()

            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: Throwable) {
        }
    }
}

object ThermalPolicyEngine {

    fun inspectGlobalOemState(context: Context): GlobalOemInfo {
        val mfg = (Build.MANUFACTURER ?: "").trim()
        val brand = (Build.BRAND ?: "").trim()
        val combined = "${mfg.lowercase(Locale.US)} ${brand.lowercase(Locale.US)}"

        val candidate = when {
            combined.contains("xiaomi") || combined.contains("redmi") || combined.contains("poco") -> {
                Triple("Xiaomi / HyperOS", "com.xiaomi.joyose", "Xiaomi Joyose")
            }
            combined.contains("samsung") -> {
                Triple("Samsung / One UI", "com.samsung.android.game.gos", "Samsung GOS")
            }
            combined.contains("vivo") || combined.contains("iqoo") -> {
                Triple("vivo / iQOO", "com.vivo.gamecube", "vivo GameCube")
            }
            else -> null
        }

        if (candidate == null) {
            return GlobalOemInfo(
                manufacturer = mfg.ifBlank { "Unknown" },
                brandTitle = mfg.ifBlank { "Generic Android" },
                targetPackage = null,
                packageDisplayName = "None",
                isSupported = false,
                isCurrentlySuspended = false,
                isOwnedByApp = false,
                unsupportedReason = "No verified safe OEM thermal package for $mfg."
            )
        }

        val (brandLabel, pkg, pkgName) = candidate
        if (!ProtectedPackages.reservedGlobalOemPackages.contains(pkg) ||
            ProtectedPackages.isHardBlockedAlias(pkg)
        ) {
            return GlobalOemInfo(
                manufacturer = mfg,
                brandTitle = brandLabel,
                targetPackage = null,
                packageDisplayName = pkgName,
                isSupported = false,
                isCurrentlySuspended = false,
                isOwnedByApp = false,
                unsupportedReason = "Target package blocked by safety policy."
            )
        }

        val snap = ShellExecutor.readPackageState(context, pkg)
        if (snap.presence != PackagePresence.INSTALLED) {
            val reason = if (snap.presence == PackagePresence.NOT_INSTALLED) {
                "$pkgName ($pkg) is not installed on this ROM."
            } else {
                "Unable to inspect $pkg (${snap.errorMessage})."
            }
            return GlobalOemInfo(
                manufacturer = mfg,
                brandTitle = brandLabel,
                targetPackage = pkg,
                packageDisplayName = pkgName,
                isSupported = false,
                isCurrentlySuspended = false,
                isOwnedByApp = false,
                unsupportedReason = reason
            )
        }

        val key = ThermalPolicyCoordinator.oemGlobalKey(pkg)
        val ownedRecord = ThermalPolicyCoordinator.getRecord(context, key)
        val owned = ownedRecord != null &&
            ownedRecord.ownerFeature == ThermalOwnerFeature.GLOBAL_OEM_FREEZE &&
            ownedRecord.status == ThermalRecordStatus.ACTIVE

        return GlobalOemInfo(
            manufacturer = mfg,
            brandTitle = brandLabel,
            targetPackage = pkg,
            packageDisplayName = pkgName,
            isSupported = true,
            isCurrentlySuspended = snap.suspended,
            isOwnedByApp = owned,
            unsupportedReason = ""
        )
    }

    suspend fun enableGlobalOemFreeze(context: Context): ThermalActionResult = withContext(Dispatchers.IO) {
        ShellExecutor.withOperationLease(context) {
            ThermalPolicyCoordinator.executionMutex.withLock {
                val info = inspectGlobalOemState(context)
                val pkg = info.targetPackage
                if (!info.isSupported || pkg == null) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUPPORTED,
                        message = info.unsupportedReason,
                        isNowActive = false
                    )
                }

                val conflict = ThermalPolicyCoordinator.checkCrossFeatureConflict(
                    context,
                    pkg,
                    ThermalOwnerFeature.GLOBAL_OEM_FREEZE
                )
                if (conflict != null) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUCCESSFUL,
                        message = conflict,
                        isNowActive = info.isCurrentlySuspended
                    )
                }

                val priv = ShellExecutor.detectProvider(context, forceRefreshRoot = true)
                if (priv == PrivilegeProvider.NONE) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.PERMISSION_REQUIRED,
                        message = "Root or Shizuku permission is required.",
                        isNowActive = info.isCurrentlySuspended
                    )
                }

                val before = ShellExecutor.readPackageState(context, pkg)
                if (before.presence != PackagePresence.INSTALLED) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUPPORTED,
                        message = "Package not installed: $pkg",
                        isNowActive = false
                    )
                }
                if (before.suspended) {
                    val alreadyOwned = info.isOwnedByApp
                    return@withLock ThermalActionResult(
                        outcome = if (alreadyOwned) ThermalOutcome.SUCCESSFUL else ThermalOutcome.UNSUCCESSFUL,
                        message = if (alreadyOwned) {
                            "Global OEM Freeze is already active for $pkg."
                        } else {
                            "$pkg is already suspended externally; preserving external state."
                        },
                        isNowActive = true
                    )
                }

                val key = ThermalPolicyCoordinator.oemGlobalKey(pkg)
                val inProgressSaved = ThermalPolicyCoordinator.beginInProgressRecord(
                    context = context,
                    record = ThermalOwnershipRecord(
                        resourceKey = key,
                        resourceType = ThermalResourceType.OEM_GLOBAL,
                        ownerFeature = ThermalOwnerFeature.GLOBAL_OEM_FREEZE,
                        packageName = pkg,
                        baselineState = "ACTIVE",
                        baselineConfig = "",
                        appliedState = "SUSPENDED",
                        provider = priv.name,
                        status = ThermalRecordStatus.IN_PROGRESS,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                if (!inProgressSaved) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUCCESSFUL,
                        message = "Could not persist baseline snapshot before operation.",
                        isNowActive = false
                    )
                }

                val opRes = ShellExecutor.suspendReservedOemPackage(context, pkg)
                if (opRes.success) {
                    val verifiedAfter = ShellExecutor.readPackageState(context, pkg)
                    if (verifiedAfter.presence == PackagePresence.INSTALLED && verifiedAfter.suspended) {
                        ThermalPolicyCoordinator.markActiveRecord(context, key, "SUSPENDED", opRes.providerUsed.name)
                        return@withLock ThermalActionResult(
                            outcome = ThermalOutcome.SUCCESSFUL,
                            message = "Global OEM Freeze verified for ${info.packageDisplayName} ($pkg).",
                            isNowActive = true
                        )
                    }
                    ThermalPolicyCoordinator.removeRecordIfOwned(context, key, ThermalOwnerFeature.GLOBAL_OEM_FREEZE)
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.VERIFICATION_FAILED,
                        message = "PackageManager verification failed: $pkg is not suspended.",
                        isNowActive = false
                    )
                }

                ThermalPolicyCoordinator.removeRecordIfOwned(context, key, ThermalOwnerFeature.GLOBAL_OEM_FREEZE)
                val outcome = when {
                    opRes.privilegeLost -> ThermalOutcome.PERMISSION_REQUIRED
                    opRes.packageNotInstalled || opRes.blockedByPolicy -> ThermalOutcome.UNSUPPORTED
                    opRes.message.contains("Verification", ignoreCase = true) -> ThermalOutcome.VERIFICATION_FAILED
                    else -> ThermalOutcome.UNSUCCESSFUL
                }
                ThermalActionResult(
                    outcome = outcome,
                    message = opRes.message,
                    isNowActive = false
                )
            }
        }
    }

    suspend fun disableGlobalOemFreeze(context: Context): ThermalActionResult = withContext(Dispatchers.IO) {
        ShellExecutor.withOperationLease(context) {
            ThermalPolicyCoordinator.executionMutex.withLock {
                val info = inspectGlobalOemState(context)
                val pkg = info.targetPackage
                if (pkg == null) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUPPORTED,
                        message = info.unsupportedReason,
                        isNowActive = false
                    )
                }

                val key = ThermalPolicyCoordinator.oemGlobalKey(pkg)
                val rec = ThermalPolicyCoordinator.getRecord(context, key)
                if (rec != null && rec.ownerFeature != ThermalOwnerFeature.GLOBAL_OEM_FREEZE) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUCCESSFUL,
                        message = "Ownership mismatch: resource belongs to ${rec.ownerFeature.name}.",
                        isNowActive = info.isCurrentlySuspended
                    )
                }

                if (rec == null) {
                    return@withLock ThermalActionResult(
                        outcome = if (info.isCurrentlySuspended) ThermalOutcome.UNSUCCESSFUL else ThermalOutcome.SUCCESSFUL,
                        message = if (info.isCurrentlySuspended) {
                            "$pkg was not suspended by Background Killer; refusing unsafe unsuspend."
                        } else {
                            "Global OEM Freeze is already OFF."
                        },
                        isNowActive = info.isCurrentlySuspended
                    )
                }

                val priv = ShellExecutor.detectProvider(context, forceRefreshRoot = true)
                if (priv == PrivilegeProvider.NONE) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.PERMISSION_REQUIRED,
                        message = "Root or Shizuku permission required to restore $pkg (ownership preserved).",
                        isNowActive = true
                    )
                }

                val opRes = ShellExecutor.unsuspendReservedOemPackage(context, pkg)
                if (opRes.success) {
                    val after = ShellExecutor.readPackageState(context, pkg)
                    if (after.presence == PackagePresence.INSTALLED && !after.suspended) {
                        ThermalPolicyCoordinator.removeRecordIfOwned(context, key, ThermalOwnerFeature.GLOBAL_OEM_FREEZE)
                        return@withLock ThermalActionResult(
                            outcome = ThermalOutcome.SUCCESSFUL,
                            message = "Global OEM Freeze restored for ${info.packageDisplayName} ($pkg).",
                            isNowActive = false
                        )
                    }
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.VERIFICATION_FAILED,
                        message = "Verification failed: $pkg is still suspended (ownership preserved).",
                        isNowActive = true
                    )
                }

                val outcome = when {
                    opRes.privilegeLost -> ThermalOutcome.PERMISSION_REQUIRED
                    opRes.packageNotInstalled -> ThermalOutcome.UNSUPPORTED
                    else -> ThermalOutcome.UNSUCCESSFUL
                }
                ThermalActionResult(
                    outcome = outcome,
                    message = opRes.message,
                    isNowActive = true
                )
            }
        }
    }

    suspend fun toggleGlobalOemFreeze(context: Context): ThermalActionResult {
        val info = inspectGlobalOemState(context)
        return if (info.isOwnedByApp || info.isCurrentlySuspended) {
            disableGlobalOemFreeze(context)
        } else {
            enableGlobalOemFreeze(context)
        }
    }

    fun getSelectorApps(context: Context): Pair<List<SelectorAppItem>, List<SelectorAppItem>> {
        val pm = context.packageManager
        val protected = ProtectedPackages.getProtectedPackages(context)
        val activeGameRecords = ThermalPolicyCoordinator.getActiveRecordsByFeature(
            context,
            ThermalOwnerFeature.PER_GAME_MODE
        ).associateBy { it.packageName }

        val installed = try {
            pm.getInstalledApplications(0)
        } catch (_: Throwable) {
            emptyList()
        }

        val apiSupportsGameManager = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val deduped = LinkedHashMap<String, SelectorAppItem>(installed.size)

        for (app in installed) {
            val pkg = app.packageName ?: continue
            if (deduped.containsKey(pkg)) continue
            if (pkg == context.packageName) continue
            if (!ProtectedPackages.isValidPackageName(pkg)) continue
            if (protected.contains(pkg) || ProtectedPackages.isHardBlockedAlias(pkg)) continue
            if (!app.enabled) continue

            val isGameByApi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.category == ApplicationInfo.CATEGORY_GAME
            } else {
                @Suppress("DEPRECATION")
                (app.flags and ApplicationInfo.FLAG_IS_GAME) != 0
            }

            val isSystemOrUpdated = (app.flags and
                (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0

            if (!isGameByApi) {
                if (isSystemOrUpdated || pm.getLaunchIntentForPackage(pkg) == null) {
                    continue
                }
            }

            val label = try {
                pm.getApplicationLabel(app).toString().trim().ifEmpty { pkg }
            } catch (_: Throwable) {
                pkg
            }

            val activeRec = activeGameRecords[pkg]
            val supported = isGameByApi && apiSupportsGameManager
            val unsupportedMsg = when {
                !apiSupportsGameManager -> "Requires Android 12 (API 31) or higher"
                !isGameByApi -> "Unsupported: Game Manager supports CATEGORY_GAME apps only"
                else -> ""
            }
            val modeLabel = when {
                activeRec != null -> "Boost Active (performance)"
                !supported -> "Unsupported"
                else -> "Standard / Ready"
            }

            deduped[pkg] = SelectorAppItem(
                packageName = pkg,
                label = label,
                isGame = isGameByApi,
                isBoostedByApp = activeRec != null,
                currentModeLabel = modeLabel,
                isSupportedForBoost = supported,
                unsupportedReason = unsupportedMsg
            )
        }

        val games = deduped.values
            .filter { it.isGame }
            .sortedWith(compareBy<SelectorAppItem>({ it.label.lowercase() }, { it.packageName }))
        val moreApps = deduped.values
            .filter { !it.isGame }
            .sortedWith(compareBy<SelectorAppItem>({ it.label.lowercase() }, { it.packageName }))

        return Pair(games, moreApps)
    }

    suspend fun probeCurrentGameMode(context: Context, packageName: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val res = ShellExecutor.executeCommand(context, listOf("cmd", "game", "list-modes", packageName))
        if (!res.isExitSuccess) return null
        return parseCurrentGameMode(res.stdout)
    }

    private fun parseCurrentGameMode(stdout: String): String? {
        if (stdout.isBlank()) return null
        val lower = stdout.lowercase(Locale.US)
        val currentModeRegex = Regex("current mode:\\s*([a-z0-9_]+)")
        currentModeRegex.find(lower)?.let { return it.groupValues[1] }

        val parenRegex = Regex("\\b(standard|performance|battery|unsupported|custom)\\s*\\(current\\)")
        parenRegex.find(lower)?.let { return it.groupValues[1] }

        return null
    }

    suspend fun boostGame(context: Context, item: SelectorAppItem): ThermalActionResult = withContext(Dispatchers.IO) {
        ShellExecutor.withOperationLease(context) {
            ThermalPolicyCoordinator.executionMutex.withLock {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUPPORTED,
                        message = "Android Game Manager requires Android 12 (API 31)+.",
                        isNowActive = false
                    )
                }
                if (!item.isGame) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUPPORTED,
                        message = "Unsupported: ${item.label} is not a CATEGORY_GAME application.",
                        isNowActive = false
                    )
                }

                val pkg = item.packageName
                val conflict = ThermalPolicyCoordinator.checkCrossFeatureConflict(
                    context,
                    pkg,
                    ThermalOwnerFeature.PER_GAME_MODE
                )
                if (conflict != null) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUCCESSFUL,
                        message = conflict,
                        isNowActive = false
                    )
                }

                val priv = ShellExecutor.detectProvider(context, forceRefreshRoot = true)
                if (priv == PrivilegeProvider.NONE) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.PERMISSION_REQUIRED,
                        message = "Root or Shizuku permission is required.",
                        isNowActive = false
                    )
                }

                val listModesBefore = ShellExecutor.executeCommand(context, listOf("cmd", "game", "list-modes", pkg))
                if (!listModesBefore.isExitSuccess) {
                    val err = listModesBefore.stderr.ifBlank { listModesBefore.stdout }
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUPPORTED,
                        message = "Game Manager rejected query for $pkg: $err",
                        isNowActive = false
                    )
                }

                val baselineMode = parseCurrentGameMode(listModesBefore.stdout) ?: "standard"
                val baselineConfig = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val cfgRes = ShellExecutor.executeCommand(context, listOf("cmd", "game", "list-configs", pkg))
                    if (cfgRes.isExitSuccess) cfgRes.stdout.take(500) else ""
                } else {
                    ""
                }

                if (baselineMode == "performance") {
                    val existingRec = ThermalPolicyCoordinator.getRecord(
                        context,
                        ThermalPolicyCoordinator.gameModeKey(pkg)
                    )
                    return@withLock if (existingRec != null) {
                        ThermalActionResult(
                            outcome = ThermalOutcome.SUCCESSFUL,
                            message = "Performance mode is already active for ${item.label}.",
                            isNowActive = true
                        )
                    } else {
                        ThermalActionResult(
                            outcome = ThermalOutcome.UNSUCCESSFUL,
                            message = "${item.label} is already in performance mode externally.",
                            isNowActive = false
                        )
                    }
                }

                val key = ThermalPolicyCoordinator.gameModeKey(pkg)
                val saved = ThermalPolicyCoordinator.beginInProgressRecord(
                    context = context,
                    record = ThermalOwnershipRecord(
                        resourceKey = key,
                        resourceType = ThermalResourceType.GAME_MODE,
                        ownerFeature = ThermalOwnerFeature.PER_GAME_MODE,
                        packageName = pkg,
                        baselineState = baselineMode,
                        baselineConfig = baselineConfig,
                        appliedState = "performance",
                        provider = priv.name,
                        status = ThermalRecordStatus.IN_PROGRESS,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                if (!saved) {
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.UNSUCCESSFUL,
                        message = "Failed to save baseline game snapshot.",
                        isNowActive = false
                    )
                }

                val userIdStr = ShellExecutor.getCurrentAndroidUserId().toString()
                val modeArgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    listOf("cmd", "game", "mode", "performance", "--user", userIdStr, pkg)
                } else {
                    listOf("cmd", "game", "mode", "performance", pkg)
                }
                var applyRes = ShellExecutor.executeCommand(context, modeArgs)
                var currentAfter = probeCurrentGameMode(context, pkg)

                if (currentAfter != "performance" &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                ) {
                    applyRes = ShellExecutor.executeCommand(
                        context,
                        listOf("cmd", "game", "set", "--mode", "performance", "--user", userIdStr, pkg)
                    )
                    currentAfter = probeCurrentGameMode(context, pkg)
                }

                val configsAfter = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val c = ShellExecutor.executeCommand(context, listOf("cmd", "game", "list-configs", pkg))
                    if (c.isExitSuccess) c.stdout.lowercase(Locale.US) else ""
                } else {
                    ""
                }

                val verified = applyRes.isExitSuccess && (
                    currentAfter == "performance" ||
                        configsAfter.contains("mode=2") ||
                        configsAfter.contains("mode=performance")
                    )

                if (verified) {
                    val usedPriv = if (applyRes.commandType == CommandType.ROOT) {
                        PrivilegeProvider.ROOT.name
                    } else {
                        PrivilegeProvider.SHIZUKU.name
                    }
                    ThermalPolicyCoordinator.markActiveRecord(context, key, "performance", usedPriv)
                    ThermalNotificationHelper.syncNotification(context)
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.SUCCESSFUL,
                        message = "Performance mode verified for ${item.label}.",
                        isNowActive = true
                    )
                }

                ThermalPolicyCoordinator.removeRecordIfOwned(context, key, ThermalOwnerFeature.PER_GAME_MODE)
                val errDetail = applyRes.stderr.ifBlank {
                    applyRes.stdout.ifBlank { "Device/game did not apply performance mode (mode=$currentAfter)" }
                }
                val outcome = if (!applyRes.isExitSuccess) {
                    if (ShellExecutor.detectProvider(context, forceRefreshRoot = true) == PrivilegeProvider.NONE) {
                        ThermalOutcome.PERMISSION_REQUIRED
                    } else {
                        ThermalOutcome.UNSUPPORTED
                    }
                } else {
                    ThermalOutcome.VERIFICATION_FAILED
                }
                ThermalActionResult(
                    outcome = outcome,
                    message = errDetail,
                    isNowActive = false
                )
            }
        }
    }

    suspend fun restoreGame(context: Context, packageName: String): ThermalActionResult = withContext(Dispatchers.IO) {
        ShellExecutor.withOperationLease(context) {
            ThermalPolicyCoordinator.executionMutex.withLock {
                restoreGameLocked(context, packageName)
            }
        }
    }

    suspend fun restoreAllPerGame(context: Context): ThermalActionResult = withContext(Dispatchers.IO) {
        ShellExecutor.withOperationLease(context) {
            ThermalPolicyCoordinator.executionMutex.withLock {
                val active = ThermalPolicyCoordinator.getActiveRecordsByFeature(
                    context,
                    ThermalOwnerFeature.PER_GAME_MODE
                )
                if (active.isEmpty()) {
                    ThermalNotificationHelper.syncNotification(context)
                    return@withLock ThermalActionResult(
                        outcome = ThermalOutcome.SUCCESSFUL,
                        message = "No active Per-Game boosts to restore.",
                        isNowActive = false
                    )
                }
                var okCount = 0
                var failCount = 0
                var lastMsg = ""
                for (rec in active) {
                    val r = restoreGameLocked(context, rec.packageName)
                    if (r.outcome == ThermalOutcome.SUCCESSFUL) {
                        okCount++
                    } else {
                        failCount++
                        lastMsg = r.message
                    }
                }
                ThermalNotificationHelper.syncNotification(context)
                if (failCount == 0) {
                    ThermalActionResult(
                        outcome = ThermalOutcome.SUCCESSFUL,
                        message = "Restored $okCount game boost(s).",
                        isNowActive = false
                    )
                } else {
                    ThermalActionResult(
                        outcome = ThermalOutcome.VERIFICATION_FAILED,
                        message = "Restored $okCount, failed $failCount: $lastMsg",
                        isNowActive = true
                    )
                }
            }
        }
    }

    private suspend fun restoreGameLocked(context: Context, packageName: String): ThermalActionResult {
        val key = ThermalPolicyCoordinator.gameModeKey(packageName)
        val rec = ThermalPolicyCoordinator.getRecord(context, key)
            ?: return ThermalActionResult(
                outcome = ThermalOutcome.SUCCESSFUL,
                message = "No active boost record for $packageName.",
                isNowActive = false
            )

        if (rec.ownerFeature != ThermalOwnerFeature.PER_GAME_MODE) {
            return ThermalActionResult(
                outcome = ThermalOutcome.UNSUCCESSFUL,
                message = "Ownership mismatch for $packageName.",
                isNowActive = true
            )
        }

        val snap = ShellExecutor.readPackageState(context, packageName)
        if (snap.presence == PackagePresence.NOT_INSTALLED) {
            ThermalPolicyCoordinator.removeRecordIfOwned(context, key, ThermalOwnerFeature.PER_GAME_MODE)
            ThermalNotificationHelper.syncNotification(context)
            return ThermalActionResult(
                outcome = ThermalOutcome.SUCCESSFUL,
                message = "$packageName was uninstalled; ownership cleaned up.",
                isNowActive = false
            )
        }

        val priv = ShellExecutor.detectProvider(context, forceRefreshRoot = true)
        if (priv == PrivilegeProvider.NONE) {
            return ThermalActionResult(
                outcome = ThermalOutcome.PERMISSION_REQUIRED,
                message = "Root or Shizuku permission required to restore $packageName.",
                isNowActive = true
            )
        }

        val targetRestoreMode = when (rec.baselineState) {
            "battery" -> "battery"
            "performance" -> "performance"
            else -> "standard"
        }
        val userIdStr = ShellExecutor.getCurrentAndroidUserId().toString()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && targetRestoreMode == "standard") {
            ShellExecutor.executeCommand(context, listOf("cmd", "game", "reset", "--user", userIdStr, packageName))
        }

        val modeArgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf("cmd", "game", "mode", targetRestoreMode, "--user", userIdStr, packageName)
        } else {
            listOf("cmd", "game", "mode", targetRestoreMode, packageName)
        }
        val res = ShellExecutor.executeCommand(context, modeArgs)
        val afterMode = probeCurrentGameMode(context, packageName)

        val verified = res.isExitSuccess && (afterMode == null || afterMode == targetRestoreMode || afterMode == "unsupported")
        return if (verified) {
            ThermalPolicyCoordinator.removeRecordIfOwned(context, key, ThermalOwnerFeature.PER_GAME_MODE)
            ThermalNotificationHelper.syncNotification(context)
            ThermalActionResult(
                outcome = ThermalOutcome.SUCCESSFUL,
                message = "Restored $packageName to $targetRestoreMode.",
                isNowActive = false
            )
        } else {
            ThermalActionResult(
                outcome = ThermalOutcome.VERIFICATION_FAILED,
                message = "Failed to verify restore of $packageName (mode=$afterMode).",
                isNowActive = true
            )
        }
    }
}
