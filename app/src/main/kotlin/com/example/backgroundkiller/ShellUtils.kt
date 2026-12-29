package com.example.backgroundkiller

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process as AndroidProcess
import android.provider.Settings
import android.util.Log
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.server.IShizukuService
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

enum class PrivilegeProvider {
    NONE,
    ROOT,
    SHIZUKU
}

enum class PrivilegeStatus {
    ROOT_ACTIVE,
    SHIZUKU_CONNECTED,
    SHIZUKU_PERMISSION_REQUIRED,
    UNAVAILABLE
}

enum class PackagePresence {
    INSTALLED,
    NOT_INSTALLED,
    UNKNOWN
}

data class CommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val commandType: CommandType,
    val commandText: String
) {
    val isExitSuccess: Boolean
        get() = !timedOut && exitCode == 0
}

data class PackageStateSnapshot(
    val presence: PackagePresence,
    val suspended: Boolean,
    val enabledSetting: Int,
    val isEnabled: Boolean,
    val stopped: Boolean,
    val errorMessage: String = ""
)

data class VerifiedOpResult(
    val success: Boolean,
    val skippedAlreadyInState: Boolean = false,
    val blockedByPolicy: Boolean = false,
    val privilegeLost: Boolean = false,
    val packageNotInstalled: Boolean = false,
    val stateUnknown: Boolean = false,
    val message: String,
    val providerUsed: PrivilegeProvider = PrivilegeProvider.NONE
)

object ProtectedPackages {

    private val pkgRegex = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    val reservedGlobalOemPackages = setOf(
        "com.xiaomi.joyose",
        "com.samsung.android.game.gos",
        "com.vivo.gamecube"
    )

    private val staticCriticalAndBlocklist = setOf(
        "android",
        "moe.shizuku.privileged.api",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.networkstack",
        "com.android.networkstack.inprocess",
        "com.google.android.networkstack",
        "com.android.tethering",
        "com.google.android.networkstack.tethering",
        "com.android.providers.telephony",
        "com.android.mms.service",
        "com.android.stk",
        "com.sec.imsservice",
        "com.google.android.ims",
        "org.codeaurora.ims",
        "com.android.carrierconfig",
        "com.android.cellbroadcastreceiver",
        "com.google.android.cellbroadcastreceiver",
        "com.android.emergency",
        "com.google.android.apps.safetyhub",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.oplus.games",
        "com.miui.powerkeeper",
        "com.sec.android.sdhms",
        "com.vivo.pem",
        "com.android.providers.downloads",
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.android.providers.media",
        "com.android.providers.media.module",
        "com.google.android.providers.media.module",
        "com.android.providers.settings",
        "com.android.providers.contacts",
        "com.android.providers.calendar",
        "com.android.webview",
        "com.google.android.webview",
        "com.miui.securitycenter",
        "com.miui.securityadd",
        "com.miui.guardprovider",
        "com.samsung.android.lool",
        "com.oplus.phonemanager",
        "com.oplus.battery",
        "com.iqoo.secure",
        "com.vivo.abe",
        "com.vivo.upslide",
        "com.huawei.lbs",
        "com.huawei.android.internal.app",
        "com.motorola.motodisplay",
        "com.motorola.systemserver",
        "com.xiaomi.joyose",
        "com.samsung.android.game.gos",
        "com.vivo.gamecube"
    )

    fun isValidPackageName(packageName: String): Boolean {
        return packageName.length <= 255 && pkgRegex.matches(packageName)
    }

    fun isHardBlockedAlias(packageName: String): Boolean {
        val lower = packageName.lowercase()
        return lower.contains(".systemui") ||
            lower.contains("powerkeeper") ||
            lower.endsWith(".sdhms") ||
            lower.contains(".sdhms.") ||
            lower.contains("oplus.games") ||
            lower == "com.vivo.pem" ||
            lower.contains(".networkstack") ||
            lower.contains("cellbroadcast")
    }

    fun getProtectedPackages(context: Context): Set<String> {
        val protected = HashSet<String>(staticCriticalAndBlocklist)
        protected.add(context.packageName)

        val pm = context.packageManager

        try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolvedHome = pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            resolvedHome?.activityInfo?.packageName?.let { protected.add(it) }

            val allHomes = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            for (info in allHomes) {
                info.activityInfo?.packageName?.let { protected.add(it) }
            }
        } catch (_: Throwable) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val roleManager = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
                if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    // HOME intent resolution above covers active launcher packages without privileged RoleManager APIs
                }
            } catch (_: Throwable) {
            }
        }

        try {
            val defaultIme = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD
            )
            if (!defaultIme.isNullOrBlank()) {
                ComponentName.unflattenFromString(defaultIme)?.packageName?.let {
                    protected.add(it)
                }
            }
        } catch (_: Throwable) {
        }

        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.forEach { inputInfo ->
                if (!inputInfo.packageName.isNullOrBlank()) {
                    protected.add(inputInfo.packageName)
                }
            }
        } catch (_: Throwable) {
        }

        return protected
    }

    fun isPersistentPackage(context: Context, packageName: String, appInfo: ApplicationInfo? = null): Boolean {
        val info = appInfo ?: try {
            context.packageManager.getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
        } catch (_: Throwable) {
            null
        }
        return info != null && (info.flags and ApplicationInfo.FLAG_PERSISTENT) != 0
    }

    fun isProtectedForNewOperation(
        context: Context,
        packageName: String,
        appInfo: ApplicationInfo? = null
    ): Boolean {
        if (!isValidPackageName(packageName)) return true
        if (isHardBlockedAlias(packageName)) return true
        if (getProtectedPackages(context).contains(packageName)) return true
        if (isPersistentPackage(context, packageName, appInfo)) return true
        return false
    }

    fun isProtected(context: Context, packageName: String): Boolean {
        return isProtectedForNewOperation(context, packageName)
    }
}

object ShellExecutor {

    private const val LOG_TAG = "ShellExecutor"
    private const val ROOT_TIMEOUT_MS = 4_500L
    private const val CMD_TIMEOUT_MS = 10_000L
    private const val TELEMETRY_TIMEOUT_MS = 3_500L
    private const val BIND_TIMEOUT_MS = 4_000L
    private const val ROOT_CACHE_TTL_MS = 30_000L
    private const val USER_SERVICE_TAG = "bg_killer_shell"
    private const val PER_USER_RANGE = 100_000

