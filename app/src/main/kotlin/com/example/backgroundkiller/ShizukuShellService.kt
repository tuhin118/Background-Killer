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

    private val allowedBinaries = setOf("pm", "am", "dumpsys", "pidof", "ps", "id")
    private val pkgRegex = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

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
            val binary = args[0]
            if (!allowedBinaries.contains(binary)) {
                return buildJsonResult(-1, "", "Disallowed binary: $binary", false)
            }
            runProcess(args, 10_000L)
        } catch (t: Throwable) {
            buildJsonResult(-1, "", t.message ?: "Execution exception", false)
        }
    }

    @Keep
    override fun isProcessAlive(packageName: String?): Boolean {
        if (packageName.isNullOrBlank() || !pkgRegex.matches(packageName)) {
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
                            if (stdoutBuilder.length < 16_384) {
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
            try {
                process?.inputStream?.close()
            } catch (_: Throwable) {}
            try {
                process?.errorStream?.close()
            } catch (_: Throwable) {}
            try {
                process?.outputStream?.close()
            } catch (_: Throwable) {}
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
