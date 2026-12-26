package com.example.backgroundkiller

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

object UpdateChecker {

    // Phase 2A Note: Switch this endpoint to the separate Public Update Repository once source repo is private
    private const val DEFAULT_API_URL =
        "https://api.github.com/repos/tuhin118/Background-Killer/releases/latest"

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000

    private val isChecking = AtomicBoolean(false)

    @Volatile
    private var checkedThisSession = false

    fun checkForUpdate(
        context: Context,
        force: Boolean = false,
        endpointUrl: String = DEFAULT_API_URL,
        onUpdateFound: (String, String) -> Unit
    ) {
        val appContext = context.applicationContext
        if (!force && checkedThisSession) return
        if (!isNetworkAvailable(appContext)) return
        if (!isChecking.compareAndSet(false, true)) return

        val thread = Thread {
            var connection: HttpURLConnection? = null
            try {
                val url = URL(endpointUrl)
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    useCaches = false
                    setRequestProperty("Accept", "application/vnd.github.v3+json")
                    setRequestProperty("User-Agent", "BackgroundKiller-Android")
                }

                val responseCode = connection.responseCode
                if (responseCode == HttpURLConnection.HTTP_OK) {
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(response)
                    val rawTag = json.optString("tag_name", "")
                    val downloadUrl = json.optString("html_url", "")
                    val latestVersion = normalizeVersionTag(rawTag)

                    if (latestVersion.isNotEmpty() && downloadUrl.isNotEmpty()) {
                        val currentVersion = getCurrentVersion(appContext)
                        if (isNewerVersion(currentVersion, latestVersion)) {
                            LogManager.logCommand(
                                command = "UPDATE_CHECK",
                                success = true,
                                type = CommandType.APP_API,
                                result = "Update available: $latestVersion (current $currentVersion)"
                            )
                            Handler(Looper.getMainLooper()).post {
                                onUpdateFound(latestVersion, downloadUrl)
                            }
                        } else {
                            LogManager.logCommand(
                                command = "UPDATE_CHECK",
                                success = true,
                                type = CommandType.APP_API,
                                result = "Up to date ($currentVersion)"
                            )
                        }
                    }
                    checkedThisSession = true
                } else {
                    LogManager.logCommand(
                        command = "UPDATE_CHECK",
                        success = false,
                        type = CommandType.APP_API,
                        result = "HTTP $responseCode"
                    )
                }
            } catch (e: Throwable) {
                LogManager.logCommand(
                    command = "UPDATE_CHECK",
                    success = false,
                    type = CommandType.APP_API,
                    result = e.message ?: "Network error"
                )
            } finally {
                try {
                    connection?.disconnect()
                } catch (_: Throwable) {
                }
                isChecking.set(false)
            }
        }
        thread.isDaemon = true
        thread.start()
    }

    fun getCurrentVersion(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
        } catch (_: Throwable) {
            "1.0.0"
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

    private fun normalizeVersionTag(tag: String): String {
        return tag.trim().removePrefix("v").removePrefix("V")
    }

    private fun isNewerVersion(current: String, latest: String): Boolean {
        val currentBase = current.substringBefore("-").substringBefore("+")
        val latestBase = latest.substringBefore("-").substringBefore("+")

        val currentParts = currentBase.split(".").map { it.toIntOrNull() ?: 0 }
        val latestParts = latestBase.split(".").map { it.toIntOrNull() ?: 0 }

        for (i in 0 until maxOf(currentParts.size, latestParts.size)) {
            val c = currentParts.getOrElse(i) { 0 }
            val l = latestParts.getOrElse(i) { 0 }
            if (l > c) return true
            if (l < c) return false
        }

        val currentIsPre = current.contains("-")
        val latestIsPre = latest.contains("-")
        return currentIsPre && !latestIsPre
    }
}
