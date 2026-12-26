package com.example.backgroundkiller

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

enum class OperationType {
    FREEZE,
    DISABLE,
    RESTORE_FREEZE,
    RESTORE_DISABLE
}

enum class JobStatus {
    NONE,
    RUNNING,
    INTERRUPTED,
    PAUSED_NO_PRIVILEGE,
    COMPLETED
}

enum class ItemOpStatus {
    PENDING,
    SUCCEEDED,
    FAILED,
    SKIPPED
}

data class ManagedAppRecord(
    val packageName: String,
    val originalSuspended: Boolean,
    val originalEnabledSetting: Int,
    val appliedProvider: String,
    val updatedAt: Long
)

data class JournalItem(
    val packageName: String,
    val targetOp: OperationType,
    val status: ItemOpStatus,
    val originalSuspended: Boolean,
    val originalEnabledSetting: Int,
    val error: String
)

data class ActiveJobRecord(
    val jobId: String,
    val jobType: OperationType,
    val status: JobStatus,
    val provider: String,
    val startedAt: Long,
    val updatedAt: Long,
    val items: List<JournalItem>
)

object OperationJournal {

    private const val JOURNAL_FILE_NAME = "operation_journal.json"
    private const val JOURNAL_TMP_NAME = "operation_journal.json.tmp"
    private const val JOURNAL_BAK_NAME = "operation_journal.json.bak"
    private const val JOURNAL_BAK_TMP_NAME = "operation_journal.json.bak.tmp"
    private val lock = Any()

    @Volatile
    private var corruptionWarningMessage: String? = null

    private fun journalFile(context: Context): File {
        return File(context.applicationContext.filesDir, JOURNAL_FILE_NAME)
    }

    private fun tempFile(context: Context): File {
        return File(context.applicationContext.filesDir, JOURNAL_TMP_NAME)
    }

    private fun backupFile(context: Context): File {
        return File(context.applicationContext.filesDir, JOURNAL_BAK_NAME)
    }

    private fun backupTempFile(context: Context): File {
        return File(context.applicationContext.filesDir, JOURNAL_BAK_TMP_NAME)
    }

    private fun isValidJournalSchema(json: JSONObject): Boolean {
        return json.has("managedFrozen") &&
            json.optJSONObject("managedFrozen") != null &&
            json.has("managedDisabled") &&
            json.optJSONObject("managedDisabled") != null
    }

