package com.example.backgroundkiller

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class UpdateMetadata(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val apkSizeBytes: Long,
    val minSdk: Int,
    val releaseNotes: String,
    val publishedAt: String
)

sealed class UpdateUiState {
    data class Idle(
        val currentVersion: String,
        val currentVersionCode: Long,
        val lastCheckedMs: Long
    ) : UpdateUiState()

    data object Checking : UpdateUiState()

    data class UpToDate(
        val currentVersion: String,
        val currentVersionCode: Long,
        val checkedAtMs: Long
    ) : UpdateUiState()

    data class Available(
        val metadata: UpdateMetadata,
        val currentVersion: String,
        val currentVersionCode: Long
    ) : UpdateUiState()

    data class Downloading(
        val metadata: UpdateMetadata,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val progressPercent: Int
    ) : UpdateUiState()

    data class Verifying(
        val metadata: UpdateMetadata,
        val stage: String
    ) : UpdateUiState()

    data class ReadyToInstall(
        val metadata: UpdateMetadata,
        val apkFile: File
    ) : UpdateUiState()

    data class DeferredByOperation(
        val metadata: UpdateMetadata,
        val apkFile: File,
        val reason: String
    ) : UpdateUiState()

    data class PermissionRequired(
        val metadata: UpdateMetadata,
        val apkFile: File
    ) : UpdateUiState()

    data class InstallerLaunched(
        val metadata: UpdateMetadata,
        val apkFile: File
    ) : UpdateUiState()

    data class Error(
        val message: String,
        val canRetryDownload: Boolean = false,
        val metadata: UpdateMetadata? = null
    ) : UpdateUiState()
}

object UpdateChecker {

    class RequestCancelToken {
        private val lock = Any()

        @Volatile
        private var cancelled: Boolean = false

        private var currentConnection: HttpURLConnection? = null

        fun isCancelled(): Boolean = cancelled

        fun attachConnection(conn: HttpURLConnection): Boolean {
            synchronized(lock) {
                if (cancelled) {
                    return false
                }
                currentConnection = conn
                return true
            }
        }

        fun detachConnection(conn: HttpURLConnection?) {
            if (conn == null) return
            synchronized(lock) {
                if (currentConnection === conn) {
                    currentConnection = null
                }
            }
        }

        fun cancel() {
            val connToClose: HttpURLConnection?
            synchronized(lock) {
                cancelled = true
                connToClose = currentConnection
                currentConnection = null
            }
            disconnectQuietlyAsync(connToClose)
        }
    }

    private const val METADATA_URL =
        "https://github.com/tuhin118/Background-Killer-App/releases/latest/download/update.json"

    private const val PREFS_NAME = "UpdatePrefs"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_PENDING_VERSION_CODE = "pending_install_version_code"

    private const val UPDATES_SUBDIR = "updates"
    private const val TMP_APK_NAME = "update.apk.tmp"
    private const val VERIFIED_APK_NAME = "verified_update.apk"

    private const val CHECK_INTERVAL_24H_MS = 24L * 60L * 60L * 1000L
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val METADATA_READ_TIMEOUT_MS = 10_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private const val MAX_METADATA_BYTES = 128 * 1024
    private const val MAX_APK_BYTES = 200L * 1024L * 1024L
    private const val STORAGE_MARGIN_BYTES = 30L * 1024L * 1024L

    private val sha256Regex = Regex("^[a-fA-F0-9]{64}$")

