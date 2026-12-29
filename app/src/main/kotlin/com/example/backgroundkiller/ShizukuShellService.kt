package com.example.backgroundkiller

import android.content.Context
import android.os.Build
import android.os.Process as AndroidProcess
import androidx.annotation.Keep
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

@Keep
class ShizukuShellService() : IShizukuShellService.Stub() {

    @Suppress("UNUSED_PARAMETER")
    @Keep
    constructor(context: Context) : this()

    private val pkgRegex = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    private val userIdRegex = Regex("^[0-9]{1,5}$")
    private val allowedPmOps = setOf("suspend", "unsuspend", "disable-user", "default-state", "enable")
    private val allowedGameModes = setOf("standard", "performance", "battery")

    @Keep
    override fun destroy() {
        exitProcess(0)
    }

    @Keep
    override fun getUid(): Int {
        return AndroidProcess.myUid()
    }

    @Keep
    override fun executeArgs(argsJson: String?): String {
        if (argsJson.isNullOrBlank()) {
            return buildJsonResult(-1, "", "Empty command arguments", false)
        }
        return try {
            val jsonArray = JSONArray(argsJson)
            if (jsonArray.length() == 0) {
                return buildJsonResult(-1, "", "Empty command array", false)
            }
            val args = ArrayList<String>(jsonArray.length())
            for (i in 0 until jsonArray.length()) {
                val arg = jsonArray.optString(i, "")
                if (arg.isEmpty()) {
                    return buildJsonResult(-1, "", "Empty argument at index $i", false)
                }
                args.add(arg)
            }
            val validationError = validateCommandTemplate(args)
            if (validationError != null) {
                return buildJsonResult(-1, "", validationError, false)
            }
            val timeoutMs = if (args[0] == "dumpsys" && args.size >= 2 && args[1] == "SurfaceFlinger") {
                3_500L
            } else {
                10_000L
            }
            runProcess(args, timeoutMs)
        } catch (t: Throwable) {
            buildJsonResult(-1, "", t.message ?: "Execution exception", false)
        }
    }

    @Keep
    override fun isProcessAlive(packageName: String?): Boolean {
        if (packageName.isNullOrBlank() || !isValidPackage(packageName)) {
            return false
        }
        return try {
            val resultJson = runProcess(listOf("pidof", packageName), 3_000L)
            val json = JSONObject(resultJson)
            json.optInt("exitCode", -1) == 0 && json.optString("stdout", "").trim().isNotEmpty()
        } catch (t: Throwable) {
            false
        }
    }

    private fun isValidPackage(pkg: String): Boolean {
        return pkg.length <= 255 && pkgRegex.matches(pkg)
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
                if (args.size == 1) null else "Invalid 'id' command arguments"
            }
            "ps" -> {
                if (args == listOf("ps", "-A", "-o", "NAME")) null else "Disallowed 'ps' template"
            }
            "dumpsys" -> {
                val allowedActivity = args == listOf("dumpsys", "activity", "processes")
                val allowedSurfaceFlinger = args == listOf("dumpsys", "SurfaceFlinger", "--timestats") ||
                    args == listOf("dumpsys", "SurfaceFlinger", "--timestats", "-dump")
                if (allowedActivity || allowedSurfaceFlinger) null else "Disallowed 'dumpsys' template"
            }
            "pidof" -> {
                if (args.size == 2 && isValidPackage(args[1])) null else "Invalid 'pidof' package"
            }
            "am" -> {
                if (args.size == 3 && args[1] == "force-stop" && isValidPackage(args[2])) {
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
                    isValidPackage(args[4])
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

    private fun validateCmdGameTemplate(args: List<String>): String? {
        if (args.size < 4 || args[1] != "game") return "Disallowed 'cmd' template"
        return when (args[2]) {
            "list-modes", "list-configs" -> {
                if (args.size == 4 && isValidPackage(args[3])) null
                else "Disallowed 'cmd game ${args[2]}' template"
            }
            "mode" -> {
                val validNoUser = args.size == 5 &&
                    allowedGameModes.contains(args[3]) &&
                    isValidPackage(args[4])
                val validWithUser = args.size == 7 &&
                    allowedGameModes.contains(args[3]) &&
                    args[4] == "--user" &&
                    userIdRegex.matches(args[5]) &&
                    isValidPackage(args[6])
                if (validNoUser || validWithUser) null else "Disallowed 'cmd game mode' template"
            }
            "set" -> {
                val validWithUser = args.size == 8 &&
                    args[3] == "--mode" &&
                    allowedGameModes.contains(args[4]) &&
                    args[5] == "--user" &&
                    userIdRegex.matches(args[6]) &&
                    isValidPackage(args[7])
                if (validWithUser) null else "Disallowed 'cmd game set' template"
            }
            "reset" -> {
                val validNoUser = args.size == 4 && isValidPackage(args[3])
                val validWithUser = args.size == 6 &&
                    args[3] == "--user" &&
                    userIdRegex.matches(args[4]) &&
                    isValidPackage(args[5])
                if (validNoUser || validWithUser) null else "Disallowed 'cmd game reset' template"
            }
            else -> "Disallowed 'cmd game' subcommand"
        }
    }

    private fun runProcess(args: List<String>, timeoutMs: Long): String {
        var process: Process? = null
        val stdoutBuilder = StringBuilder()
        val stderrBuilder = StringBuilder()
        return try {
            process = ProcessBuilder(args).start()
            val proc = process

            val streamsDone = CountDownLatch(2)
            val outThread = Thread {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            if (stdoutBuilder.length < 32_768) {
                                if (stdoutBuilder.isNotEmpty()) stdoutBuilder.append('\n')
                                stdoutBuilder.append(line)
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
                            if (stderrBuilder.length < 8_192) {
                                if (stderrBuilder.isNotEmpty()) stderrBuilder.append('\n')
                                stderrBuilder.append(line)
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
                return buildJsonResult(-1, stdoutBuilder.toString(), "Command timed out after ${timeoutMs}ms", true)
            }

            streamsDone.await(500L, TimeUnit.MILLISECONDS)
            buildJsonResult(exitCode, stdoutBuilder.toString(), stderrBuilder.toString(), false)
        } catch (t: Throwable) {
            buildJsonResult(-1, stdoutBuilder.toString(), t.message ?: "Process start failed", false)
        } finally {
            try { process?.inputStream?.close() } catch (_: Throwable) {}
            try { process?.errorStream?.close() } catch (_: Throwable) {}
            try { process?.outputStream?.close() } catch (_: Throwable) {}
        }
    }

    private fun buildJsonResult(exitCode: Int, stdout: String, stderr: String, timedOut: Boolean): String {
        return JSONObject().apply {
            put("exitCode", exitCode)
            put("stdout", stdout)
            put("stderr", stderr)
            put("timedOut", timedOut)
        }.toString()
    }
}
