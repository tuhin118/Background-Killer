package com.example.backgroundkiller

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

enum class ThermalOwnerFeature {
    GLOBAL_OEM_FREEZE,
    PER_GAME_MODE
}

enum class ThermalResourceType {
    OEM_GLOBAL,
    GAME_MODE
}

enum class ThermalRecordStatus {
    IN_PROGRESS,
    ACTIVE
}

data class ThermalOwnershipRecord(
    val resourceKey: String,
    val resourceType: ThermalResourceType,
    val ownerFeature: ThermalOwnerFeature,
    val packageName: String,
    val baselineState: String,
    val baselineConfig: String,
    val appliedState: String,
    val provider: String,
    val status: ThermalRecordStatus,
    val updatedAt: Long
)

object ThermalPolicyCoordinator {

    private const val FILE_NAME = "thermal_policy_journal.json"
    private const val TMP_NAME = "thermal_policy_journal.json.tmp"
    private const val BAK_NAME = "thermal_policy_journal.json.bak"
    private const val BAK_TMP_NAME = "thermal_policy_journal.json.bak.tmp"
    private const val FORMAT_VERSION = 1

    val executionMutex = Mutex()
    private val fileLock = Any()

    @Volatile
    private var journalCorruptedLocked: Boolean = false

    private val _records = MutableStateFlow<Map<String, ThermalOwnershipRecord>>(emptyMap())
    val records: StateFlow<Map<String, ThermalOwnershipRecord>> = _records.asStateFlow()

    fun oemGlobalKey(packageName: String): String = "OEM_GLOBAL:$packageName"
    fun gameModeKey(packageName: String): String = "GAME_MODE:$packageName"

    private fun mainFile(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)
    private fun tmpFile(context: Context) = File(context.applicationContext.filesDir, TMP_NAME)
    private fun bakFile(context: Context) = File(context.applicationContext.filesDir, BAK_NAME)
    private fun bakTmpFile(context: Context) = File(context.applicationContext.filesDir, BAK_TMP_NAME)

    fun refreshInMemory(context: Context) {
        synchronized(fileLock) {
            val root = readRootLocked(context) ?: return
            _records.value = parseRecordsMap(root.optJSONObject("records"))
        }
    }

    fun isJournalLockedDueToCorruption(): Boolean {
        synchronized(fileLock) {
            return journalCorruptedLocked
        }
    }

    fun getRecord(context: Context, resourceKey: String): ThermalOwnershipRecord? {
        synchronized(fileLock) {
            val root = readRootLocked(context) ?: return null
            val map = parseRecordsMap(root.optJSONObject("records"))
            return map[resourceKey]
        }
    }

    fun getActiveRecordsByFeature(
        context: Context,
        ownerFeature: ThermalOwnerFeature
    ): List<ThermalOwnershipRecord> {
        synchronized(fileLock) {
            val root = readRootLocked(context) ?: return emptyList()
            val map = parseRecordsMap(root.optJSONObject("records"))
            _records.value = map
            return map.values.filter {
                it.ownerFeature == ownerFeature && it.status == ThermalRecordStatus.ACTIVE
            }
        }
    }

    fun hasAnyActiveRecords(context: Context): Boolean {
        synchronized(fileLock) {
            val root = readRootLocked(context) ?: return false
            val map = parseRecordsMap(root.optJSONObject("records"))
            return map.values.any { it.status == ThermalRecordStatus.ACTIVE }
        }
    }

    fun checkCrossFeatureConflict(
        context: Context,
        packageName: String,
        requestingFeature: ThermalOwnerFeature
    ): String? {
        if (AppOperationService.isServiceRunning) {
            return "App Freeze/Disable/Restore operation is currently active."
        }
        val activeOpJob = OperationJournal.getActiveJob(context)
        if (activeOpJob != null && activeOpJob.status == JobStatus.RUNNING) {
            return "An active app operation job is running in OperationJournal."
        }
        if (isJournalLockedDueToCorruption()) {
            return "Thermal ownership journal is locked due to file corruption."
        }

        if (requestingFeature == ThermalOwnerFeature.PER_GAME_MODE) {
            if (ProtectedPackages.reservedGlobalOemPackages.contains(packageName)) {
                return "Reserved Global OEM package cannot be managed by Per-Game Mode."
            }
            if (OperationJournal.getManagedFrozenMap(context).containsKey(packageName)) {
                return "Package is currently frozen by Freeze Apps."
            }
            if (OperationJournal.getManagedDisabledMap(context).containsKey(packageName)) {
                return "Package is currently disabled by Disable Apps."
            }
        }

        val targetKey = when (requestingFeature) {
            ThermalOwnerFeature.GLOBAL_OEM_FREEZE -> oemGlobalKey(packageName)
            ThermalOwnerFeature.PER_GAME_MODE -> gameModeKey(packageName)
        }
        val existing = getRecord(context, targetKey)
        if (existing != null && existing.ownerFeature != requestingFeature) {
            return "Resource is currently owned by ${existing.ownerFeature.name}."
        }
        return null
    }

