package com.example.backgroundkiller

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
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
    private const val ENVELOPE_FORMAT_VERSION = 2
    private val lock = Any()

    @Volatile
    private var corruptionWarningMessage: String? = null

    @Volatile
    private var journalCorruptedLocked: Boolean = false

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

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    private fun isValidInnerSchema(json: JSONObject): Boolean {
        val frozen = json.optJSONObject("managedFrozen") ?: return false
        val disabled = json.optJSONObject("managedDisabled") ?: return false

        val frozenKeys = frozen.keys()
        while (frozenKeys.hasNext()) {
            val key = frozenKeys.next()
            val entry = frozen.optJSONObject(key) ?: return false
            val pkg = entry.optString("packageName", "")
            if (!ProtectedPackages.isValidPackageName(pkg)) return false
        }

        val disabledKeys = disabled.keys()
        while (disabledKeys.hasNext()) {
            val key = disabledKeys.next()
            val entry = disabled.optJSONObject(key) ?: return false
            val pkg = entry.optString("packageName", "")
            if (!ProtectedPackages.isValidPackageName(pkg)) return false
        }

        if (json.has("activeJob") && !json.isNull("activeJob")) {
            val jobJson = json.optJSONObject("activeJob") ?: return false
            if (deserializeJob(jobJson) == null) return false
        }
        return true
    }

    private fun readValidJsonFromFile(file: File): JSONObject? {
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return null
            val wrapperOrLegacy = JSONObject(raw)

            // Format v2 envelope with SHA-256 integrity verification
            if (wrapperOrLegacy.optInt("format", 0) == ENVELOPE_FORMAT_VERSION &&
                wrapperOrLegacy.has("payloadStr") &&
                wrapperOrLegacy.has("sha256")
            ) {
                val payloadStr = wrapperOrLegacy.optString("payloadStr", "")
                val expectedHash = wrapperOrLegacy.optString("sha256", "")
                if (payloadStr.isBlank() || expectedHash.isBlank()) return null
                if (!sha256Hex(payloadStr).equals(expectedHash, ignoreCase = true)) return null
                val inner = JSONObject(payloadStr)
                return if (isValidInnerSchema(inner)) inner else null
            }

            // Legacy schema v1 fallback (strictly validated)
            if (isValidInnerSchema(wrapperOrLegacy)) wrapperOrLegacy else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun wrapWithIntegrityEnvelope(inner: JSONObject): String {
        val payloadStr = inner.toString()
        val hash = sha256Hex(payloadStr)
        return JSONObject().apply {
            put("format", ENVELOPE_FORMAT_VERSION)
            put("sha256", hash)
            put("payloadStr", payloadStr)
        }.toString()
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

    private fun readRootLocked(context: Context): JSONObject? {
        if (journalCorruptedLocked) {
            return null
        }

        val dst = journalFile(context)
        val bak = backupFile(context)
        val tmp = tempFile(context)

        // 1. Primary journal
        readValidJsonFromFile(dst)?.let { return it }

        // 2. Verified backup recovery (restores primary atomically without direct overwrite)
        readValidJsonFromFile(bak)?.let { recoveredFromBak ->
            val warning = "Primary operation journal was unreadable; recovered from verified backup."
            corruptionWarningMessage = warning
            LogManager.addLog("> Warning: $warning")
            commitPrimaryViaTempLocked(context, recoveredFromBak)
            return recoveredFromBak
        }

        // 3. Verified temp recovery (only if complete, checksum-valid & schema-valid)
        readValidJsonFromFile(tmp)?.let { recoveredFromTmp ->
            val warning = "Recovered complete journal state from verified temp file."
            corruptionWarningMessage = warning
            LogManager.addLog("> Warning: $warning")
            commitPrimaryViaTempLocked(context, recoveredFromTmp)
            return recoveredFromTmp
        }

        // 4. Primary and backup exist yet both failed validation -> halt safely & preserve evidence
        val hadPrimaryOrBackup = dst.exists() || bak.exists()
        if (hadPrimaryOrBackup) {
            val ts = System.currentTimeMillis().toString()
            quarantineFile(dst, ts)
            quarantineFile(bak, ts)
            quarantineFile(tmp, ts)
            journalCorruptedLocked = true
            val warning = "Both primary journal and backup are invalid. Operations halted safely to preserve records."
            corruptionWarningMessage = warning
            LogManager.addLog("> Error: $warning")
            return null
        }

        // Clean leftover invalid temp only if no primary/backup ever existed
        if (tmp.exists()) {
            try { tmp.delete() } catch (_: Throwable) {}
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

    // Strictly atomic replace: NEVER calls writeFileSynced(dst) or dst.delete() before rename
    private fun commitPrimaryViaTempLocked(context: Context, root: JSONObject): Boolean {
        val tmp = tempFile(context)
        val dst = journalFile(context)
        val envelopeContent = wrapWithIntegrityEnvelope(root)

        if (!writeFileSynced(tmp, envelopeContent)) {
            try { tmp.delete() } catch (_: Throwable) {}
            LogManager.addLog("> Error: Failed to write and sync temp journal; existing journal untouched.")
            return false
        }

        // Verify temp file independently before atomic rename
        if (readValidJsonFromFile(tmp) == null) {
            try { tmp.delete() } catch (_: Throwable) {}
            LogManager.addLog("> Error: Temp journal verification failed; existing journal untouched.")
            return false
        }

        if (!tmp.renameTo(dst)) {
            try { tmp.delete() } catch (_: Throwable) {}
            val msg = "Atomic rename to primary journal failed; previous journal preserved safely."
            corruptionWarningMessage = msg
            LogManager.addLog("> Error: $msg")
            return false
        }

        return true
    }

    private fun writeRootAtomicLocked(context: Context, root: JSONObject): Boolean {
        if (journalCorruptedLocked) {
            LogManager.addLog("> Error: Journal write blocked because recovery lock is active.")
            return false
        }

        val dst = journalFile(context)
        val bak = backupFile(context)
        val bakTmp = backupTempFile(context)

        // Step 1: Atomically preserve current valid primary into .bak BEFORE replacing primary
        val existingValidPrimary = readValidJsonFromFile(dst)
        if (existingValidPrimary != null) {
            val bakEnvelope = wrapWithIntegrityEnvelope(existingValidPrimary)
            if (writeFileSynced(bakTmp, bakEnvelope) && readValidJsonFromFile(bakTmp) != null) {
                if (!bakTmp.renameTo(bak)) {
                    try { bakTmp.delete() } catch (_: Throwable) {}
                    LogManager.addLog("> Warning: Backup atomic rename failed; keeping existing backup intact.")
                }
            } else {
                try { bakTmp.delete() } catch (_: Throwable) {}
            }
        }

        // Step 2: Atomically commit new state to primary (aborts cleanly if rename fails)
        return commitPrimaryViaTempLocked(context, root)
    }

    fun consumeCorruptionWarning(): String? {
        synchronized(lock) {
            val msg = corruptionWarningMessage
            corruptionWarningMessage = null
            return msg
        }
    }

    fun isJournalLockedDueToCorruption(): Boolean {
        synchronized(lock) {
            return journalCorruptedLocked
        }
    }

    fun migrateLegacyPrefsIfNeeded(context: Context) {
        synchronized(lock) {
            val appCtx = context.applicationContext
            val statePref = appCtx.getSharedPreferences("AppStates", Context.MODE_PRIVATE)
            val legacyFrozen = statePref.getStringSet("frozen_apps", null)
            val legacyDisabled = statePref.getStringSet("disabled_apps", null)
            if (legacyFrozen.isNullOrEmpty() && legacyDisabled.isNullOrEmpty()) return

            val root = readRootLocked(appCtx) ?: return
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
            val committed = writeRootAtomicLocked(appCtx, root)

            if (committed && !anyUnknownState) {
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
            val root = readRootLocked(context)
            if (root == null) {
                return ActiveJobRecord(
                    jobId = "ABORTED_CORRUPT_JOURNAL",
                    jobType = jobType,
                    status = JobStatus.PAUSED_NO_PRIVILEGE,
                    provider = provider.name,
                    startedAt = now,
                    updatedAt = now,
                    items = emptyList()
                )
            }

            val job = ActiveJobRecord(
                jobId = UUID.randomUUID().toString(),
                jobType = jobType,
                status = JobStatus.RUNNING,
                provider = provider.name,
                startedAt = now,
                updatedAt = now,
                items = items
            )
            root.put("activeJob", serializeJob(job))
            if (!writeRootAtomicLocked(context, root)) {
                return job.copy(status = JobStatus.PAUSED_NO_PRIVILEGE, items = emptyList())
            }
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
            val root = readRootLocked(context) ?: return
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
            val root = readRootLocked(context) ?: return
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
            val root = readRootLocked(context) ?: return null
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
            val root = readRootLocked(context) ?: return null
            val jobJson = root.optJSONObject("activeJob") ?: return null
            return deserializeJob(jobJson)
        }
    }

    fun clearActiveJob(context: Context) {
        synchronized(lock) {
            val root = readRootLocked(context) ?: return
            root.put("activeJob", JSONObject.NULL)
            writeRootAtomicLocked(context, root)
        }
    }

    fun getManagedFrozenMap(context: Context): Map<String, ManagedAppRecord> {
        synchronized(lock) {
            val root = readRootLocked(context) ?: return emptyMap()
            return parseManagedMap(root.optJSONObject("managedFrozen"))
        }
    }

    fun getManagedDisabledMap(context: Context): Map<String, ManagedAppRecord> {
        synchronized(lock) {
            val root = readRootLocked(context) ?: return emptyMap()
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