    private val allowedGitHubHosts = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
        "raw.githubusercontent.com"
    )

    private val lifecycleLock = Any()
    private val checkGeneration = AtomicLong(0L)
    private val downloadGeneration = AtomicLong(0L)

    private var activeForegroundCheckToken: RequestCancelToken? = null
    private var activeDownloadToken: RequestCancelToken? = null
    private var activeDownloadMetadata: UpdateMetadata? = null

    @Volatile
    private var initialized = false

    private val _uiState = MutableStateFlow<UpdateUiState>(
        UpdateUiState.Idle(currentVersion = "1.0.0", currentVersionCode = 1L, lastCheckedMs = 0L)
    )
    val uiState: StateFlow<UpdateUiState> = _uiState.asStateFlow()

    fun init(context: Context) {
        val appCtx = context.applicationContext
        cleanupStaleUpdatesIfInstalled(appCtx)
        UpdateCheckJobService.schedulePeriodic(appCtx)

        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    val currentState = _uiState.value
                    if (currentState is UpdateUiState.Idle) {
                        _uiState.value = UpdateUiState.Idle(
                            currentVersion = getCurrentVersion(appCtx),
                            currentVersionCode = getCurrentVersionCode(appCtx),
                            lastCheckedMs = getLastCheckedMs(appCtx)
                        )
                    }
                    initialized = true
                }
            }
        }
    }

    fun checkOnAppLaunchIfDue(context: Context) {
        val appCtx = context.applicationContext
        init(appCtx)
        val now = System.currentTimeMillis()
        val lastCheck = getLastCheckedMs(appCtx)
        if (now - lastCheck >= CHECK_INTERVAL_24H_MS) {
            checkForUpdate(appCtx, manual = false)
        }
    }

    fun checkBlockingForBackgroundJob(
        context: Context,
        cancelToken: RequestCancelToken
    ): UpdateMetadata? {
        val appCtx = context.applicationContext
        init(appCtx)
        if (cancelToken.isCancelled()) return null
        if (!isNetworkAvailable(appCtx)) return null

        return try {
            val outcome = fetchAndValidateMetadata(
                context = appCtx,
                cancelToken = cancelToken
            )
            if (cancelToken.isCancelled()) {
                return null
            }
            if (outcome.metadata != null) {
                saveLastCheckedMs(appCtx, System.currentTimeMillis())
                val currentVer = getCurrentVersion(appCtx)
                val currentCode = getCurrentVersionCode(appCtx)
                synchronized(lifecycleLock) {
                    val downloadActive = activeDownloadToken != null
                    val currentUi = _uiState.value
                    if (!cancelToken.isCancelled() && !downloadActive &&
                        (currentUi is UpdateUiState.Idle || currentUi is UpdateUiState.UpToDate)
                    ) {
                        _uiState.value = UpdateUiState.Available(outcome.metadata, currentVer, currentCode)
                    }
                }
                outcome.metadata
            } else {
                if (outcome.reachedServer && !cancelToken.isCancelled()) {
                    saveLastCheckedMs(appCtx, System.currentTimeMillis())
                }
                null
            }
        } finally {
            cancelToken.cancel()
        }
    }

    fun checkForUpdate(context: Context, manual: Boolean) {
        val appCtx = context.applicationContext
        init(appCtx)

        if (!isNetworkAvailable(appCtx)) {
            synchronized(lifecycleLock) {
                if (manual && activeDownloadToken == null) {
                    _uiState.value = UpdateUiState.Error("No internet connection.")
                }
            }
            return
        }

        val myGen: Long
        val token = RequestCancelToken()
        val previousToken: RequestCancelToken?

        synchronized(lifecycleLock) {
            if (activeDownloadToken != null) return
            if (!manual && activeForegroundCheckToken != null) return

            myGen = checkGeneration.incrementAndGet()
            previousToken = activeForegroundCheckToken
            activeForegroundCheckToken = token
            if (manual) {
                _uiState.value = UpdateUiState.Checking
            }
        }
        previousToken?.cancel()

        val worker = Thread {
            try {
                val outcome = fetchAndValidateMetadata(
                    context = appCtx,
                    cancelToken = token
                )
                val now = System.currentTimeMillis()
                val currentVer = getCurrentVersion(appCtx)
                val currentCode = getCurrentVersionCode(appCtx)

                synchronized(lifecycleLock) {
                    if (token.isCancelled() ||
                        checkGeneration.get() != myGen ||
                        activeForegroundCheckToken !== token ||
                        activeDownloadToken != null
                    ) {
                        return@Thread
                    }
                    val currentUi = _uiState.value
                    val canUpdateUi = manual ||
                        currentUi is UpdateUiState.Idle ||
                        currentUi is UpdateUiState.Checking ||
                        currentUi is UpdateUiState.UpToDate

                    if (!canUpdateUi) return@Thread

                    if (outcome.metadata != null) {
                        saveLastCheckedMs(appCtx, now)
                        LogManager.logCommand(
                            command = "UPDATE_CHECK",
                            success = true,
                            type = CommandType.APP_API,
                            result = "Update available: v${outcome.metadata.versionName} (${outcome.metadata.versionCode})"
                        )
                        _uiState.value = UpdateUiState.Available(
                            metadata = outcome.metadata,
                            currentVersion = currentVer,
                            currentVersionCode = currentCode
                        )
                    } else if (outcome.upToDate) {
                        saveLastCheckedMs(appCtx, now)
                        LogManager.logCommand(
                            command = "UPDATE_CHECK",
                            success = true,
                            type = CommandType.APP_API,
                            result = "Up to date (v$currentVer)"
                        )
                        if (manual || currentUi is UpdateUiState.Checking) {
                            _uiState.value = UpdateUiState.UpToDate(
                                currentVersion = currentVer,
                                currentVersionCode = currentCode,
                                checkedAtMs = now
                            )
                        }
                    } else {
                        val errMsg = outcome.errorMessage ?: "Unable to verify update metadata."
                        LogManager.logCommand(
                            command = "UPDATE_CHECK",
                            success = false,
                            type = CommandType.APP_API,
                            result = errMsg
                        )
                        if (manual) {
                            _uiState.value = UpdateUiState.Error(errMsg)
                        }
                    }
                }
            } catch (t: Throwable) {
                synchronized(lifecycleLock) {
                    if (!token.isCancelled() &&
                        checkGeneration.get() == myGen &&
                        activeForegroundCheckToken === token &&
                        activeDownloadToken == null &&
                        manual
                    ) {
                        _uiState.value = UpdateUiState.Error(t.message ?: "Update check error")
                    }
                }
            } finally {
                token.cancel()
                synchronized(lifecycleLock) {
                    if (activeForegroundCheckToken === token) {
                        activeForegroundCheckToken = null
                    }
                }
            }
        }
        worker.isDaemon = true
        worker.start()
    }

    fun startDownloadAndVerify(context: Context, metadata: UpdateMetadata) {
        val appCtx = context.applicationContext
        init(appCtx)

        val token = RequestCancelToken()
        val myDownloadGen: Long
        val staleCheckToken: RequestCancelToken?

        // Atomic active-download check + validation + generation assignment under lifecycleLock
        synchronized(lifecycleLock) {
            if (activeDownloadToken != null) {
                return
            }

            val conflict = getOperationConflictReason(appCtx)
            if (conflict != null) {
                _uiState.value = UpdateUiState.Error(
                    message = "Download blocked: $conflict",
                    canRetryDownload = true,
                    metadata = metadata
                )
                return
            }

            if (!isNetworkAvailable(appCtx)) {
                _uiState.value = UpdateUiState.Error(
                    message = "No internet connection.",
                    canRetryDownload = true,
                    metadata = metadata
                )
                return
            }

            if (!isAllowedGitHubHttpsUrl(metadata.apkUrl)) {
                _uiState.value = UpdateUiState.Error(
                    message = "Blocked untrusted or non-HTTPS APK URL.",
                    canRetryDownload = false,
                    metadata = metadata
                )
                return
            }

            myDownloadGen = downloadGeneration.incrementAndGet()
            activeDownloadToken = token
            activeDownloadMetadata = metadata
            staleCheckToken = activeForegroundCheckToken
            activeForegroundCheckToken = null
            checkGeneration.incrementAndGet()

            _uiState.value = UpdateUiState.Downloading(
                metadata = metadata,
                downloadedBytes = 0L,
                totalBytes = metadata.apkSizeBytes,
                progressPercent = 0
            )
        }
        staleCheckToken?.cancel()

        val worker = Thread {
            val updatesDir = getUpdatesDir(appCtx)
            val tmpFile = File(updatesDir, TMP_APK_NAME)
            val verifiedFile = File(updatesDir, VERIFIED_APK_NAME)
            var connection: HttpURLConnection? = null
            try {
                val requiredBytes = (metadata.apkSizeBytes * 2L) + STORAGE_MARGIN_BYTES
                val availableBytes = getAvailableBytes(updatesDir)
                if (availableBytes < requiredBytes) {
                    val needMb = formatMb(requiredBytes)
                    val freeMb = formatMb(availableBytes)
                    publishDownloadState(token, myDownloadGen) {
                        UpdateUiState.Error(
                            message = "Insufficient storage space (need $needMb, available $freeMb).",
                            canRetryDownload = false,
                            metadata = metadata
                        )
                    }
                    return@Thread
                }

                deleteFileQuietly(tmpFile)
                deleteFileQuietly(verifiedFile)

                val openResult = openRedirectValidatedConnection(
                    initialUrl = metadata.apkUrl,
                    readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
                    acceptHeader = "application/vnd.android.package-archive, application/octet-stream",
                    cancelToken = token
                )
                connection = openResult.connection
                if (token.isCancelled() || downloadGeneration.get() != myDownloadGen) {
                    throw IOException("Download cancelled")
                }
                if (connection == null) {
                    publishDownloadState(token, myDownloadGen) {
                        UpdateUiState.Error(
                            message = openResult.errorMessage ?: "Failed to connect to download server.",
                            canRetryDownload = true,
                            metadata = metadata
                        )
                    }
                    return@Thread
                }

                val contentType = (connection.contentType ?: "").lowercase(Locale.US)
                if (contentType.contains("text/html")) {
                    publishDownloadState(token, myDownloadGen) {
                        UpdateUiState.Error(
                            message = "Invalid server response (HTML received instead of APK).",
                            canRetryDownload = true,
                            metadata = metadata
                        )
                    }
                    return@Thread
                }

                val contentLength = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    connection.contentLengthLong
                } else {
                    connection.contentLength.toLong()
                }
                if (contentLength > 0L && contentLength != metadata.apkSizeBytes) {
                    publishDownloadState(token, myDownloadGen) {
                        UpdateUiState.Error(
                            message = "Download size mismatch against metadata.",
                            canRetryDownload = false,
                            metadata = metadata
                        )
                    }
                    return@Thread
                }

                var totalRead = 0L
                var lastProgressEmit = -1
                connection.inputStream.use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (token.isCancelled() || downloadGeneration.get() != myDownloadGen) {
                                throw IOException("Download cancelled")
                            }
                            val bytesRead = input.read(buffer)
                            if (bytesRead == -1) break
                            totalRead += bytesRead
                            if (totalRead > metadata.apkSizeBytes || totalRead > MAX_APK_BYTES) {
                                throw IOException("Downloaded file exceeded expected APK size")
                            }
                            output.write(buffer, 0, bytesRead)

                            val pct = ((totalRead * 100L) / metadata.apkSizeBytes).toInt().coerceIn(0, 100)
                            if (pct != lastProgressEmit) {
                                lastProgressEmit = pct
                                publishDownloadState(token, myDownloadGen) {
                                    UpdateUiState.Downloading(
                                        metadata = metadata,
                                        downloadedBytes = totalRead,
                                        totalBytes = metadata.apkSizeBytes,
                                        progressPercent = pct
                                    )
                                }
                            }
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }

                if (token.isCancelled() || downloadGeneration.get() != myDownloadGen) {
                    throw IOException("Download cancelled")
                }

                if (totalRead != metadata.apkSizeBytes) {
                    deleteFileQuietly(tmpFile)
                    publishDownloadState(token, myDownloadGen) {
                        UpdateUiState.Error(
                            message = "Download incomplete ($totalRead / ${metadata.apkSizeBytes} bytes).",
                            canRetryDownload = true,
                            metadata = metadata
                        )
                    }
                    return@Thread
                }

                publishDownloadState(token, myDownloadGen) {
                    UpdateUiState.Verifying(metadata, "Verifying SHA-256 checksum...")
                }
                val actualSha256 = computeFileSha256(tmpFile)
                if (token.isCancelled() || downloadGeneration.get() != myDownloadGen) {
                    throw IOException("Download cancelled")
                }
                if (!actualSha256.equals(metadata.sha256, ignoreCase = true)) {
                    deleteFileQuietly(tmpFile)
                    LogManager.logCommand("UPDATE_VERIFY", false, CommandType.APP_API, "SHA-256 mismatch")
                    publishDownloadState(token, myDownloadGen) {
                        UpdateUiState.Error(
                            message = "Security check failed: SHA-256 checksum mismatch.",
                            canRetryDownload = false,
                            metadata = metadata
                        )
                    }
                    return@Thread
                }

                publishDownloadState(token, myDownloadGen) {
                    UpdateUiState.Verifying(metadata, "Verifying APK package and signature...")
                }
                val securityError = verifyDownloadedApkSecurity(appCtx, tmpFile, metadata)
                if (token.isCancelled() || downloadGeneration.get() != myDownloadGen) {
                    throw IOException("Download cancelled")
                }
                if (securityError != null) {
                    deleteFileQuietly(tmpFile)
                    LogManager.logCommand("UPDATE_VERIFY", false, CommandType.APP_API, securityError)
                    publishDownloadState(token, myDownloadGen) {
                        UpdateUiState.Error(
                            message = securityError,
                            canRetryDownload = false,
                            metadata = metadata
                        )
                    }
                    return@Thread
                }

                if (!tmpFile.renameTo(verifiedFile)) {
                    deleteFileQuietly(tmpFile)
                    publishDownloadState(token, myDownloadGen) {
                        UpdateUiState.Error(
                            message = "Failed to finalize verified update file.",
                            canRetryDownload = true,
                            metadata = metadata
                        )
                    }
                    return@Thread
                }

                if (token.isCancelled() || downloadGeneration.get() != myDownloadGen) {
                    deleteFileQuietly(verifiedFile)
                    throw IOException("Download cancelled")
                }

                LogManager.logCommand(
                    command = "UPDATE_VERIFY",
                    success = true,
                    type = CommandType.APP_API,
                    result = "Verified v${metadata.versionName} (${metadata.versionCode})"
                )

                val postConflict = getOperationConflictReason(appCtx)
                publishDownloadState(token, myDownloadGen) {
                    if (postConflict != null) {
                        UpdateUiState.DeferredByOperation(
                            metadata = metadata,
                            apkFile = verifiedFile,
                            reason = postConflict
                        )
                    } else {
                        UpdateUiState.ReadyToInstall(
                            metadata = metadata,
                            apkFile = verifiedFile
                        )
                    }
                }
            } catch (t: Throwable) {
                deleteFileQuietly(tmpFile)
                val wasCancelled = token.isCancelled()
                if (wasCancelled) {
                    deleteFileQuietly(verifiedFile)
                }
                val msg = if (wasCancelled) {
                    "Download cancelled."
                } else {
                    "Download failed: ${t.message ?: "Network or storage error"}"
                }
                LogManager.logCommand("UPDATE_DOWNLOAD", false, CommandType.APP_API, msg)
                publishDownloadState(token, myDownloadGen) {
                    UpdateUiState.Error(
                        message = msg,
                        canRetryDownload = true,
                        metadata = metadata
                    )
                }
            } finally {
                token.detachConnection(connection)
                token.cancel()
                synchronized(lifecycleLock) {
                    if (activeDownloadToken === token) {
                        activeDownloadToken = null
                        activeDownloadMetadata = null
                    }
                }
            }
        }
        worker.isDaemon = true
        worker.start()
    }

    private fun publishDownloadState(
        token: RequestCancelToken,
        myGen: Long,
        stateProvider: () -> UpdateUiState
    ) {
        synchronized(lifecycleLock) {
            if (!token.isCancelled() &&
                downloadGeneration.get() == myGen &&
                activeDownloadToken === token
            ) {
                _uiState.value = stateProvider()
            }
        }
    }

    fun cancelDownload() {
        val tokenToCancel: RequestCancelToken?
        synchronized(lifecycleLock) {
            tokenToCancel = activeDownloadToken
            if (tokenToCancel != null) {
                val meta = activeDownloadMetadata
                downloadGeneration.incrementAndGet()
                activeDownloadToken = null
                activeDownloadMetadata = null
                _uiState.value = UpdateUiState.Error(
                    message = "Download cancelled.",
                    canRetryDownload = true,
                    metadata = meta
                )
            }
        }
        tokenToCancel?.cancel()
    }

    fun dismissUpdateUi(context: Context) {
        val appCtx = context.applicationContext
        val checkToken: RequestCancelToken?
        synchronized(lifecycleLock) {
            if (activeDownloadToken != null) return
            checkGeneration.incrementAndGet()
            checkToken = activeForegroundCheckToken
            activeForegroundCheckToken = null
            _uiState.value = UpdateUiState.Idle(
                currentVersion = getCurrentVersion(appCtx),
                currentVersionCode = getCurrentVersionCode(appCtx),
                lastCheckedMs = getLastCheckedMs(appCtx)
            )
        }
        checkToken?.cancel()
    }

    fun launchInstallerIfSafe(context: Context) {
        val appCtx = context.applicationContext
        val currentState = synchronized(lifecycleLock) { _uiState.value }
        val (metadata, apkFile) = when (currentState) {
            is UpdateUiState.ReadyToInstall -> currentState.metadata to currentState.apkFile
            is UpdateUiState.DeferredByOperation -> currentState.metadata to currentState.apkFile
            is UpdateUiState.PermissionRequired -> currentState.metadata to currentState.apkFile
            is UpdateUiState.InstallerLaunched -> currentState.metadata to currentState.apkFile
            else -> return
        }

        if (!apkFile.exists()) {
            _uiState.value = UpdateUiState.Error(
                message = "Verified APK file is no longer in cache.",
                canRetryDownload = true,
                metadata = metadata
            )
            return
        }

        val conflict = getOperationConflictReason(appCtx)
        if (conflict != null) {
            _uiState.value = UpdateUiState.DeferredByOperation(
                metadata = metadata,
                apkFile = apkFile,
                reason = conflict
            )
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appCtx.packageManager.canRequestPackageInstalls()) {
            _uiState.value = UpdateUiState.PermissionRequired(metadata, apkFile)
            return
        }

        val recheckErr = verifyDownloadedApkSecurity(appCtx, apkFile, metadata)
        if (recheckErr != null) {
            deleteFileQuietly(apkFile)
            _uiState.value = UpdateUiState.Error(
                message = recheckErr,
                canRetryDownload = false,
                metadata = metadata
            )
            return
        }

        try {
            val contentUri = FileProvider.getUriForFile(
                appCtx,
                "${appCtx.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_PENDING_VERSION_CODE, metadata.versionCode)
                .apply()

            context.startActivity(installIntent)
            _uiState.value = UpdateUiState.InstallerLaunched(metadata, apkFile)
            LogManager.logCommand(
                command = "UPDATE_INSTALL_PROMPT",
                success = true,
                type = CommandType.APP_API,
                result = "Launched standard installer for v${metadata.versionName}"
            )
        } catch (t: Throwable) {
            _uiState.value = UpdateUiState.Error(
                message = "Unable to open Android package installer: ${t.message ?: "Unknown error"}",
                canRetryDownload = false,
                metadata = metadata
            )
        }
    }

    fun openUnknownAppSourcesSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Throwable) {
            }
        }
    }

    fun refreshInstallPermissionState(context: Context) {
        val appCtx = context.applicationContext
        synchronized(lifecycleLock) {
            val currentState = _uiState.value
            if (currentState is UpdateUiState.PermissionRequired) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || appCtx.packageManager.canRequestPackageInstalls()) {
                    val conflict = getOperationConflictReason(appCtx)
                    _uiState.value = if (conflict != null) {
                        UpdateUiState.DeferredByOperation(currentState.metadata, currentState.apkFile, conflict)
                    } else {
                        UpdateUiState.ReadyToInstall(currentState.metadata, currentState.apkFile)
                    }
                }
            } else if (currentState is UpdateUiState.DeferredByOperation) {
                val conflict = getOperationConflictReason(appCtx)
                if (conflict == null) {
                    _uiState.value = UpdateUiState.ReadyToInstall(currentState.metadata, currentState.apkFile)
                }
            }
        }
    }

    fun getOperationConflictReason(context: Context): String? {
        if (AppOperationService.isServiceRunning) {
            return "Freeze, Disable, or Restore operation is currently active."
        }
        val activeJob = OperationJournal.getActiveJob(context)
        if (activeJob != null && activeJob.status == JobStatus.RUNNING) {
            return "An active operation job is recorded in the journal."
        }
        if (OperationJournal.isJournalLockedDueToCorruption()) {
            return "Operation journal corruption recovery lock is active."
        }
        if (OperationJournal.hasPendingRecovery(context)) {
            return "An interrupted app operation is pending recovery."
        }
        return null
    }

    fun getCurrentVersion(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
        } catch (_: Throwable) {
            "1.0.0"
        }
    }

    fun getCurrentVersionCode(context: Context): Long {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
        } catch (_: Throwable) {
            1L
        }
    }

    fun getLastCheckedMs(context: Context): Long {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK_MS, 0L)
    }

    private fun saveLastCheckedMs(context: Context, timestampMs: Long) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_CHECK_MS, timestampMs)
            .apply()
    }

    private fun cleanupStaleUpdatesIfInstalled(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val pendingVersion = prefs.getLong(KEY_PENDING_VERSION_CODE, 0L)
            val currentCode = getCurrentVersionCode(context)
            val updatesDir = File(context.cacheDir, UPDATES_SUBDIR)
            if (!updatesDir.exists()) return

            if (pendingVersion > 0L && currentCode >= pendingVersion) {
                prefs.edit().remove(KEY_PENDING_VERSION_CODE).apply()
                deleteFileQuietly(File(updatesDir, VERIFIED_APK_NAME))
            }
            val downloadIdle = synchronized(lifecycleLock) { activeDownloadToken == null }
            if (downloadIdle) {
                deleteFileQuietly(File(updatesDir, TMP_APK_NAME))
            }
        } catch (_: Throwable) {
        }
    }

    private data class MetadataFetchOutcome(
        val metadata: UpdateMetadata? = null,
        val upToDate: Boolean = false,
        val reachedServer: Boolean = false,
        val errorMessage: String? = null
    )

    private fun fetchAndValidateMetadata(
        context: Context,
        cancelToken: RequestCancelToken
    ): MetadataFetchOutcome {
        var connection: HttpURLConnection? = null
        return try {
            val openResult = openRedirectValidatedConnection(
                initialUrl = METADATA_URL,
                readTimeoutMs = METADATA_READ_TIMEOUT_MS,
                acceptHeader = "application/json",
                cancelToken = cancelToken
            )
            connection = openResult.connection
            if (cancelToken.isCancelled()) {
                return MetadataFetchOutcome(errorMessage = "Cancelled")
            }
            if (connection == null) {
                return MetadataFetchOutcome(errorMessage = openResult.errorMessage ?: "Connection failed.")
            }

            val rawJson = connection.inputStream.bufferedReader().use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(2048)
                while (true) {
                    if (cancelToken.isCancelled()) {
                        return MetadataFetchOutcome(errorMessage = "Cancelled")
                    }
                    val count = reader.read(buf)
                    if (count == -1) break
                    if (sb.length + count > MAX_METADATA_BYTES) {
                        return MetadataFetchOutcome(
                            reachedServer = true,
                            errorMessage = "Update metadata exceeded maximum allowed size."
                        )
                    }
                    sb.append(buf, 0, count)
                }
                sb.toString()
            }

            val json = JSONObject(rawJson)
            val pkg = json.optString("packageName", "").trim()
            val versionCode = json.optLong("versionCode", -1L)
            val versionName = json.optString("versionName", "").trim()
            val apkUrl = json.optString("apkUrl", "").trim()
            val sha256 = json.optString("sha256", "").trim()
            val apkSizeBytes = json.optLong("apkSizeBytes", -1L)
            val minSdk = json.optInt("minSdk", -1)
            val releaseNotes = json.optString("releaseNotes", "").trim().take(2500)
            val publishedAt = json.optString("publishedAt", "").trim().take(64)

            if (pkg.isEmpty() || versionCode <= 0L || versionName.isEmpty() || versionName.length > 32 ||
                apkUrl.isEmpty() || !sha256Regex.matches(sha256) ||
                apkSizeBytes <= 0L || apkSizeBytes > MAX_APK_BYTES || minSdk <= 0
            ) {
                return MetadataFetchOutcome(
                    reachedServer = true,
                    errorMessage = "Incomplete or invalid update.json metadata fields."
                )
            }

            if (pkg != context.packageName) {
                return MetadataFetchOutcome(
                    reachedServer = true,
                    errorMessage = "Update package name mismatch ($pkg)."
                )
            }

            if (!isAllowedGitHubHttpsUrl(apkUrl)) {
                return MetadataFetchOutcome(
                    reachedServer = true,
                    errorMessage = "Untrusted or non-HTTPS APK URL in metadata."
                )
            }

            if (Build.VERSION.SDK_INT < minSdk) {
                return MetadataFetchOutcome(
                    reachedServer = true,
                    errorMessage = "Update requires Android API $minSdk or higher."
                )
            }

            val currentVersionCode = getCurrentVersionCode(context)
            if (versionCode <= currentVersionCode) {
                return MetadataFetchOutcome(upToDate = true, reachedServer = true)
            }

            val metadata = UpdateMetadata(
                packageName = pkg,
                versionCode = versionCode,
                versionName = versionName,
                apkUrl = apkUrl,
                sha256 = sha256.lowercase(Locale.US),
                apkSizeBytes = apkSizeBytes,
                minSdk = minSdk,
                releaseNotes = releaseNotes,
                publishedAt = publishedAt
            )
            MetadataFetchOutcome(metadata = metadata, reachedServer = true)
        } catch (t: Throwable) {
            MetadataFetchOutcome(errorMessage = "Metadata error: ${t.message ?: "Invalid response"}")
        } finally {
            cancelToken.detachConnection(connection)
            try {
                connection?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private data class ConnectionOpenResult(
        val connection: HttpURLConnection? = null,
        val errorMessage: String? = null
    )

    private fun openRedirectValidatedConnection(
        initialUrl: String,
        readTimeoutMs: Int,
        acceptHeader: String,
        cancelToken: RequestCancelToken
    ): ConnectionOpenResult {
        var currentUrl = initialUrl
        val visited = HashSet<String>()

        for (hop in 0..MAX_REDIRECTS) {
            if (cancelToken.isCancelled()) {
                return ConnectionOpenResult(errorMessage = "Cancelled")
            }
            if (!isAllowedGitHubHttpsUrl(currentUrl)) {
                return ConnectionOpenResult(errorMessage = "Blocked untrusted or non-HTTPS URL: $currentUrl")
            }
            if (!visited.add(currentUrl)) {
                return ConnectionOpenResult(errorMessage = "Redirect loop detected.")
            }

            var conn: HttpURLConnection? = null
            try {
                val parsed = URL(currentUrl)
                conn = (parsed.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = readTimeoutMs
                    useCaches = false
                    setRequestProperty("Accept", acceptHeader)
                    setRequestProperty("User-Agent", "BackgroundKiller-Android")
                }

                if (!cancelToken.attachConnection(conn)) {
                    conn.disconnect()
                    return ConnectionOpenResult(errorMessage = "Cancelled")
                }

                val code = conn.responseCode
                if (cancelToken.isCancelled()) {
                    cancelToken.detachConnection(conn)
                    conn.disconnect()
                    return ConnectionOpenResult(errorMessage = "Cancelled")
                }

                if (code == HttpURLConnection.HTTP_OK) {
                    return ConnectionOpenResult(connection = conn)
                }

                if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                    code == HttpURLConnection.HTTP_MOVED_TEMP ||
                    code == HttpURLConnection.HTTP_SEE_OTHER ||
                    code == 307 ||
                    code == 308
                ) {
                    val location = conn.getHeaderField("Location")
                    cancelToken.detachConnection(conn)
                    conn.disconnect()
                    if (location.isNullOrBlank()) {
                        return ConnectionOpenResult(errorMessage = "Redirect missing Location header.")
                    }
                    val resolved = URL(parsed, location).toString()
                    if (!isAllowedGitHubHttpsUrl(resolved)) {
                        return ConnectionOpenResult(errorMessage = "Blocked redirect outside allowlisted GitHub domains.")
                    }
                    currentUrl = resolved
                    continue
                }

                cancelToken.detachConnection(conn)
                conn.disconnect()
                return ConnectionOpenResult(errorMessage = "Server returned HTTP $code.")
            } catch (t: Throwable) {
                cancelToken.detachConnection(conn)
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
                return ConnectionOpenResult(errorMessage = t.message ?: "Connection failed.")
            }
        }

        return ConnectionOpenResult(errorMessage = "Exceeded maximum redirect limit ($MAX_REDIRECTS).")
    }

    private fun isAllowedGitHubHttpsUrl(rawUrl: String): Boolean {
        return try {
            val url = URL(rawUrl)
            if (!url.protocol.equals("https", ignoreCase = true)) return false
            if (!url.userInfo.isNullOrEmpty()) return false
            val host = url.host.lowercase(Locale.US)
            allowedGitHubHosts.contains(host)
        } catch (_: Throwable) {
            false
        }
    }

    private fun verifyDownloadedApkSecurity(
        context: Context,
        apkFile: File,
        metadata: UpdateMetadata
    ): String? {
        val pm = context.packageManager
        val currentVersionCode = getCurrentVersionCode(context)

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            verifyApi28Plus(context, pm, apkFile, metadata, currentVersionCode)
        } else {
            verifyLegacyApi24To27(context, pm, apkFile, metadata, currentVersionCode)
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyLegacyApi24To27(
        context: Context,
        pm: PackageManager,
        apkFile: File,
        metadata: UpdateMetadata,
        currentVersionCode: Long
    ): String? {
        val archiveInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
            ?: return "Unable to parse downloaded APK archive."

        val metadataError = validateParsedArchiveMeta(context, archiveInfo, metadata, currentVersionCode)
        if (metadataError != null) return metadataError

        val installedInfo = try {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        } catch (_: Throwable) {
            return "Unable to inspect installed app signature."
        }

        val archiveHashes = extractLegacySignatureHashes(archiveInfo)
        val installedHashes = extractLegacySignatureHashes(installedInfo)
        if (archiveHashes.isEmpty() || installedHashes.isEmpty()) {
            return "Signing certificate missing or unreadable."
        }
        return if (archiveHashes == installedHashes) {
            null
        } else {
            "APK signature mismatch. Installation blocked."
        }
    }

    private fun verifyApi28Plus(
        context: Context,
        pm: PackageManager,
        apkFile: File,
        metadata: UpdateMetadata,
        currentVersionCode: Long
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return "Invalid API path"

        val archiveInfo = pm.getPackageArchiveInfo(
            apkFile.absolutePath,
            PackageManager.GET_SIGNING_CERTIFICATES
        ) ?: return "Unable to parse downloaded APK archive."

        val metadataError = validateParsedArchiveMeta(context, archiveInfo, metadata, currentVersionCode)
        if (metadataError != null) return metadataError

        val installedInfo = try {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: Throwable) {
            return "Unable to inspect installed app signing certificates."
        }

        val archiveSigning = archiveInfo.signingInfo
        val installedSigning = installedInfo.signingInfo

        if (archiveSigning == null) {
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                if (installedSigning != null && installedSigning.hasPastSigningCertificates()) {
                    return "Cannot verify rotated signing lineage on this Android 9/10 archive query."
                }
                return verifyLegacyApi24To27(context, pm, apkFile, metadata, currentVersionCode)
            }
            return "Downloaded APK signing certificate is missing."
        }
        if (installedSigning == null) {
            return "Installed app signing certificate is unavailable."
        }

        val archiveActive = archiveSigning.apkContentsSigners?.map { sha256BytesHex(it.toByteArray()) }
            ?: emptyList()
        val installedActive = installedSigning.apkContentsSigners?.map { sha256BytesHex(it.toByteArray()) }
            ?: emptyList()

        if (archiveActive.isEmpty() || installedActive.isEmpty()) {
            return "Signing certificate list is empty."
        }

        if (archiveSigning.hasMultipleSigners() || installedSigning.hasMultipleSigners()) {
            return if (archiveSigning.hasMultipleSigners() &&
                installedSigning.hasMultipleSigners() &&
                archiveActive.toSet() == installedActive.toSet()
            ) {
                null
            } else {
                "Multi-signer certificate mismatch. Installation blocked."
            }
        }

        if (archiveActive.size != 1 || installedActive.size != 1) {
            return "Ambiguous single-signer certificate state. Installation blocked."
        }

        val archiveChain = if (archiveSigning.hasPastSigningCertificates()) {
            archiveSigning.signingCertificateHistory?.map { sha256BytesHex(it.toByteArray()) } ?: emptyList()
        } else {
            archiveActive
        }
        val installedChain = if (installedSigning.hasPastSigningCertificates()) {
            installedSigning.signingCertificateHistory?.map { sha256BytesHex(it.toByteArray()) } ?: emptyList()
        } else {
            installedActive
        }

        if (archiveChain.isEmpty() || installedChain.isEmpty()) {
            return "Signing certificate lineage is empty. Installation blocked."
        }

        if (archiveChain.last() != archiveActive.first() || installedChain.last() != installedActive.first()) {
            return "Inconsistent signing lineage tail. Installation blocked."
        }

        if (installedChain.size <= archiveChain.size &&
            archiveChain.subList(0, installedChain.size) == installedChain
        ) {
            return null
        }

        return "APK signing lineage does not descend from installed app certificate. Installation blocked."
    }

    private fun validateParsedArchiveMeta(
        context: Context,
        archiveInfo: PackageInfo,
        metadata: UpdateMetadata,
        currentVersionCode: Long
    ): String? {
        if (archiveInfo.packageName != context.packageName) {
            return "APK package name mismatch (${archiveInfo.packageName})."
        }
        val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archiveInfo.versionCode.toLong()
        }
        if (archiveVersionCode <= currentVersionCode) {
            return "Downgrade blocked (archive versionCode $archiveVersionCode <= $currentVersionCode)."
        }
        if (archiveVersionCode != metadata.versionCode) {
            return "APK versionCode ($archiveVersionCode) does not match metadata (${metadata.versionCode})."
        }
        val appInfo = archiveInfo.applicationInfo
        if (appInfo != null && Build.VERSION.SDK_INT < appInfo.minSdkVersion) {
            return "APK requires Android API ${appInfo.minSdkVersion}."
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun extractLegacySignatureHashes(info: PackageInfo): Set<String> {
        val sigs = info.signatures ?: return emptySet()
        if (sigs.isEmpty()) return emptySet()
        return sigs.map { sha256BytesHex(it.toByteArray()) }.toSet()
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = fis.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
            }
        }
        return bytesToHex(digest.digest())
    }

    private fun sha256BytesHex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return bytesToHex(digest)
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }

    private fun disconnectQuietlyAsync(connection: HttpURLConnection?) {
        if (connection == null) return
        Thread {
            try {
                connection.disconnect()
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun getUpdatesDir(context: Context): File {
        val dir = File(context.cacheDir, UPDATES_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private fun getAvailableBytes(dir: File): Long {
        return try {
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes
        } catch (_: Throwable) {
            0L
        }
    }

    private fun deleteFileQuietly(file: File) {
        try {
            if (file.exists()) {
                file.delete()
            }
        } catch (_: Throwable) {
        }
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            false
        }
    }

    fun formatMb(bytes: Long): String {
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }
}