    fun beginInProgressRecord(
        context: Context,
        record: ThermalOwnershipRecord
    ): Boolean {
        synchronized(fileLock) {
            val root = readRootLocked(context) ?: return false
            val recordsObj = root.optJSONObject("records") ?: JSONObject()
            val existing = parseSingleRecord(recordsObj.optJSONObject(record.resourceKey))
            if (existing != null && existing.ownerFeature != record.ownerFeature) {
                return false
            }
            recordsObj.put(record.resourceKey, serializeRecord(record))
            root.put("records", recordsObj)
            val ok = writeRootAtomicLocked(context, root)
            if (ok) {
                _records.value = parseRecordsMap(recordsObj)
            }
            return ok
        }
    }

    fun markActiveRecord(
        context: Context,
        resourceKey: String,
        appliedState: String,
        provider: String
    ): Boolean {
        synchronized(fileLock) {
            val root = readRootLocked(context) ?: return false
            val recordsObj = root.optJSONObject("records") ?: return false
            val rec = parseSingleRecord(recordsObj.optJSONObject(resourceKey)) ?: return false
            val updated = rec.copy(
                appliedState = appliedState,
                provider = provider,
                status = ThermalRecordStatus.ACTIVE,
                updatedAt = System.currentTimeMillis()
            )
            recordsObj.put(resourceKey, serializeRecord(updated))
            root.put("records", recordsObj)
            val ok = writeRootAtomicLocked(context, root)
            if (ok) {
                _records.value = parseRecordsMap(recordsObj)
            }
            return ok
        }
    }

    fun removeRecordIfOwned(
        context: Context,
        resourceKey: String,
        ownerFeature: ThermalOwnerFeature
    ): Boolean {
        synchronized(fileLock) {
            val root = readRootLocked(context) ?: return false
            val recordsObj = root.optJSONObject("records") ?: return true
            val existing = parseSingleRecord(recordsObj.optJSONObject(resourceKey)) ?: return true
            if (existing.ownerFeature != ownerFeature) {
                return false
            }
            recordsObj.remove(resourceKey)
            root.put("records", recordsObj)
            val ok = writeRootAtomicLocked(context, root)
            if (ok) {
                _records.value = parseRecordsMap(recordsObj)
            }
            return ok
        }
    }

    suspend fun reconcileOnStartup(context: Context) = withContext(Dispatchers.IO) {
        executionMutex.withLock {
            val snapshot = synchronized(fileLock) {
                val root = readRootLocked(context) ?: return@withLock emptyList()
                val map = parseRecordsMap(root.optJSONObject("records"))
                _records.value = map
                map.values.filter { it.status == ThermalRecordStatus.IN_PROGRESS }
            }

            for (rec in snapshot) {
                when (rec.resourceType) {
                    ThermalResourceType.OEM_GLOBAL -> {
                        val pkgSnap = ShellExecutor.readPackageState(context, rec.packageName)
                        when (pkgSnap.presence) {
                            PackagePresence.NOT_INSTALLED -> {
                                removeRecordIfOwned(context, rec.resourceKey, rec.ownerFeature)
                            }
                            PackagePresence.INSTALLED -> {
                                if (pkgSnap.suspended && rec.baselineState == "ACTIVE") {
                                    markActiveRecord(context, rec.resourceKey, "SUSPENDED", rec.provider)
                                } else if (!pkgSnap.suspended) {
                                    removeRecordIfOwned(context, rec.resourceKey, rec.ownerFeature)
                                }
                            }
                            PackagePresence.UNKNOWN -> {
                                // Keep record safely when PackageManager state is unknown
                            }
                        }
                    }
                    ThermalResourceType.GAME_MODE -> {
                        val pkgSnap = ShellExecutor.readPackageState(context, rec.packageName)
                        if (pkgSnap.presence == PackagePresence.NOT_INSTALLED) {
                            removeRecordIfOwned(context, rec.resourceKey, rec.ownerFeature)
                        } else if (pkgSnap.presence == PackagePresence.INSTALLED) {
                            val provider = ShellExecutor.detectProvider(context)
                            if (provider != PrivilegeProvider.NONE) {
                                val mode = ThermalPolicyEngine.probeCurrentGameMode(context, rec.packageName)
                                if (mode == "performance") {
                                    markActiveRecord(context, rec.resourceKey, "performance", provider.name)
                                } else if (mode != null && mode == rec.baselineState) {
                                    removeRecordIfOwned(context, rec.resourceKey, rec.ownerFeature)
                                }
                            }
                        }
                    }
                }
            }
            refreshInMemory(context)
            ThermalNotificationHelper.syncNotification(context)
        }
    }

