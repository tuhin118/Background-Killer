package com.example.backgroundkiller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class FreezeCandidate(
    val appInfo: ApplicationInfo,
    val label: String,
    val isSystemCatalogEntry: Boolean
)

data class OperationUiState(
    val isRunning: Boolean = false,
    val isDone: Boolean = false,
    val jobType: OperationType? = null,
    val currentPackage: String = "",
    val currentAppName: String = "",
    val processedCount: Int = 0,
    val totalCount: Int = 0,
    val succeededCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0,
    val privilegeLost: Boolean = false,
    val statusMessage: String = "",
    val lastOutcomeEventId: Long = 0L,
    val lastOutcomeSuccess: Boolean = false,
    val lastOutcomePackage: String = ""
)

class AppOperationService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJobCoroutine: Job? = null

    companion object {
        const val ACTION_FREEZE = "com.example.backgroundkiller.action.FREEZE"
        const val ACTION_RESTORE_FREEZE = "com.example.backgroundkiller.action.RESTORE_FREEZE"
        const val ACTION_DISABLE = "com.example.backgroundkiller.action.DISABLE"
        const val ACTION_RESTORE_DISABLE = "com.example.backgroundkiller.action.RESTORE_DISABLE"
        const val ACTION_RESUME_JOB = "com.example.backgroundkiller.action.RESUME_JOB"
        const val ACTION_CANCEL = "com.example.backgroundkiller.action.CANCEL_OP"

        private const val CHANNEL_ID = "AppOperationChannel"
        private const val NOTIFICATION_ID = 1002
        private const val ABORTED_CORRUPT_JOB_ID = "ABORTED_CORRUPT_JOURNAL"

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        private val _uiState = MutableStateFlow(OperationUiState())
        val uiState: StateFlow<OperationUiState> = _uiState.asStateFlow()

        fun resetUiState() {
            if (!isServiceRunning) {
                _uiState.value = OperationUiState()
            }
        }

        fun getEligibleFreezeCandidates(context: Context): List<FreezeCandidate> {
            val pm = context.packageManager
            val protected = ProtectedPackages.getProtectedPackages(context)
            val apps = try {
                pm.getInstalledApplications(0)
            } catch (_: Throwable) {
                emptyList()
            }

            val deduped = LinkedHashMap<String, FreezeCandidate>(apps.size)
            for (app in apps) {
                val pkg = app.packageName ?: continue
                if (deduped.containsKey(pkg)) continue

                if (!ProtectedPackages.isValidPackageName(pkg)) continue
                if (ProtectedPackages.isHardBlockedAlias(pkg)) continue
                if (protected.contains(pkg)) continue
                if ((app.flags and ApplicationInfo.FLAG_PERSISTENT) != 0) continue
                if (!app.enabled) continue

                val isSystemOrUpdated = (app.flags and
                    (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0

                if (!isSystemOrUpdated) {
                    if (pm.getLaunchIntentForPackage(pkg) == null) continue
                    val label = try {
                        pm.getApplicationLabel(app).toString().trim().ifEmpty { pkg }
                    } catch (_: Throwable) {
                        pkg
                    }
                    deduped[pkg] = FreezeCandidate(
                        appInfo = app,
                        label = label,
                        isSystemCatalogEntry = false
                    )
                } else {
                    val catalogEntry = OemSystemAppCatalog.findEntry(pkg) ?: continue
                    val label = try {
                        pm.getApplicationLabel(app).toString().trim().ifEmpty { catalogEntry.defaultName }
                    } catch (_: Throwable) {
                        catalogEntry.defaultName
                    }
                    deduped[pkg] = FreezeCandidate(
                        appInfo = app,
                        label = label,
                        isSystemCatalogEntry = true
                    )
                }
            }

            return deduped.values.sortedWith(
                compareBy<FreezeCandidate>({ it.label.lowercase() }, { it.appInfo.packageName })
            )
        }

        fun getEligibleFreezeApps(context: Context): List<ApplicationInfo> {
            return getEligibleFreezeCandidates(context).map { it.appInfo }
        }

        fun getEligibleDisableApps(context: Context): List<ApplicationInfo> {
            val pm = context.packageManager
            val protected = ProtectedPackages.getProtectedPackages(context)
            val managedDisabled = OperationJournal.getManagedDisabledMap(context)

            val launcherPackages = HashSet<String>()
            try {
                val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val resolved = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_DISABLED_COMPONENTS)
                for (ri in resolved) {
                    ri.activityInfo?.packageName?.let { launcherPackages.add(it) }
                }
            } catch (_: Throwable) {
            }

            val apps = try {
                pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
            } catch (_: Throwable) {
                emptyList()
            }

            val deduped = LinkedHashMap<String, ApplicationInfo>(apps.size)
            for (app in apps) {
                val pkg = app.packageName ?: continue
                if (deduped.containsKey(pkg)) continue

                val isUserApp = (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                val isManaged = managedDisabled.containsKey(pkg)
                val isVisibleCandidate = launcherPackages.contains(pkg) || isManaged
                if (!isUserApp || !isVisibleCandidate) continue

                if (!isManaged) {
                    if (!ProtectedPackages.isValidPackageName(pkg)) continue
                    if (ProtectedPackages.isHardBlockedAlias(pkg)) continue
                    if (protected.contains(pkg)) continue
                    if ((app.flags and ApplicationInfo.FLAG_PERSISTENT) != 0) continue
                }

                deduped[pkg] = app
            }

            return deduped.values.sortedWith(
                compareBy<ApplicationInfo>(
                    {
                        try {
                            pm.getApplicationLabel(it).toString().lowercase()
                        } catch (_: Throwable) {
                            it.packageName.lowercase()
                        }
                    },
                    { it.packageName }
                )
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        createNotificationChannel()
        ShellExecutor.init(this)
        OperationJournal.migrateLegacyPrefsIfNeeded(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_CANCEL) {
            activeJobCoroutine?.cancel()
            stopSelfSafely()
            return START_NOT_STICKY
        }

        if (!startForegroundSafely("Preparing operation...")) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                statusMessage = "Failed to start foreground operation service"
            )
            stopSelfSafely()
            return START_NOT_STICKY
        }

        if (activeJobCoroutine?.isActive == true) {
            LogManager.addLog("> Operation already in progress.")
            return START_NOT_STICKY
        }

        activeJobCoroutine = serviceScope.launch {
            try {
                when (action) {
                    ACTION_FREEZE -> runFreezeJob()
                    ACTION_RESTORE_FREEZE -> runRestoreFreezeJob()
                    ACTION_DISABLE -> runDisableJob()
                    ACTION_RESTORE_DISABLE -> runRestoreDisableJob()
                    ACTION_RESUME_JOB -> runResumeInterruptedJob()
                    else -> {
                        _uiState.value = OperationUiState(
                            isRunning = false,
                            isDone = true,
                            statusMessage = "Unknown operation action"
                        )
                    }
                }
            } finally {
                stopSelfSafely()
            }
        }

        return START_NOT_STICKY
    }

    private suspend fun runFreezeJob() {
        if (OperationJournal.isJournalLockedDueToCorruption()) {
            reportJournalHalted(OperationType.FREEZE)
            return
        }

        val provider = ShellExecutor.detectProvider(this, forceRefreshRoot = true)
        if (provider == PrivilegeProvider.NONE) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.FREEZE,
                privilegeLost = true,
                statusMessage = "Error: Root or Shizuku permission is required"
            )
            LogManager.addLog("> Error: Freeze aborted. Neither Root nor Shizuku available.")
            return
        }

        val whitelist = HashSet(
            getSharedPreferences("FreezePrefs", Context.MODE_PRIVATE)
                .getStringSet("freeze_whitelist", emptySet()) ?: emptySet()
        )
        val candidates = getEligibleFreezeCandidates(this).filter { !whitelist.contains(it.appInfo.packageName) }

        if (candidates.isEmpty()) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.FREEZE,
                statusMessage = "No eligible apps to freeze"
            )
            LogManager.addLog("> No eligible apps to freeze.")
            return
        }

        val journalItems = candidates.mapNotNull { candidate ->
            val pkg = candidate.appInfo.packageName
            val snap = ShellExecutor.readPackageState(this, pkg)
            if (snap.presence == PackagePresence.NOT_INSTALLED) {
                null
            } else {
                JournalItem(
                    packageName = pkg,
                    targetOp = OperationType.FREEZE,
                    status = ItemOpStatus.PENDING,
                    originalSuspended = snap.suspended,
                    originalEnabledSetting = snap.enabledSetting,
                    error = ""
                )
            }
        }

        if (journalItems.isEmpty()) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.FREEZE,
                statusMessage = "No eligible installed apps to freeze"
            )
            return
        }

        val job = OperationJournal.startNewJob(this, OperationType.FREEZE, provider, journalItems)
        executeJobRecord(job)
    }

    private suspend fun runRestoreFreezeJob() {
        val managed = OperationJournal.getManagedFrozenMap(this)
        if (OperationJournal.isJournalLockedDueToCorruption()) {
            reportJournalHalted(OperationType.RESTORE_FREEZE)
            return
        }
        if (managed.isEmpty()) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.RESTORE_FREEZE,
                statusMessage = "No managed frozen apps to restore"
            )
            LogManager.addLog("> No managed frozen apps to restore.")
            return
        }

        val provider = ShellExecutor.detectProvider(this, forceRefreshRoot = true)
        if (provider == PrivilegeProvider.NONE) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.RESTORE_FREEZE,
                privilegeLost = true,
                statusMessage = "Error: Root or Shizuku required to restore (saved records preserved)"
            )
            LogManager.addLog("> Error: Restore aborted. Saved frozen list preserved.")
            return
        }

        val journalItems = managed.values.map { rec ->
            JournalItem(
                packageName = rec.packageName,
                targetOp = OperationType.RESTORE_FREEZE,
                status = ItemOpStatus.PENDING,
                originalSuspended = rec.originalSuspended,
                originalEnabledSetting = rec.originalEnabledSetting,
                error = ""
            )
        }

        val job = OperationJournal.startNewJob(this, OperationType.RESTORE_FREEZE, provider, journalItems)
        executeJobRecord(job)
    }

    private suspend fun runDisableJob() {
        if (OperationJournal.isJournalLockedDueToCorruption()) {
            reportJournalHalted(OperationType.DISABLE)
            return
        }

        val provider = ShellExecutor.detectProvider(this, forceRefreshRoot = true)
        if (provider == PrivilegeProvider.NONE) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.DISABLE,
                privilegeLost = true,
                statusMessage = "Error: Root or Shizuku permission is required"
            )
            LogManager.addLog("> Error: Disable aborted. Neither Root nor Shizuku available.")
            return
        }

        val blacklist = HashSet(
            getSharedPreferences("DisablePrefs", Context.MODE_PRIVATE)
                .getStringSet("disable_blacklist", emptySet()) ?: emptySet()
        )
        val candidates = getEligibleDisableApps(this).filter { blacklist.contains(it.packageName) }

        if (candidates.isEmpty()) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.DISABLE,
                statusMessage = "No selected apps to disable"
            )
            LogManager.addLog("> No selected apps to disable.")
            return
        }

        val journalItems = candidates.mapNotNull { app ->
            val snap = ShellExecutor.readPackageState(this, app.packageName)
            if (snap.presence == PackagePresence.NOT_INSTALLED) {
                null
            } else {
                JournalItem(
                    packageName = app.packageName,
                    targetOp = OperationType.DISABLE,
                    status = ItemOpStatus.PENDING,
                    originalSuspended = snap.suspended,
                    originalEnabledSetting = snap.enabledSetting,
                    error = ""
                )
            }
        }

        if (journalItems.isEmpty()) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.DISABLE,
                statusMessage = "No eligible installed apps to disable"
            )
            return
        }

        val job = OperationJournal.startNewJob(this, OperationType.DISABLE, provider, journalItems)
        executeJobRecord(job)
    }

    private suspend fun runRestoreDisableJob() {
        val managed = OperationJournal.getManagedDisabledMap(this)
        if (OperationJournal.isJournalLockedDueToCorruption()) {
            reportJournalHalted(OperationType.RESTORE_DISABLE)
            return
        }
        if (managed.isEmpty()) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.RESTORE_DISABLE,
                statusMessage = "No managed disabled apps to restore"
            )
            LogManager.addLog("> No managed disabled apps to restore.")
            return
        }

        val provider = ShellExecutor.detectProvider(this, forceRefreshRoot = true)
        if (provider == PrivilegeProvider.NONE) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = OperationType.RESTORE_DISABLE,
                privilegeLost = true,
                statusMessage = "Error: Root or Shizuku required to restore (saved records preserved)"
            )
            LogManager.addLog("> Error: Restore aborted. Saved disabled list preserved.")
            return
        }

        val journalItems = managed.values.map { rec ->
            JournalItem(
                packageName = rec.packageName,
                targetOp = OperationType.RESTORE_DISABLE,
                status = ItemOpStatus.PENDING,
                originalSuspended = rec.originalSuspended,
                originalEnabledSetting = rec.originalEnabledSetting,
                error = ""
            )
        }

        val job = OperationJournal.startNewJob(this, OperationType.RESTORE_DISABLE, provider, journalItems)
        executeJobRecord(job)
    }

    private suspend fun runResumeInterruptedJob() {
        val job = OperationJournal.getActiveJob(this)
        if (OperationJournal.isJournalLockedDueToCorruption()) {
            reportJournalHalted(job?.jobType)
            return
        }
        if (job == null) {
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                statusMessage = "No interrupted job found"
            )
            return
        }

        val provider = ShellExecutor.detectProvider(this, forceRefreshRoot = true)
        if (provider == PrivilegeProvider.NONE) {
            OperationJournal.setJobStatus(this, job.jobId, JobStatus.PAUSED_NO_PRIVILEGE)
            _uiState.value = OperationUiState(
                isRunning = false,
                isDone = true,
                jobType = job.jobType,
                privilegeLost = true,
                statusMessage = "Connect Root or Shizuku to resume interrupted job"
            )
            return
        }

        OperationJournal.setJobStatus(this, job.jobId, JobStatus.RUNNING)
        executeJobRecord(job)
    }

    private fun reportJournalHalted(jobType: OperationType?) {
        val msg = "Operation halted safely: Journal corruption or atomic commit failure detected."
        _uiState.value = OperationUiState(
            isRunning = false,
            isDone = true,
            jobType = jobType,
            failedCount = 1,
            statusMessage = msg
        )
        LogManager.addLog("> Error: $msg")
    }

    private suspend fun executeJobRecord(job: ActiveJobRecord) {
        if (OperationJournal.isJournalLockedDueToCorruption() || job.jobId == ABORTED_CORRUPT_JOB_ID) {
            reportJournalHalted(job.jobType)
            return
        }

        val pm = packageManager
        val total = job.items.size
        var processed = job.items.count { it.status != ItemOpStatus.PENDING }
        var succeeded = job.items.count { it.status == ItemOpStatus.SUCCEEDED }
        var skipped = job.items.count { it.status == ItemOpStatus.SKIPPED }
        var failed = job.items.count { it.status == ItemOpStatus.FAILED }
        var privilegeLost = false
        var outcomeEventSeq = _uiState.value.lastOutcomeEventId

        _uiState.value = OperationUiState(
            isRunning = true,
            isDone = false,
            jobType = job.jobType,
            processedCount = processed,
            totalCount = total,
            succeededCount = succeeded,
            skippedCount = skipped,
            failedCount = failed,
            statusMessage = "Starting ${job.jobType.name}...",
            lastOutcomeEventId = outcomeEventSeq,
            lastOutcomeSuccess = false,
            lastOutcomePackage = ""
        )

        for (item in job.items) {
            if (item.status != ItemOpStatus.PENDING) continue

            val appName = try {
                val info = pm.getApplicationInfo(item.packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
                pm.getApplicationLabel(info).toString()
            } catch (_: Throwable) {
                item.packageName
            }

            _uiState.value = _uiState.value.copy(
                currentPackage = item.packageName,
                currentAppName = appName,
                processedCount = processed,
                statusMessage = "${job.jobType.name}: $appName"
            )
            updateNotification("${job.jobType.name}: $appName (${processed + 1}/$total)")

            val currentSnap = ShellExecutor.readPackageState(this, item.packageName)

            if (currentSnap.presence == PackagePresence.UNKNOWN) {
                failed++
                processed++
                outcomeEventSeq++
                val msg = "Package state unknown for ${item.packageName}: ${currentSnap.errorMessage}; ownership preserved"
                OperationJournal.updateJobItemResult(
                    context = this,
                    jobId = job.jobId,
                    packageName = item.packageName,
                    newStatus = ItemOpStatus.FAILED,
                    error = msg
                )
                LogManager.addLog("> Failed: $msg")
                _uiState.value = _uiState.value.copy(
                    processedCount = processed,
                    failedCount = failed,
                    lastOutcomeEventId = outcomeEventSeq,
                    lastOutcomeSuccess = false,
                    lastOutcomePackage = item.packageName
                )
                continue
            }

            if (currentSnap.presence == PackagePresence.NOT_INSTALLED) {
                skipped++
                processed++
                outcomeEventSeq++
                val isRestore = job.jobType == OperationType.RESTORE_FREEZE ||
                    job.jobType == OperationType.RESTORE_DISABLE
                val msg = "Package not installed (uninstalled): ${item.packageName}"
                OperationJournal.updateJobItemResult(
                    context = this,
                    jobId = job.jobId,
                    packageName = item.packageName,
                    newStatus = ItemOpStatus.SKIPPED,
                    error = msg,
                    removeUninstalledFromManaged = isRestore
                )
                LogManager.addLog("> Skipped: $msg")
                _uiState.value = _uiState.value.copy(
                    processedCount = processed,
                    skippedCount = skipped,
                    lastOutcomeEventId = outcomeEventSeq,
                    lastOutcomeSuccess = false,
                    lastOutcomePackage = item.packageName
                )
                continue
            }

            val alreadyMatchesTarget = when (job.jobType) {
                OperationType.FREEZE -> currentSnap.suspended && !item.originalSuspended
                OperationType.DISABLE -> !currentSnap.isEnabled &&
                    (item.originalEnabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ||
                        item.originalEnabledSetting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
                OperationType.RESTORE_FREEZE -> !item.originalSuspended && !currentSnap.suspended
                OperationType.RESTORE_DISABLE ->
                    (item.originalEnabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ||
                        item.originalEnabledSetting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) &&
                        currentSnap.isEnabled &&
                        currentSnap.enabledSetting == item.originalEnabledSetting
            }

            if (alreadyMatchesTarget) {
                val provider = ShellExecutor.detectProvider(this)
                OperationJournal.updateJobItemResult(
                    context = this,
                    jobId = job.jobId,
                    packageName = item.packageName,
                    newStatus = ItemOpStatus.SUCCEEDED,
                    providerUsed = provider,
                    originalSuspended = item.originalSuspended,
                    originalEnabledSetting = item.originalEnabledSetting
                )
                succeeded++
                processed++
                outcomeEventSeq++
                _uiState.value = _uiState.value.copy(
                    processedCount = processed,
                    succeededCount = succeeded,
                    lastOutcomeEventId = outcomeEventSeq,
                    lastOutcomeSuccess = true,
                    lastOutcomePackage = item.packageName
                )
                continue
            }

            val result = when (job.jobType) {
                OperationType.FREEZE -> ShellExecutor.freezePackage(this, item.packageName)
                OperationType.DISABLE -> ShellExecutor.disablePackage(this, item.packageName)
                OperationType.RESTORE_FREEZE -> ShellExecutor.restoreSuspendedPackage(
                    this,
                    item.packageName,
                    item.originalSuspended
                )
                OperationType.RESTORE_DISABLE -> ShellExecutor.restoreDisabledPackage(
                    this,
                    item.packageName,
                    item.originalEnabledSetting
                )
            }

            if (result.privilegeLost) {
                privilegeLost = true
                outcomeEventSeq++
                OperationJournal.setJobStatus(this, job.jobId, JobStatus.PAUSED_NO_PRIVILEGE)
                LogManager.addLog("> Privilege connection lost. Job paused safely.")
                _uiState.value = _uiState.value.copy(
                    lastOutcomeEventId = outcomeEventSeq,
                    lastOutcomeSuccess = false,
                    lastOutcomePackage = item.packageName
                )
                break
            }

            processed++
            outcomeEventSeq++
            var itemVerifiedSuccess = false

            if (result.stateUnknown) {
                failed++
                OperationJournal.updateJobItemResult(
                    context = this,
                    jobId = job.jobId,
                    packageName = item.packageName,
                    newStatus = ItemOpStatus.FAILED,
                    error = result.message
                )
                LogManager.addLog("> Failed: ${result.message}")
            } else if (result.packageNotInstalled) {
                skipped++
                val isRestore = job.jobType == OperationType.RESTORE_FREEZE ||
                    job.jobType == OperationType.RESTORE_DISABLE
                OperationJournal.updateJobItemResult(
                    context = this,
                    jobId = job.jobId,
                    packageName = item.packageName,
                    newStatus = ItemOpStatus.SKIPPED,
                    error = result.message,
                    removeUninstalledFromManaged = isRestore
                )
                LogManager.addLog("> Skipped: ${result.message}")
            } else if (result.skippedAlreadyInState || result.blockedByPolicy) {
                skipped++
                OperationJournal.updateJobItemResult(
                    context = this,
                    jobId = job.jobId,
                    packageName = item.packageName,
                    newStatus = ItemOpStatus.SKIPPED,
                    error = result.message
                )
            } else if (result.success) {
                succeeded++
                itemVerifiedSuccess = true
                OperationJournal.updateJobItemResult(
                    context = this,
                    jobId = job.jobId,
                    packageName = item.packageName,
                    newStatus = ItemOpStatus.SUCCEEDED,
                    providerUsed = result.providerUsed,
                    originalSuspended = item.originalSuspended,
                    originalEnabledSetting = item.originalEnabledSetting
                )
            } else {
                failed++
                OperationJournal.updateJobItemResult(
                    context = this,
                    jobId = job.jobId,
                    packageName = item.packageName,
                    newStatus = ItemOpStatus.FAILED,
                    error = result.message
                )
                LogManager.addLog("> Failed: ${result.message}")
            }

            _uiState.value = _uiState.value.copy(
                processedCount = processed,
                succeededCount = succeeded,
                skippedCount = skipped,
                failedCount = failed,
                lastOutcomeEventId = outcomeEventSeq,
                lastOutcomeSuccess = itemVerifiedSuccess,
                lastOutcomePackage = item.packageName
            )
        }

        if (!privilegeLost) {
            OperationJournal.setJobStatus(this, job.jobId, JobStatus.COMPLETED)
            if (failed == 0) {
                OperationJournal.clearActiveJob(this)
            }
        }

        val summary = when {
            privilegeLost -> "Paused: Privilege lost (Done $succeeded, Pending ${total - processed})"
            failed > 0 && succeeded == 0 -> "Operation failed ($failed failed, $skipped skipped)"
            failed > 0 -> "Completed with errors ($succeeded ok, $skipped skipped, $failed failed)"
            else -> "Completed ($succeeded ok, $skipped skipped)"
        }

        _uiState.value = _uiState.value.copy(
            isRunning = false,
            isDone = true,
            processedCount = processed,
            succeededCount = succeeded,
            skippedCount = skipped,
            failedCount = failed,
            privilegeLost = privilegeLost,
            statusMessage = summary
        )
        LogManager.addLog("> ${job.jobType.name}: $summary")
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "App Operations",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Background Killer Operation")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Throwable) {
        }
    }

    private fun startForegroundSafely(text: String): Boolean {
        return try {
            val notification = buildNotification(text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun stopSelfSafely() {
        isServiceRunning = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {
        }
        stopSelf()
    }

    override fun onDestroy() {
        isServiceRunning = false
        activeJobCoroutine?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