    private fun readValidJsonFromFile(file: File): JSONObject? {
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return null
            val json = JSONObject(raw)
            if (isValidJournalSchema(json)) json else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeFileSynced(file: File, content: String): Boolean {
        return try {
            FileOutputStream(file).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun quarantineFile(file: File, suffix: String) {
        if (!file.exists()) return
        try {
            val quarantine = File(file.parentFile, "${file.name}.corrupt.$suffix")
            if (!file.renameTo(quarantine)) {
                file.copyTo(quarantine, overwrite = true)
            }
        } catch (_: Throwable) {
        }
    }

    private fun readRootLocked(context: Context): JSONObject {
        val dst = journalFile(context)
        val bak = backupFile(context)
        val tmp = tempFile(context)

        readValidJsonFromFile(dst)?.let { return it }

        readValidJsonFromFile(bak)?.let { recoveredFromBak ->
            val warning = "Primary operation journal was unreadable; recovered from verified backup."
            corruptionWarningMessage = warning
            LogManager.addLog("> Warning: $warning")
            writePrimaryOnlyAtomicLocked(context, recoveredFromBak)
            return recoveredFromBak
        }

        readValidJsonFromFile(tmp)?.let { recoveredFromTmp ->
            val warning = "Recovered interrupted journal state from pending temp file."
            corruptionWarningMessage = warning
            LogManager.addLog("> Warning: $warning")
            writePrimaryOnlyAtomicLocked(context, recoveredFromTmp)
            return recoveredFromTmp
        }

        val hadFilesOnDisk = dst.exists() || bak.exists() || tmp.exists()
        if (hadFilesOnDisk) {
            val ts = System.currentTimeMillis().toString()
            quarantineFile(dst, ts)
            quarantineFile(bak, ts)
            quarantineFile(tmp, ts)
            val warning = "Both journal and backup were corrupted. Preserved as corrupt files for inspection."
            corruptionWarningMessage = warning
            LogManager.addLog("> Error: $warning")
        }

        return createEmptyRoot()
    }

    private fun createEmptyRoot(): JSONObject {
        return JSONObject().apply {
            put("managedFrozen", JSONObject())
            put("managedDisabled", JSONObject())
            put("activeJob", JSONObject.NULL)
        }
    }

    private fun writePrimaryOnlyAtomicLocked(context: Context, root: JSONObject): Boolean {
        val tmp = tempFile(context)
        val dst = journalFile(context)
        val payload = root.toString()

        if (!writeFileSynced(tmp, payload)) {
            return false
        }
        if (tmp.renameTo(dst)) {
            return true
        }
        val copied = writeFileSynced(dst, payload)
        try { tmp.delete() } catch (_: Throwable) {}
        return copied
    }

    private fun writeRootAtomicLocked(context: Context, root: JSONObject) {
        val dst = journalFile(context)
        val bak = backupFile(context)
        val bakTmp = backupTempFile(context)

        val existingValidPrimary = readValidJsonFromFile(dst)
        if (existingValidPrimary != null) {
            if (writeFileSynced(bakTmp, existingValidPrimary.toString())) {
                if (!bakTmp.renameTo(bak)) {
                    writeFileSynced(bak, existingValidPrimary.toString())
                    try { bakTmp.delete() } catch (_: Throwable) {}
                }
            }
        }

        writePrimaryOnlyAtomicLocked(context, root)
    }

    fun consumeCorruptionWarning(): String? {
        synchronized(lock) {
            val msg = corruptionWarningMessage
            corruptionWarningMessage = null
            return msg
        }
    }

    fun migrateLegacyPrefsIfNeeded(context: Context) {
        synchronized(lock) {
            val appCtx = context.applicationContext
            val statePref = appCtx.getSharedPreferences("AppStates", Context.MODE_PRIVATE)
            val legacyFrozen = statePref.getStringSet("frozen_apps", null)
            val legacyDisabled = statePref.getStringSet("disabled_apps", null)
            if (legacyFrozen.isNullOrEmpty() && legacyDisabled.isNullOrEmpty()) return

            val root = readRootLocked(appCtx)
            val frozenObj = root.optJSONObject("managedFrozen") ?: JSONObject()
            val disabledObj = root.optJSONObject("managedDisabled") ?: JSONObject()
            val now = System.currentTimeMillis()
            var anyUnknownState = false

            legacyFrozen?.forEach { pkg ->
                if (ProtectedPackages.isValidPackageName(pkg) && !frozenObj.has(pkg)) {
                    val state = ShellExecutor.readPackageState(appCtx, pkg)
                    when (state.presence) {
                        PackagePresence.INSTALLED -> {
                            if (state.suspended) {
                                frozenObj.put(
                                    pkg,
                                    JSONObject().apply {
                                        put("packageName", pkg)
                                        put("originalSuspended", false)
                                        put("originalEnabledSetting", state.enabledSetting)
                                        put("appliedProvider", "LEGACY")
                                        put("updatedAt", now)
                                    }
                                )
                            }
                        }
                        PackagePresence.UNKNOWN -> anyUnknownState = true
                        PackagePresence.NOT_INSTALLED -> {}
                    }
                }
            }

            legacyDisabled?.forEach { pkg ->
                if (ProtectedPackages.isValidPackageName(pkg) && !disabledObj.has(pkg)) {
                    val state = ShellExecutor.readPackageState(appCtx, pkg)
                    when (state.presence) {
                        PackagePresence.INSTALLED -> {
                            if (!state.isEnabled) {
                                disabledObj.put(
                                    pkg,
                                    JSONObject().apply {
                                        put("packageName", pkg)
                                        put("originalSuspended", state.suspended)
                                        put("originalEnabledSetting", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                                        put("appliedProvider", "LEGACY")
                                        put("updatedAt", now)
                                    }
                                )
                            }
                        }
                        PackagePresence.UNKNOWN -> anyUnknownState = true
                        PackagePresence.NOT_INSTALLED -> {}
                    }
                }
            }

            root.put("managedFrozen", frozenObj)
            root.put("managedDisabled", disabledObj)
            writeRootAtomicLocked(appCtx, root)

            if (!anyUnknownState) {
                statePref.edit().remove("frozen_apps").remove("disabled_apps").apply()
            }
        }
    }

    fun startNewJob(
        context: Context,
        jobType: OperationType,
        provider: PrivilegeProvider,
        items: List<JournalItem>
    ): ActiveJobRecord {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val job = ActiveJobRecord(
                jobId = UUID.randomUUID().toString(),
                jobType = jobType,
                status = JobStatus.RUNNING,
                provider = provider.name,
                startedAt = now,
                updatedAt = now,
                items = items
            )
            val root = readRootLocked(context)
            root.put("activeJob", serializeJob(job))
            writeRootAtomicLocked(context, root)
            return job
        }
    }

    fun updateJobItemResult(
        context: Context,
        jobId: String,
        packageName: String,
        newStatus: ItemOpStatus,
        error: String = "",
        providerUsed: PrivilegeProvider = PrivilegeProvider.NONE,
        originalSuspended: Boolean? = null,
        originalEnabledSetting: Int? = null,
        removeUninstalledFromManaged: Boolean = false
    ) {
        synchronized(lock) {
            val root = readRootLocked(context)
            val jobJson = root.optJSONObject("activeJob") ?: return
            if (jobJson.optString("jobId") != jobId) return

            val jobType = try {
                OperationType.valueOf(jobJson.optString("jobType"))
            } catch (_: Throwable) {
                return
            }

            val itemsArr = jobJson.optJSONArray("items") ?: JSONArray()
            var origSusp = originalSuspended ?: false
            var origEn = originalEnabledSetting ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT

            for (i in 0 until itemsArr.length()) {
                val itemObj = itemsArr.optJSONObject(i) ?: continue
                if (itemObj.optString("packageName") == packageName) {
                    itemObj.put("status", newStatus.name)
                    itemObj.put("error", error)
                    if (originalSuspended != null) {
                        itemObj.put("originalSuspended", originalSuspended)
                    } else {
                        origSusp = itemObj.optBoolean("originalSuspended", false)
                    }
                    if (originalEnabledSetting != null) {
                        itemObj.put("originalEnabledSetting", originalEnabledSetting)
                    } else {
                        origEn = itemObj.optInt("originalEnabledSetting", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                    }
                    break
                }
            }

            val now = System.currentTimeMillis()
            jobJson.put("updatedAt", now)
            if (providerUsed != PrivilegeProvider.NONE) {
                jobJson.put("provider", providerUsed.name)
            }

            val frozenObj = root.optJSONObject("managedFrozen") ?: JSONObject()
            val disabledObj = root.optJSONObject("managedDisabled") ?: JSONObject()

            if (newStatus == ItemOpStatus.SUCCEEDED) {
                when (jobType) {
                    OperationType.FREEZE -> {
                        frozenObj.put(
                            packageName,
                            JSONObject().apply {
                                put("packageName", packageName)
                                put("originalSuspended", origSusp)
                                put("originalEnabledSetting", origEn)
                                put("appliedProvider", providerUsed.name)
                                put("updatedAt", now)
                            }
                        )
                    }
                    OperationType.DISABLE -> {
                        disabledObj.put(
                            packageName,
                            JSONObject().apply {
                                put("packageName", packageName)
                                put("originalSuspended", origSusp)
                                put("originalEnabledSetting", origEn)
                                put("appliedProvider", providerUsed.name)
                                put("updatedAt", now)
                            }
                        )
                    }
                    OperationType.RESTORE_FREEZE -> {
                        frozenObj.remove(packageName)
                    }
                    OperationType.RESTORE_DISABLE -> {
                        disabledObj.remove(packageName)
                    }
                }
            } else if (newStatus == ItemOpStatus.SKIPPED && removeUninstalledFromManaged) {
                when (jobType) {
                    OperationType.RESTORE_FREEZE -> frozenObj.remove(packageName)
                    OperationType.RESTORE_DISABLE -> disabledObj.remove(packageName)
                    else -> {}
                }
            }

            root.put("managedFrozen", frozenObj)
            root.put("managedDisabled", disabledObj)
            root.put("activeJob", jobJson)
            writeRootAtomicLocked(context, root)
        }
    }

    fun setJobStatus(context: Context, jobId: String, status: JobStatus) {
        synchronized(lock) {
            val root = readRootLocked(context)
            val jobJson = root.optJSONObject("activeJob") ?: return
            if (jobJson.optString("jobId") != jobId) return
            jobJson.put("status", status.name)
            jobJson.put("updatedAt", System.currentTimeMillis())
            root.put("activeJob", jobJson)
            writeRootAtomicLocked(context, root)
        }
    }

    fun markInterruptedIfNotRunning(context: Context, serviceCurrentlyRunning: Boolean): ActiveJobRecord? {
        synchronized(lock) {
            val root = readRootLocked(context)
            val jobJson = root.optJSONObject("activeJob") ?: return null
            val job = deserializeJob(jobJson) ?: return null
            if (job.status == JobStatus.RUNNING && !serviceCurrentlyRunning) {
                jobJson.put("status", JobStatus.INTERRUPTED.name)
                jobJson.put("updatedAt", System.currentTimeMillis())
                root.put("activeJob", jobJson)
                writeRootAtomicLocked(context, root)
                return deserializeJob(jobJson)
            }
            return job
        }
    }

    fun getActiveJob(context: Context): ActiveJobRecord? {
        synchronized(lock) {
            val root = readRootLocked(context)
            val jobJson = root.optJSONObject("activeJob") ?: return null
            return deserializeJob(jobJson)
        }
    }

    fun clearActiveJob(context: Context) {
        synchronized(lock) {
            val root = readRootLocked(context)
            root.put("activeJob", JSONObject.NULL)
            writeRootAtomicLocked(context, root)
        }
    }

    fun getManagedFrozenMap(context: Context): Map<String, ManagedAppRecord> {
        synchronized(lock) {
            val root = readRootLocked(context)
            return parseManagedMap(root.optJSONObject("managedFrozen"))
        }
    }

    fun getManagedDisabledMap(context: Context): Map<String, ManagedAppRecord> {
        synchronized(lock) {
            val root = readRootLocked(context)
            return parseManagedMap(root.optJSONObject("managedDisabled"))
        }
    }

    fun hasPendingRecovery(context: Context): Boolean {
        val job = getActiveJob(context)
        if (job != null && (job.status == JobStatus.INTERRUPTED || job.status == JobStatus.PAUSED_NO_PRIVILEGE)) {
            return job.items.any { it.status == ItemOpStatus.PENDING }
        }
        return false
    }

    private fun parseManagedMap(obj: JSONObject?): Map<String, ManagedAppRecord> {
        if (obj == null) return emptyMap()
        val result = LinkedHashMap<String, ManagedAppRecord>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = obj.optJSONObject(key) ?: continue
            val pkg = entry.optString("packageName", key)
            result[pkg] = ManagedAppRecord(
                packageName = pkg,
                originalSuspended = entry.optBoolean("originalSuspended", false),
                originalEnabledSetting = entry.optInt(
                    "originalEnabledSetting",
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                ),
                appliedProvider = entry.optString("appliedProvider", "UNKNOWN"),
                updatedAt = entry.optLong("updatedAt", 0L)
            )
        }
        return result
    }

    private fun serializeJob(job: ActiveJobRecord): JSONObject {
        val arr = JSONArray()
        for (item in job.items) {
            arr.put(
                JSONObject().apply {
                    put("packageName", item.packageName)
                    put("targetOp", item.targetOp.name)
                    put("status", item.status.name)
                    put("originalSuspended", item.originalSuspended)
                    put("originalEnabledSetting", item.originalEnabledSetting)
                    put("error", item.error)
                }
            )
        }
        return JSONObject().apply {
            put("jobId", job.jobId)
            put("jobType", job.jobType.name)
            put("status", job.status.name)
            put("provider", job.provider)
            put("startedAt", job.startedAt)
            put("updatedAt", job.updatedAt)
            put("items", arr)
        }
    }

    private fun deserializeJob(json: JSONObject): ActiveJobRecord? {
        return try {
            val jobType = OperationType.valueOf(json.optString("jobType"))
            val status = JobStatus.valueOf(json.optString("status"))
            val arr = json.optJSONArray("items") ?: JSONArray()
            val items = ArrayList<JournalItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                items.add(
                    JournalItem(
                        packageName = obj.optString("packageName"),
                        targetOp = OperationType.valueOf(obj.optString("targetOp", jobType.name)),
                        status = ItemOpStatus.valueOf(obj.optString("status", ItemOpStatus.PENDING.name)),
                        originalSuspended = obj.optBoolean("originalSuspended", false),
                        originalEnabledSetting = obj.optInt(
                            "originalEnabledSetting",
                            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                        ),
                        error = obj.optString("error", "")
                    )
                )
            }
            ActiveJobRecord(
                jobId = json.optString("jobId"),
                jobType = jobType,
                status = status,
                provider = json.optString("provider", PrivilegeProvider.NONE.name),
                startedAt = json.optLong("startedAt", 0L),
                updatedAt = json.optLong("updatedAt", 0L),
                items = items
            )
        } catch (_: Throwable) {
            null
        }
    }
}