    private fun readRootLocked(context: Context): JSONObject? {
        if (journalCorruptedLocked) return null
        val dst = mainFile(context)
        val bak = bakFile(context)
        val tmp = tmpFile(context)

        readValidJson(dst)?.let { return it }

        readValidJson(bak)?.let { recovered ->
            commitPrimaryViaTempLocked(context, recovered)
            return recovered
        }

        readValidJson(tmp)?.let { recoveredTmp ->
            commitPrimaryViaTempLocked(context, recoveredTmp)
            return recoveredTmp
        }

        if (dst.exists() || bak.exists()) {
            val ts = System.currentTimeMillis().toString()
            quarantine(dst, ts)
            quarantine(bak, ts)
            quarantine(tmp, ts)
            journalCorruptedLocked = true
            LogManager.logCommand(
                command = "THERMAL_JOURNAL",
                success = false,
                type = CommandType.APP_API,
                result = "Thermal journal corrupted; operations halted to preserve state"
            )
            return null
        }

        if (tmp.exists()) {
            try { tmp.delete() } catch (_: Throwable) {}
        }
        return JSONObject().apply { put("records", JSONObject()) }
    }

    private fun writeRootAtomicLocked(context: Context, root: JSONObject): Boolean {
        if (journalCorruptedLocked) return false
        val dst = mainFile(context)
        val bak = bakFile(context)
        val bakTmp = bakTmpFile(context)

        val existingValid = readValidJson(dst)
        if (existingValid != null) {
            val bakContent = wrapWithIntegrity(existingValid)
            if (writeSynced(bakTmp, bakContent) && readValidJson(bakTmp) != null) {
                if (!bakTmp.renameTo(bak)) {
                    try { bakTmp.delete() } catch (_: Throwable) {}
                }
            } else {
                try { bakTmp.delete() } catch (_: Throwable) {}
            }
        }
        return commitPrimaryViaTempLocked(context, root)
    }

    private fun commitPrimaryViaTempLocked(context: Context, root: JSONObject): Boolean {
        val tmp = tmpFile(context)
        val dst = mainFile(context)
        val wrapped = wrapWithIntegrity(root)
        if (!writeSynced(tmp, wrapped) || readValidJson(tmp) == null) {
            try { tmp.delete() } catch (_: Throwable) {}
            return false
        }
        if (!tmp.renameTo(dst)) {
            try { tmp.delete() } catch (_: Throwable) {}
            return false
        }
        return true
    }

    private fun wrapWithIntegrity(inner: JSONObject): String {
        val payloadStr = inner.toString()
        val hash = sha256Hex(payloadStr)
        return JSONObject().apply {
            put("format", FORMAT_VERSION)
            put("sha256", hash)
            put("payloadStr", payloadStr)
        }.toString()
    }

    private fun readValidJson(file: File): JSONObject? {
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return null
            val wrapper = JSONObject(raw)
            if (wrapper.optInt("format", 0) != FORMAT_VERSION) return null
            val payloadStr = wrapper.optString("payloadStr", "")
            val expectedHash = wrapper.optString("sha256", "")
            if (payloadStr.isBlank() || expectedHash.isBlank()) return null
            if (!sha256Hex(payloadStr).equals(expectedHash, ignoreCase = true)) return null
            val inner = JSONObject(payloadStr)
            if (inner.optJSONObject("records") != null) inner else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeSynced(file: File, content: String): Boolean {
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

    private fun quarantine(file: File, suffix: String) {
        if (!file.exists()) return
        try {
            val q = File(file.parentFile, "${file.name}.corrupt.$suffix")
            if (!file.renameTo(q)) {
                file.copyTo(q, overwrite = true)
            }
        } catch (_: Throwable) {
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }

    private fun parseRecordsMap(obj: JSONObject?): Map<String, ThermalOwnershipRecord> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, ThermalOwnershipRecord>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val rec = parseSingleRecord(obj.optJSONObject(key)) ?: continue
            out[key] = rec
        }
        return out
    }

    private fun parseSingleRecord(obj: JSONObject?): ThermalOwnershipRecord? {
        if (obj == null) return null
        return try {
            val pkg = obj.optString("packageName", "")
            if (!ProtectedPackages.isValidPackageName(pkg)) return null
            ThermalOwnershipRecord(
                resourceKey = obj.optString("resourceKey"),
                resourceType = ThermalResourceType.valueOf(obj.optString("resourceType")),
                ownerFeature = ThermalOwnerFeature.valueOf(obj.optString("ownerFeature")),
                packageName = pkg,
                baselineState = obj.optString("baselineState", ""),
                baselineConfig = obj.optString("baselineConfig", ""),
                appliedState = obj.optString("appliedState", ""),
                provider = obj.optString("provider", PrivilegeProvider.NONE.name),
                status = ThermalRecordStatus.valueOf(obj.optString("status")),
                updatedAt = obj.optLong("updatedAt", 0L)
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun serializeRecord(rec: ThermalOwnershipRecord): JSONObject {
        return JSONObject().apply {
            put("resourceKey", rec.resourceKey)
            put("resourceType", rec.resourceType.name)
            put("ownerFeature", rec.ownerFeature.name)
            put("packageName", rec.packageName)
            put("baselineState", rec.baselineState)
            put("baselineConfig", rec.baselineConfig)
            put("appliedState", rec.appliedState)
            put("provider", rec.provider)
            put("status", rec.status.name)
            put("updatedAt", rec.updatedAt)
        }
    }
}