    private val userIdRegex = Regex("^[0-9]{1,5}$")
    private val allowedPmOps = setOf("suspend", "unsuspend", "disable-user", "default-state", "enable")
    private val allowedGameModes = setOf("standard", "performance", "battery")

    private val privilegeMutex = Mutex()
    private val shizukuBindMutex = Mutex()
    private val leaseLock = Any()
    private val unbindScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listenersRegistered = AtomicBoolean(false)

    private var activeOperationLeases: Int = 0
    private var unbindRequestedWhenIdle: Boolean = false
    private var unbindingInProgress: Boolean = false
    private var unbindDoneSignal: CompletableDeferred<Unit>? = null

    @Volatile
    private var cachedRootAvailable: Boolean? = null

    @Volatile
    private var lastRootCheckMs: Long = 0L

    @Volatile
    private var boundUserService: IShizukuShellService? = null

    @Volatile
    private var pendingBindDeferred: CompletableDeferred<IShizukuShellService?>? = null

    @Volatile
    private var activeServiceArgs: Shizuku.UserServiceArgs? = null

    @Volatile
    private var appContextRef: Context? = null

    private val userServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = IShizukuShellService.Stub.asInterface(service)
            boundUserService = stub
            pendingBindDeferred?.complete(stub)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundUserService = null
            pendingBindDeferred?.complete(null)
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        boundUserService = null
        pendingBindDeferred?.complete(null)
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (listenersRegistered.compareAndSet(false, true)) {
            try {
                Shizuku.addBinderDeadListener(binderDeadListener)
            } catch (_: Throwable) {
            }
        }
    }

    fun cancelPendingUnbind() {
        synchronized(leaseLock) {
            unbindRequestedWhenIdle = false
        }
    }

    suspend fun <T> withOperationLease(context: Context, block: suspend () -> T): T {
        val appCtx = context.applicationContext
        while (true) {
            val waitSignal: CompletableDeferred<Unit>? = synchronized(leaseLock) {
                if (!unbindingInProgress) {
                    activeOperationLeases++
                    unbindRequestedWhenIdle = false
                    null
                } else {
                    unbindDoneSignal
                }
            }
            if (waitSignal == null) {
                break
            }
            waitSignal.await()
        }

        return try {
            block()
        } finally {
            releaseOperationLease(appCtx)
        }
    }

    private fun releaseOperationLease(appCtx: Context) {
        val signalToRunUnbind: CompletableDeferred<Unit>? = synchronized(leaseLock) {
            if (activeOperationLeases > 0) {
                activeOperationLeases--
            }
            val idle = activeOperationLeases == 0
            val keepBound = isBackgroundServiceKeepingShizukuNeeded(appCtx)
            if (keepBound) {
                unbindRequestedWhenIdle = false
                null
            } else if (idle && unbindRequestedWhenIdle && !unbindingInProgress) {
                unbindRequestedWhenIdle = false
                unbindingInProgress = true
                CompletableDeferred<Unit>().also { unbindDoneSignal = it }
            } else {
                null
            }
        }
        if (signalToRunUnbind != null) {
            launchProtectedUnbind(appCtx, signalToRunUnbind)
        }
    }

    fun requestUnbindWhenIdle(context: Context, forceKeepBound: Boolean) {
        val appCtx = context.applicationContext
        val signalToRunUnbind: CompletableDeferred<Unit>? = synchronized(leaseLock) {
            if (forceKeepBound || isBackgroundServiceKeepingShizukuNeeded(appCtx)) {
                unbindRequestedWhenIdle = false
                null
            } else if (activeOperationLeases > 0) {
                unbindRequestedWhenIdle = true
                null
            } else if (unbindingInProgress) {
                null
            } else {
                unbindRequestedWhenIdle = false
                unbindingInProgress = true
                CompletableDeferred<Unit>().also { unbindDoneSignal = it }
            }
        }
        if (signalToRunUnbind != null) {
            launchProtectedUnbind(appCtx, signalToRunUnbind)
        }
    }

    private fun launchProtectedUnbind(appCtx: Context, doneSignal: CompletableDeferred<Unit>) {
        unbindScope.launch {
            try {
                shizukuBindMutex.withLock {
                    performUnbindInternal()
                }
            } finally {
                synchronized(leaseLock) {
                    unbindingInProgress = false
                    if (unbindDoneSignal === doneSignal) {
                        unbindDoneSignal = null
                    }
                }
                doneSignal.complete(Unit)
            }
        }
    }

    private fun isBackgroundServiceKeepingShizukuNeeded(appCtx: Context): Boolean {
        val killerRunning = appCtx.getSharedPreferences("ServiceState", Context.MODE_PRIVATE)
            .getBoolean("killer_running", false)
        return killerRunning || AppOperationService.isServiceRunning
    }

    fun getCurrentAndroidUserId(): Int {
        val uid = AndroidProcess.myUid()
        return (uid / PER_USER_RANGE).coerceAtLeast(0)
    }

    fun isShizukuBinderAlive(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun isShizukuPermissionGranted(): Boolean {
        if (!isShizukuBinderAlive()) return false
        return try {
            if (Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun invalidateRootCache() {
        cachedRootAvailable = null
        lastRootCheckMs = 0L
    }

    suspend fun detectProvider(
        context: Context,
        forceRefreshRoot: Boolean = false
    ): PrivilegeProvider = withContext(Dispatchers.IO) {
        init(context)
        privilegeMutex.withLock {
            val now = System.currentTimeMillis()
            val cached = cachedRootAvailable
            val rootOk = if (!forceRefreshRoot && cached != null && (now - lastRootCheckMs) < ROOT_CACHE_TTL_MS) {
                cached
            } else {
                val probed = probeRootBlocking()
                cachedRootAvailable = probed
                lastRootCheckMs = System.currentTimeMillis()
                probed
            }

            if (rootOk) {
                return@withLock PrivilegeProvider.ROOT
            }

            if (isShizukuPermissionGranted()) {
                return@withLock PrivilegeProvider.SHIZUKU
            }

            return@withLock PrivilegeProvider.NONE
        }
    }

    suspend fun getPrivilegeStatus(
        context: Context,
        forceRefreshRoot: Boolean = false
    ): PrivilegeStatus = withContext(Dispatchers.IO) {
        val provider = detectProvider(context, forceRefreshRoot)
        when (provider) {
            PrivilegeProvider.ROOT -> PrivilegeStatus.ROOT_ACTIVE
            PrivilegeProvider.SHIZUKU -> PrivilegeStatus.SHIZUKU_CONNECTED
            PrivilegeProvider.NONE -> {
                if (isShizukuBinderAlive()) {
                    PrivilegeStatus.SHIZUKU_PERMISSION_REQUIRED
                } else {
                    PrivilegeStatus.UNAVAILABLE
                }
            }
        }
    }

    fun isRootAvailableBlocking(): Boolean {
        val now = System.currentTimeMillis()
        val cached = cachedRootAvailable
        if (cached != null && (now - lastRootCheckMs) < ROOT_CACHE_TTL_MS) {
            return cached
        }
        val probed = probeRootBlocking()
        cachedRootAvailable = probed
        lastRootCheckMs = System.currentTimeMillis()
        return probed
    }

    private fun probeRootBlocking(): Boolean {
        val result = runLocalProcess(listOf("su", "-c", "id"), ROOT_TIMEOUT_MS, CommandType.ROOT, log = false)
        return result.isExitSuccess && result.stdout.contains("uid=0")
    }

    fun unbindShizukuService(context: Context) {
        requestUnbindWhenIdle(context, forceKeepBound = false)
    }

    private fun performUnbindInternal() {
        val args = activeServiceArgs ?: return
        try {
            if (isShizukuBinderAlive()) {
                Shizuku.unbindUserService(args, userServiceConnection, true)
            }
        } catch (_: Throwable) {
        } finally {
            boundUserService = null
            activeServiceArgs = null
            pendingBindDeferred?.cancel()
            pendingBindDeferred = null
        }
    }

    private suspend fun getOrBindUserService(context: Context): IShizukuShellService? {
        val existing = boundUserService
        if (existing != null && existing.asBinder().isBinderAlive) {
            return existing
        }

        return shizukuBindMutex.withLock {
            val recheck = boundUserService
            if (recheck != null && recheck.asBinder().isBinderAlive) {
                return@withLock recheck
            }
            if (!isShizukuPermissionGranted()) return@withLock null

            val appCtx = context.applicationContext
            val versionCode = try {
                val pInfo = appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pInfo.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION")
                    pInfo.versionCode
                }
            } catch (_: Throwable) {
                1
            }
            val isDebuggable = (appCtx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

            val args = Shizuku.UserServiceArgs(
                ComponentName(appCtx.packageName, ShizukuShellService::class.java.name)
            )
                .daemon(false)
                .tag(USER_SERVICE_TAG)
                .processNameSuffix("shell_service")
                .debuggable(isDebuggable)
                .version(versionCode)

            activeServiceArgs = args
            val deferred = CompletableDeferred<IShizukuShellService?>()
            pendingBindDeferred = deferred

            try {
                Shizuku.bindUserService(args, userServiceConnection)
            } catch (_: Throwable) {
                pendingBindDeferred = null
                return@withLock null
            }

            val bound = withTimeoutOrNull(BIND_TIMEOUT_MS) {
                deferred.await()
            }
            pendingBindDeferred = null
            bound
        }
    }

    private fun validateCommandTemplate(args: List<String>): String? {
        if (args.isEmpty()) return "Empty command"
        for (token in args) {
            if (token.isEmpty()) return "Empty argument token"
            for (ch in token) {
                if (ch.isWhitespace() || ch == ';' || ch == '|' || ch == '&' ||
                    ch == '$' || ch == '`' || ch == '>' || ch == '<' ||
                    ch == '\'' || ch == '"' || ch == '\\'
                ) {
                    return "Disallowed character in command token"
                }
            }
        }
        return when (args[0]) {
            "id" -> {
                if (args.size == 1) null else "Invalid 'id' arguments"
            }
            "ps" -> {
                if (args == listOf("ps", "-A", "-o", "NAME")) null else "Disallowed 'ps' template"
            }
            "dumpsys" -> {
                val allowedActivity = args == listOf("dumpsys", "activity", "processes")
                val allowedSurfaceFlinger = isSurfaceFlingerTelemetryTemplate(args)
                if (allowedActivity || allowedSurfaceFlinger) null else "Disallowed 'dumpsys' template"
            }
            "pidof" -> {
                if (args.size == 2 && ProtectedPackages.isValidPackageName(args[1])) null else "Invalid 'pidof' package"
            }
            "am" -> {
                if (args.size == 3 && args[1] == "force-stop" && ProtectedPackages.isValidPackageName(args[2])) {
                    null
                } else {
                    "Disallowed 'am' command template"
                }
            }
            "pm" -> {
                if (args.size == 5 &&
                    allowedPmOps.contains(args[1]) &&
                    args[2] == "--user" &&
                    userIdRegex.matches(args[3]) &&
                    ProtectedPackages.isValidPackageName(args[4])
                ) {
                    null
                } else {
                    "Disallowed 'pm' command template"
                }
            }
            "cmd" -> validateCmdGameTemplate(args)
            else -> "Disallowed binary: ${args[0]}"
        }
    }

    private fun isSurfaceFlingerTelemetryTemplate(args: List<String>): Boolean {
        return args == listOf("dumpsys", "SurfaceFlinger", "--timestats") ||
            args == listOf("dumpsys", "SurfaceFlinger", "--timestats", "-dump")
    }

    private fun validateCmdGameTemplate(args: List<String>): String? {
        if (args.size < 4 || args[1] != "game") return "Disallowed 'cmd' template"
        return when (args[2]) {
            "list-modes", "list-configs" -> {
                if (args.size == 4 && ProtectedPackages.isValidPackageName(args[3])) null
                else "Disallowed 'cmd game ${args[2]}' template"
            }
            "mode" -> {
                val validNoUser = args.size == 5 &&
                    allowedGameModes.contains(args[3]) &&
                    ProtectedPackages.isValidPackageName(args[4])
                val validWithUser = args.size == 7 &&
                    allowedGameModes.contains(args[3]) &&
                    args[4] == "--user" &&
                    userIdRegex.matches(args[5]) &&
                    ProtectedPackages.isValidPackageName(args[6])
                if (validNoUser || validWithUser) null else "Disallowed 'cmd game mode' template"
            }
            "set" -> {
                val validWithUser = args.size == 8 &&
                    args[3] == "--mode" &&
                    allowedGameModes.contains(args[4]) &&
                    args[5] == "--user" &&
                    userIdRegex.matches(args[6]) &&
                    ProtectedPackages.isValidPackageName(args[7])
                if (validWithUser) null else "Disallowed 'cmd game set' template"
            }
            "reset" -> {
                val validNoUser = args.size == 4 && ProtectedPackages.isValidPackageName(args[3])
                val validWithUser = args.size == 6 &&
                    args[3] == "--user" &&
                    userIdRegex.matches(args[4]) &&
                    ProtectedPackages.isValidPackageName(args[5])
                if (validNoUser || validWithUser) null else "Disallowed 'cmd game reset' template"
            }
            else -> "Disallowed 'cmd game' subcommand"
        }
    }

    // Executes read-only telemetry probes off the Main thread without adding entries to LogManager/SharedCommandTerminal.
    // Security validation failures and permission errors are still logged to system log / security log.
    suspend fun executeSilentTelemetry(
        context: Context,
        args: List<String>
    ): CommandResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val cmdText = args.joinToString(" ")
        val validationError = validateCommandTemplate(args)
        if (validationError != null) {
            LogManager.logCommand(cmdText, false, CommandType.APP_API, validationError)
            return@withContext CommandResult(-1, "", validationError, false, CommandType.APP_API, cmdText)
        }
        if (!isSurfaceFlingerTelemetryTemplate(args)) {
            val err = "Disallowed silent telemetry template"
            LogManager.logCommand(cmdText, false, CommandType.APP_API, err)
            return@withContext CommandResult(-1, "", err, false, CommandType.APP_API, cmdText)
        }

        withOperationLease(context) {
            coroutineContext.ensureActive()
            val provider = detectProvider(context, forceRefreshRoot = false)
            when (provider) {
                PrivilegeProvider.ROOT -> {
                    val res = runLocalProcess(listOf("su", "-c", cmdText), TELEMETRY_TIMEOUT_MS, CommandType.ROOT, log = false)
                    if (!res.isExitSuccess && res.stderr.contains("SecurityException", ignoreCase = true)) {
                        Log.w(LOG_TAG, "Telemetry security rejection: ${res.stderr}")
                    }
                    res
                }
                PrivilegeProvider.SHIZUKU -> {
                    val res = executeViaShizuku(context, args, cmdText, recordInHistory = false, timeoutMs = TELEMETRY_TIMEOUT_MS)
                    if (!res.isExitSuccess && res.stderr.contains("SecurityException", ignoreCase = true)) {
                        Log.w(LOG_TAG, "Telemetry Shizuku security rejection: ${res.stderr}")
                    }
                    res
                }
                PrivilegeProvider.NONE -> {
                    CommandResult(-1, "", "Privilege unavailable", false, CommandType.APP_API, cmdText)
                }
            }
        }
    }

    suspend fun executeCommand(
        context: Context,
        args: List<String>,
        allowFallbackOnRootRevoked: Boolean = true
    ): CommandResult = withContext(Dispatchers.IO) {
        val cmdText = args.joinToString(" ")
        val validationError = validateCommandTemplate(args)
        if (validationError != null) {
            LogManager.logCommand(cmdText, false, CommandType.APP_API, validationError)
            return@withContext CommandResult(-1, "", validationError, false, CommandType.APP_API, cmdText)
        }

        withOperationLease(context) {
            val provider = detectProvider(context)

            when (provider) {
                PrivilegeProvider.ROOT -> {
                    val rootResult = runLocalProcess(listOf("su", "-c", cmdText), CMD_TIMEOUT_MS, CommandType.ROOT, log = false)

                    if (!rootResult.isExitSuccess && allowFallbackOnRootRevoked) {
                        val stillRoot = probeRootBlocking()
                        if (!stillRoot) {
                            invalidateRootCache()
                            if (isShizukuPermissionGranted()) {
                                return@withOperationLease executeViaShizuku(context, args, cmdText, recordInHistory = true, timeoutMs = CMD_TIMEOUT_MS)
                            }
                        }
                    }
                    LogManager.logCommand(
                        command = cmdText,
                        success = rootResult.isExitSuccess,
                        type = CommandType.ROOT,
                        result = if (rootResult.isExitSuccess) rootResult.stdout.ifBlank { "Exit 0" } else rootResult.stderr.ifBlank { "Exit ${rootResult.exitCode}" }
                    )
                    rootResult
                }

                PrivilegeProvider.SHIZUKU -> {
                    executeViaShizuku(context, args, cmdText, recordInHistory = true, timeoutMs = CMD_TIMEOUT_MS)
                }

                PrivilegeProvider.NONE -> {
                    val msg = if (isShizukuBinderAlive()) {
                        "Shizuku permission not granted and Root unavailable"
                    } else {
                        "Neither Root nor Shizuku is available"
                    }
                    LogManager.logCommand(cmdText, false, CommandType.APP_API, msg)
                    CommandResult(-1, "", msg, false, CommandType.APP_API, cmdText)
                }
            }
        }
    }

    private suspend fun executeViaShizuku(
        context: Context,
        args: List<String>,
        cmdText: String,
        recordInHistory: Boolean,
        timeoutMs: Long
    ): CommandResult {
        if (!isShizukuPermissionGranted()) {
            val msg = "Shizuku binder dead or permission denied"
            if (recordInHistory) {
                LogManager.logCommand(cmdText, false, CommandType.SHIZUKU, msg)
            }
            return CommandResult(-1, "", msg, false, CommandType.SHIZUKU, cmdText)
        }

        val userService = getOrBindUserService(context)
        if (userService != null) {
            try {
                val payload = JSONArray(args).toString()
                val jsonStr = userService.executeArgs(payload)
                val json = JSONObject(jsonStr)
                val exitCode = json.optInt("exitCode", -1)
                val stdout = json.optString("stdout", "")
                val stderr = json.optString("stderr", "")
                val timedOut = json.optBoolean("timedOut", false)
                val res = CommandResult(exitCode, stdout, stderr, timedOut, CommandType.SHIZUKU, cmdText)
                if (recordInHistory) {
                    LogManager.logCommand(
                        command = cmdText,
                        success = res.isExitSuccess,
                        type = CommandType.SHIZUKU,
                        result = if (res.isExitSuccess) stdout.ifBlank { "Exit 0" } else stderr.ifBlank { "Exit $exitCode" }
                    )
                }
                return res
            } catch (_: Throwable) {
                boundUserService = null
            }
        }

        val fallbackRes = runViaIShizukuServiceFallback(args, cmdText, timeoutMs)
        if (recordInHistory) {
            LogManager.logCommand(
                command = cmdText,
                success = fallbackRes.isExitSuccess,
                type = CommandType.SHIZUKU,
                result = if (fallbackRes.isExitSuccess) fallbackRes.stdout.ifBlank { "Exit 0" } else fallbackRes.stderr.ifBlank { "Exit ${fallbackRes.exitCode}" }
            )
        }
        return fallbackRes
    }

    private fun runViaIShizukuServiceFallback(
        args: List<String>,
        cmdText: String,
        timeoutMs: Long
    ): CommandResult {
        return try {
            val binder = Shizuku.getBinder()
                ?: return CommandResult(-1, "", "Shizuku binder is null", false, CommandType.SHIZUKU, cmdText)
            val service = IShizukuService.Stub.asInterface(binder)
            val remote = service.newProcess(args.toTypedArray(), null, null)

            val outBuilder = StringBuilder()
            val errBuilder = StringBuilder()
            val streamsDone = CountDownLatch(2)

            val outThread = Thread {
                try {
                    BufferedReader(InputStreamReader(ParcelFileDescriptor.AutoCloseInputStream(remote.inputStream))).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            if (outBuilder.length < 32_768) {
                                if (outBuilder.isNotEmpty()) outBuilder.append('\n')
                                outBuilder.append(line)
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    streamsDone.countDown()
                }
            }.apply { isDaemon = true; start() }

            val errThread = Thread {
                try {
                    BufferedReader(InputStreamReader(ParcelFileDescriptor.AutoCloseInputStream(remote.errorStream))).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            if (errBuilder.length < 8_192) {
                                if (errBuilder.isNotEmpty()) errBuilder.append('\n')
                                errBuilder.append(line)
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    streamsDone.countDown()
                }
            }.apply { isDaemon = true; start() }

            val waitDone = CountDownLatch(1)
            var exitCode = -1
            val waitThread = Thread {
                try {
                    exitCode = remote.waitFor()
                } catch (_: Throwable) {
                    exitCode = -1
                } finally {
                    waitDone.countDown()
                }
            }.apply { isDaemon = true; start() }

            val finished = waitDone.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                try {
                    remote.destroy()
                } catch (_: Throwable) {
                }
                waitThread.interrupt()
                outThread.interrupt()
                errThread.interrupt()
                return CommandResult(-1, outBuilder.toString(), "Shizuku fallback timed out", true, CommandType.SHIZUKU, cmdText)
            }

            streamsDone.await(500L, TimeUnit.MILLISECONDS)
            CommandResult(exitCode, outBuilder.toString(), errBuilder.toString(), false, CommandType.SHIZUKU, cmdText)
        } catch (t: Throwable) {
            CommandResult(-1, "", t.message ?: "Shizuku execution failed", false, CommandType.SHIZUKU, cmdText)
        }
    }

    private fun runLocalProcess(
        args: List<String>,
        timeoutMs: Long,
        commandType: CommandType,
        log: Boolean
    ): CommandResult {
        var process: Process? = null
        val outBuilder = StringBuilder()
        val errBuilder = StringBuilder()
        val cmdText = args.joinToString(" ")
        val result = try {
            process = ProcessBuilder(args).start()
            val proc = process

            val streamsDone = CountDownLatch(2)
            val outThread = Thread {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            if (outBuilder.length < 32_768) {
                                if (outBuilder.isNotEmpty()) outBuilder.append('\n')
                                outBuilder.append(line)
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    streamsDone.countDown()
                }
            }.apply { isDaemon = true; start() }

            val errThread = Thread {
                try {
                    BufferedReader(InputStreamReader(proc.errorStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            if (errBuilder.length < 8_192) {
                                if (errBuilder.isNotEmpty()) errBuilder.append('\n')
                                errBuilder.append(line)
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    streamsDone.countDown()
                }
            }.apply { isDaemon = true; start() }

            val waitDone = CountDownLatch(1)
            var exitCode = -1
            val waitThread = Thread {
                try {
                    exitCode = proc.waitFor()
                } catch (_: InterruptedException) {
                    exitCode = -1
                } finally {
                    waitDone.countDown()
                }
            }.apply { isDaemon = true; start() }

            val finished = waitDone.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    proc.destroyForcibly()
                } else {
                    proc.destroy()
                }
                waitThread.interrupt()
                outThread.interrupt()
                errThread.interrupt()
                CommandResult(-1, outBuilder.toString(), "Command timed out after ${timeoutMs}ms", true, commandType, cmdText)
            } else {
                streamsDone.await(500L, TimeUnit.MILLISECONDS)
                CommandResult(exitCode, outBuilder.toString(), errBuilder.toString(), false, commandType, cmdText)
            }
        } catch (t: Throwable) {
            CommandResult(-1, outBuilder.toString(), t.message ?: "Process failed", false, commandType, cmdText)
        } finally {
            try { process?.inputStream?.close() } catch (_: Throwable) {}
            try { process?.errorStream?.close() } catch (_: Throwable) {}
            try { process?.outputStream?.close() } catch (_: Throwable) {}
        }

        if (log) {
            LogManager.logCommand(
                command = cmdText,
                success = result.isExitSuccess,
                type = commandType,
                result = if (result.isExitSuccess) result.stdout.ifBlank { "Exit 0" } else result.stderr.ifBlank { "Exit ${result.exitCode}" }
            )
        }
        return result
    }

    fun readPackageState(context: Context, packageName: String): PackageStateSnapshot {
        if (!ProtectedPackages.isValidPackageName(packageName)) {
            return PackageStateSnapshot(
                presence = PackagePresence.UNKNOWN,
                suspended = false,
                enabledSetting = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                isEnabled = false,
                stopped = false,
                errorMessage = "Invalid package name"
            )
        }
        val pm = context.packageManager
        return try {
            val info = pm.getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
            val suspendedByFlag = (info.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
            val suspendedByApi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    pm.isPackageSuspended(packageName)
                } catch (_: PackageManager.NameNotFoundException) {
                    return PackageStateSnapshot(
                        presence = PackagePresence.NOT_INSTALLED,
                        suspended = false,
                        enabledSetting = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                        isEnabled = false,
                        stopped = false
                    )
                } catch (_: Throwable) {
                    suspendedByFlag
                }
            } else {
                suspendedByFlag
            }
            val enabledSetting = pm.getApplicationEnabledSetting(packageName)
            val stopped = (info.flags and ApplicationInfo.FLAG_STOPPED) != 0
            PackageStateSnapshot(
                presence = PackagePresence.INSTALLED,
                suspended = suspendedByFlag || suspendedByApi,
                enabledSetting = enabledSetting,
                isEnabled = info.enabled,
                stopped = stopped
            )
        } catch (_: PackageManager.NameNotFoundException) {
            PackageStateSnapshot(
                presence = PackagePresence.NOT_INSTALLED,
                suspended = false,
                enabledSetting = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                isEnabled = false,
                stopped = false
            )
        } catch (t: Throwable) {
            PackageStateSnapshot(
                presence = PackagePresence.UNKNOWN,
                suspended = false,
                enabledSetting = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                isEnabled = false,
                stopped = false,
                errorMessage = t.message ?: "PackageManager inspection error"
            )
        }
    }

    suspend fun suspendReservedOemPackage(context: Context, packageName: String): VerifiedOpResult {
        if (!ProtectedPackages.reservedGlobalOemPackages.contains(packageName) ||
            ProtectedPackages.isHardBlockedAlias(packageName)
        ) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Unsupported or hard-blocked OEM package: $packageName")
        }

        val before = readPackageState(context, packageName)
        when (before.presence) {
            PackagePresence.NOT_INSTALLED -> {
                return VerifiedOpResult(false, packageNotInstalled = true, message = "OEM package not installed: $packageName")
            }
            PackagePresence.UNKNOWN -> {
                return VerifiedOpResult(false, stateUnknown = true, message = "Package state unknown: ${before.errorMessage}")
            }
            PackagePresence.INSTALLED -> {
                if (before.suspended) {
                    return VerifiedOpResult(true, skippedAlreadyInState = true, message = "Already suspended externally: $packageName")
                }
                if ((before.enabledSetting != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
                        before.enabledSetting != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) || !before.isEnabled
                ) {
                    return VerifiedOpResult(false, blockedByPolicy = true, message = "OEM package is disabled; refusing suspend")
                }
            }
        }

        val provider = detectProvider(context, forceRefreshRoot = true)
        if (provider == PrivilegeProvider.NONE) {
            return VerifiedOpResult(false, privilegeLost = true, message = "Permission Required: Root or Shizuku unavailable")
        }

        val userIdStr = getCurrentAndroidUserId().toString()
        executeCommand(context, listOf("am", "force-stop", packageName))

        val suspendRes = executeCommand(context, listOf("pm", "suspend", "--user", userIdStr, packageName))
        val after = readPackageState(context, packageName)
        val verified = suspendRes.isExitSuccess && after.presence == PackagePresence.INSTALLED && after.suspended

        return if (verified) {
            VerifiedOpResult(
                success = true,
                message = "Global OEM Freeze verified for $packageName",
                providerUsed = if (suspendRes.commandType == CommandType.ROOT) PrivilegeProvider.ROOT else PrivilegeProvider.SHIZUKU
            )
        } else {
            val privLost = detectProvider(context, forceRefreshRoot = true) == PrivilegeProvider.NONE
            val detail = suspendRes.stderr.ifBlank { suspendRes.stdout.ifBlank { "Verification failed (suspended=${after.suspended})" } }
            VerifiedOpResult(false, privilegeLost = privLost, message = detail)
        }
    }

    suspend fun unsuspendReservedOemPackage(context: Context, packageName: String): VerifiedOpResult {
        if (!ProtectedPackages.reservedGlobalOemPackages.contains(packageName) ||
            ProtectedPackages.isHardBlockedAlias(packageName)
        ) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Unsupported OEM package: $packageName")
        }

        val current = readPackageState(context, packageName)
        when (current.presence) {
            PackagePresence.NOT_INSTALLED -> {
                return VerifiedOpResult(false, packageNotInstalled = true, message = "OEM package not installed: $packageName")
            }
            PackagePresence.UNKNOWN -> {
                return VerifiedOpResult(false, stateUnknown = true, message = "Package state unknown: ${current.errorMessage}")
            }
            PackagePresence.INSTALLED -> {
                if (!current.suspended) {
                    return VerifiedOpResult(true, skippedAlreadyInState = true, message = "Already unsuspended: $packageName")
                }
            }
        }

        val provider = detectProvider(context, forceRefreshRoot = true)
        if (provider == PrivilegeProvider.NONE) {
            return VerifiedOpResult(false, privilegeLost = true, message = "Permission Required: Root or Shizuku unavailable")
        }

        val userIdStr = getCurrentAndroidUserId().toString()
        val res = executeCommand(context, listOf("pm", "unsuspend", "--user", userIdStr, packageName))
        val after = readPackageState(context, packageName)
        val verified = res.isExitSuccess && after.presence == PackagePresence.INSTALLED && !after.suspended

        return if (verified) {
            VerifiedOpResult(
                success = true,
                message = "Global OEM Freeze restored for $packageName",
                providerUsed = if (res.commandType == CommandType.ROOT) PrivilegeProvider.ROOT else PrivilegeProvider.SHIZUKU
            )
        } else {
            val privLost = detectProvider(context, forceRefreshRoot = true) == PrivilegeProvider.NONE
            val detail = res.stderr.ifBlank { res.stdout.ifBlank { "Verification failed (suspended=${after.suspended})" } }
            VerifiedOpResult(false, privilegeLost = privLost, message = detail)
        }
    }

    suspend fun freezePackage(context: Context, packageName: String): VerifiedOpResult {
        if (!ProtectedPackages.isValidPackageName(packageName)) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Invalid package name: $packageName")
        }
        if (ProtectedPackages.isProtectedForNewOperation(context, packageName)) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Blocked protected/persistent package: $packageName")
        }

        val before = readPackageState(context, packageName)
        when (before.presence) {
            PackagePresence.NOT_INSTALLED -> {
                return VerifiedOpResult(false, packageNotInstalled = true, message = "Package not installed: $packageName")
            }
            PackagePresence.UNKNOWN -> {
                return VerifiedOpResult(
                    false,
                    stateUnknown = true,
                    message = "Package state unknown before freeze ($packageName): ${before.errorMessage}"
                )
            }
            PackagePresence.INSTALLED -> {
                if (before.suspended) {
                    return VerifiedOpResult(
                        success = true,
                        skippedAlreadyInState = true,
                        message = "Already suspended before app action (preserved): $packageName"
                    )
                }
            }
        }

        val provider = detectProvider(context)
        if (provider == PrivilegeProvider.NONE) {
            return VerifiedOpResult(false, privilegeLost = true, message = "No Root or Shizuku privilege available")
        }

        val userIdStr = getCurrentAndroidUserId().toString()
        executeCommand(context, listOf("am", "force-stop", packageName))

        val suspendRes = executeCommand(context, listOf("pm", "suspend", "--user", userIdStr, packageName))
        val after = readPackageState(context, packageName)
        val verified = suspendRes.isExitSuccess && after.presence == PackagePresence.INSTALLED && after.suspended

        return if (verified) {
            VerifiedOpResult(
                success = true,
                message = "Frozen & verified (user $userIdStr): $packageName",
                providerUsed = if (suspendRes.commandType == CommandType.ROOT) PrivilegeProvider.ROOT else PrivilegeProvider.SHIZUKU
            )
        } else {
            val privLost = detectProvider(context, forceRefreshRoot = true) == PrivilegeProvider.NONE
            val err = suspendRes.stderr.ifBlank {
                suspendRes.stdout.ifBlank {
                    after.errorMessage.ifBlank { "Exit=${suspendRes.exitCode}, suspended=${after.suspended}" }
                }
            }
            VerifiedOpResult(
                success = false,
                privilegeLost = privLost,
                packageNotInstalled = after.presence == PackagePresence.NOT_INSTALLED,
                stateUnknown = after.presence == PackagePresence.UNKNOWN,
                message = "Freeze failed/unverified for $packageName: $err"
            )
        }
    }

    suspend fun disablePackage(context: Context, packageName: String): VerifiedOpResult {
        if (!ProtectedPackages.isValidPackageName(packageName)) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Invalid package name: $packageName")
        }
        if (ProtectedPackages.isProtectedForNewOperation(context, packageName)) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Blocked protected/persistent package: $packageName")
        }

        val before = readPackageState(context, packageName)
        when (before.presence) {
            PackagePresence.NOT_INSTALLED -> {
                return VerifiedOpResult(false, packageNotInstalled = true, message = "Package not installed: $packageName")
            }
            PackagePresence.UNKNOWN -> {
                return VerifiedOpResult(
                    false,
                    stateUnknown = true,
                    message = "Package state unknown before disable ($packageName): ${before.errorMessage}"
                )
            }
            PackagePresence.INSTALLED -> {
                if (!before.isEnabled ||
                    before.enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                    before.enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                    before.enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
                ) {
                    return VerifiedOpResult(
                        success = true,
                        skippedAlreadyInState = true,
                        message = "Already disabled before app action (preserved): $packageName"
                    )
                }
            }
        }

        val provider = detectProvider(context)
        if (provider == PrivilegeProvider.NONE) {
            return VerifiedOpResult(false, privilegeLost = true, message = "No Root or Shizuku privilege available")
        }

        val userIdStr = getCurrentAndroidUserId().toString()
        val disableRes = executeCommand(context, listOf("pm", "disable-user", "--user", userIdStr, packageName))
        val after = readPackageState(context, packageName)
        val verified = disableRes.isExitSuccess &&
            after.presence == PackagePresence.INSTALLED &&
            !after.isEnabled &&
            (after.enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                after.enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED)

        return if (verified) {
            VerifiedOpResult(
                success = true,
                message = "Disabled & verified (user $userIdStr): $packageName",
                providerUsed = if (disableRes.commandType == CommandType.ROOT) PrivilegeProvider.ROOT else PrivilegeProvider.SHIZUKU
            )
        } else {
            val privLost = detectProvider(context, forceRefreshRoot = true) == PrivilegeProvider.NONE
            val err = disableRes.stderr.ifBlank {
                disableRes.stdout.ifBlank {
                    after.errorMessage.ifBlank { "Exit=${disableRes.exitCode}, setting=${after.enabledSetting}" }
                }
            }
            VerifiedOpResult(
                success = false,
                privilegeLost = privLost,
                packageNotInstalled = after.presence == PackagePresence.NOT_INSTALLED,
                stateUnknown = after.presence == PackagePresence.UNKNOWN,
                message = "Disable failed/unverified for $packageName: $err"
            )
        }
    }

    suspend fun restoreSuspendedPackage(
        context: Context,
        packageName: String,
        originalSuspended: Boolean
    ): VerifiedOpResult {
        if (!ProtectedPackages.isValidPackageName(packageName)) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Invalid package name: $packageName")
        }
        if (originalSuspended) {
            return VerifiedOpResult(
                success = true,
                skippedAlreadyInState = true,
                message = "Preserved external/admin suspend state: $packageName"
            )
        }

        val current = readPackageState(context, packageName)
        when (current.presence) {
            PackagePresence.NOT_INSTALLED -> {
                return VerifiedOpResult(
                    success = false,
                    packageNotInstalled = true,
                    message = "Package no longer installed: $packageName"
                )
            }
            PackagePresence.UNKNOWN -> {
                return VerifiedOpResult(
                    success = false,
                    stateUnknown = true,
                    message = "Cannot verify state for $packageName (${current.errorMessage}); ownership preserved"
                )
            }
            PackagePresence.INSTALLED -> {
                if (!current.suspended) {
                    return VerifiedOpResult(
                        success = true,
                        skippedAlreadyInState = true,
                        message = "Already unsuspended: $packageName"
                    )
                }
            }
        }

        val provider = detectProvider(context)
        if (provider == PrivilegeProvider.NONE) {
            return VerifiedOpResult(false, privilegeLost = true, message = "No Root or Shizuku privilege available")
        }

        val userIdStr = getCurrentAndroidUserId().toString()
        val res = executeCommand(context, listOf("pm", "unsuspend", "--user", userIdStr, packageName))
        val after = readPackageState(context, packageName)
        val verified = res.isExitSuccess && after.presence == PackagePresence.INSTALLED && !after.suspended

        return if (verified) {
            VerifiedOpResult(
                success = true,
                message = "Restored (unsuspended) & verified (user $userIdStr): $packageName",
                providerUsed = if (res.commandType == CommandType.ROOT) PrivilegeProvider.ROOT else PrivilegeProvider.SHIZUKU
            )
        } else {
            val privLost = detectProvider(context, forceRefreshRoot = true) == PrivilegeProvider.NONE
            val err = res.stderr.ifBlank {
                res.stdout.ifBlank {
                    after.errorMessage.ifBlank { "Exit=${res.exitCode}, suspended=${after.suspended}" }
                }
            }
            VerifiedOpResult(
                success = false,
                privilegeLost = privLost,
                packageNotInstalled = after.presence == PackagePresence.NOT_INSTALLED,
                stateUnknown = after.presence == PackagePresence.UNKNOWN,
                message = "Restore failed/unverified for $packageName: $err"
            )
        }
    }

    suspend fun restoreDisabledPackage(
        context: Context,
        packageName: String,
        originalEnabledSetting: Int
    ): VerifiedOpResult {
        if (!ProtectedPackages.isValidPackageName(packageName)) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Invalid package name: $packageName")
        }
        if (originalEnabledSetting != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
            originalEnabledSetting != PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        ) {
            return VerifiedOpResult(
                success = true,
                skippedAlreadyInState = true,
                message = "Preserved original disabled state ($originalEnabledSetting): $packageName"
            )
        }

        val current = readPackageState(context, packageName)
        when (current.presence) {
            PackagePresence.NOT_INSTALLED -> {
                return VerifiedOpResult(
                    success = false,
                    packageNotInstalled = true,
                    message = "Package no longer installed: $packageName"
                )
            }
            PackagePresence.UNKNOWN -> {
                return VerifiedOpResult(
                    success = false,
                    stateUnknown = true,
                    message = "Cannot verify state for $packageName (${current.errorMessage}); ownership preserved"
                )
            }
            PackagePresence.INSTALLED -> {
                if (current.isEnabled && current.enabledSetting == originalEnabledSetting) {
                    return VerifiedOpResult(
                        success = true,
                        skippedAlreadyInState = true,
                        message = "Already at exact original enabled setting ($originalEnabledSetting): $packageName"
                    )
                }
            }
        }

        val provider = detectProvider(context)
        if (provider == PrivilegeProvider.NONE) {
            return VerifiedOpResult(false, privilegeLost = true, message = "No Root or Shizuku privilege available")
        }

        val userIdStr = getCurrentAndroidUserId().toString()
        val res = if (originalEnabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
            executeCommand(context, listOf("pm", "default-state", "--user", userIdStr, packageName))
        } else {
            executeCommand(context, listOf("pm", "enable", "--user", userIdStr, packageName))
        }

        val after = readPackageState(context, packageName)
        val exactMatch = res.isExitSuccess &&
            after.presence == PackagePresence.INSTALLED &&
            after.isEnabled &&
            after.enabledSetting == originalEnabledSetting

        return if (exactMatch) {
            VerifiedOpResult(
                success = true,
                message = "Restored exact state ($originalEnabledSetting, user $userIdStr) & verified: $packageName",
                providerUsed = if (res.commandType == CommandType.ROOT) PrivilegeProvider.ROOT else PrivilegeProvider.SHIZUKU
            )
        } else {
            val privLost = detectProvider(context, forceRefreshRoot = true) == PrivilegeProvider.NONE
            val detail = if (!res.isExitSuccess) {
                "Command failed (exit=${res.exitCode}): ${res.stderr.ifBlank { res.stdout }}"
            } else {
                "UNVERIFIED exact state mismatch: expected=$originalEnabledSetting, actual=${after.enabledSetting}, enabled=${after.isEnabled}"
            }
            VerifiedOpResult(
                success = false,
                privilegeLost = privLost,
                packageNotInstalled = after.presence == PackagePresence.NOT_INSTALLED,
                stateUnknown = after.presence == PackagePresence.UNKNOWN,
                message = "Restore FAILED for $packageName: $detail"
            )
        }
    }

    suspend fun forceStopPackage(context: Context, packageName: String): VerifiedOpResult {
        if (!ProtectedPackages.isValidPackageName(packageName)) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Invalid package name: $packageName")
        }
        if (ProtectedPackages.isProtectedForNewOperation(context, packageName)) {
            return VerifiedOpResult(false, blockedByPolicy = true, message = "Blocked protected/persistent package: $packageName")
        }

        val res = executeCommand(context, listOf("am", "force-stop", packageName))
        if (!res.isExitSuccess) {
            val privLost = detectProvider(context, forceRefreshRoot = true) == PrivilegeProvider.NONE
            return VerifiedOpResult(false, privilegeLost = privLost, message = "Force-stop failed: $packageName")
        }

        val afterState = readPackageState(context, packageName)
        val pidProbe = executeCommand(context, listOf("pidof", packageName))
        val confirmedNoPid = !pidProbe.timedOut && pidProbe.exitCode == 1 && pidProbe.stdout.trim().isEmpty()
        val confirmedStoppedFlag = afterState.presence == PackagePresence.INSTALLED && afterState.stopped
        val verified = confirmedStoppedFlag || confirmedNoPid

        return if (verified) {
            VerifiedOpResult(
                success = true,
                message = "Killed & verified: $packageName",
                providerUsed = if (res.commandType == CommandType.ROOT) PrivilegeProvider.ROOT else PrivilegeProvider.SHIZUKU
            )
        } else {
            VerifiedOpResult(false, message = "Process kill could not be verified: $packageName")
        }
    }

    suspend fun getRunningThirdPartyPackages(context: Context): List<String> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val thirdParty = HashSet<String>()
        try {
            val installed = pm.getInstalledApplications(0)
            for (app in installed) {
                if ((app.flags and ApplicationInfo.FLAG_SYSTEM) == 0) {
                    thirdParty.add(app.packageName)
                }
            }
        } catch (_: Throwable) {
            return@withContext emptyList()
        }

        val protected = ProtectedPackages.getProtectedPackages(context)
        val runningCandidates = LinkedHashSet<String>()

        val psRes = executeCommand(context, listOf("ps", "-A", "-o", "NAME"))
        if (psRes.isExitSuccess && psRes.stdout.isNotBlank()) {
            psRes.stdout.lineSequence().forEach { rawLine ->
                val procName = rawLine.trim().substringBefore(':')
                if (thirdParty.contains(procName) &&
                    !protected.contains(procName) &&
                    !ProtectedPackages.isHardBlockedAlias(procName)
                ) {
                    runningCandidates.add(procName)
                }
            }
            return@withContext runningCandidates.toList()
        }

        val procRegex = Regex("ProcessRecord\\{[^}]*\\s([a-zA-Z0-9_\\.]+)(?::[^/\\s]+)?/")
        val dumpsysRes = executeCommand(context, listOf("dumpsys", "activity", "processes"))
        if (dumpsysRes.isExitSuccess && dumpsysRes.stdout.isNotBlank()) {
            procRegex.findAll(dumpsysRes.stdout).forEach { match ->
                val pkg = match.groupValues[1]
                if (thirdParty.contains(pkg) &&
                    !protected.contains(pkg) &&
                    !ProtectedPackages.isHardBlockedAlias(pkg)
                ) {
                    runningCandidates.add(pkg)
                }
            }
        }

        return@withContext runningCandidates.toList()
    }
}

fun isRootAvailable(): Boolean {
    return ShellExecutor.isRootAvailableBlocking()
}
