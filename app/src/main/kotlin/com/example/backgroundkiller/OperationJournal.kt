package com.example.backgroundkiller

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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
    private val lock = Any()

    private fun journalFile(context: Context): File {
        return File(context.applicationContext.filesDir, JOURNAL_FILE_NAME)
    }

    private fun tempFile(context: Context): File {
        return File(context.applicationContext.filesDir, JOURNAL_TMP_NAME)
    }

    private fun readRootLocked(context: Context): JSONObject {
        val file = journalFile(context)
        if (!file.exists()) {
            return createEmptyRoot()
        }
        return try {
            val raw = file.readText()
            if (raw.isBlank()) createEmptyRoot() else JSONObject(raw)
        } catch (_: Throwable) {
            createEmptyRoot()
        }
    }

    private fun createEmptyRoot(): JSONObject {
        return JSONObject().apply {
            put("managedFrozen", JSONObject())
            put("managedDisabled", JSONObject())
            put("activeJob", JSONObject.NULL)
        }
    }

    private fun writeRootAtomicLocked(context: Context, root: JSONObject) {
        val tmp = tempFile(context)
        val dst = journalFile(context)
        tmp.writeText(root.toString())
        if (dst.exists() && !dst.delete()) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
        } else if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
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

            legacyFrozen?.forEach { pkg ->
                if (ProtectedPackages.isValidPackageName(pkg) && !frozenObj.has(pkg)) {
                    val state = ShellExecutor.readPackageState(appCtx, pkg)
                    if (state.exists && state.suspended) {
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
            }

            legacyDisabled?.forEach { pkg ->
                if (ProtectedPackages.isValidPackageName(pkg) && !disabledObj.has(pkg)) {
                    val state = ShellExecutor.readPackageState(appCtx, pkg)
                    if (state.exists && !state.isEnabled) {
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
            }

            root.put("managedFrozen", frozenObj)
            root.put("managedDisabled", disabledObj)
            writeRootAtomicLocked(appCtx, root)

            statePref.edit().remove("frozen_apps").remove("disabled_apps").apply()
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
        originalEnabledSetting: Int? = null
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

            // Cumulative ownership updates ONLY upon verified SUCCEEDED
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

    fun removeManagedFrozenIfNotSuspended(context: Context, packageName: String) {
        synchronized(lock) {
            val root = readRootLocked(context)
            val frozenObj = root.optJSONObject("managedFrozen") ?: return
            if (frozenObj.has(packageName)) {
                frozenObj.remove(packageName)
                root.put("managedFrozen", frozenObj)
                writeRootAtomicLocked(context, root)
            }
        }
    }

    fun removeManagedDisabledIfEnabled(context: Context, packageName: String) {
        synchronized(lock) {
            val root = readRootLocked(context)
            val disabledObj = root.optJSONObject("managedDisabled") ?: return
            if (disabledObj.has(packageName)) {
                disabledObj.remove(packageName)
                root.put("managedDisabled", disabledObj)
                writeRootAtomicLocked(context, root)
            }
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
