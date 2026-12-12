package com.lynk.uwb.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
}

object RootShell {

    suspend fun run(script: String, timeoutSec: Long = 10L): ShellResult =
        withContext(Dispatchers.IO) {
            runBlockingDirect(script, timeoutSec)
        }

    fun runBlockingDirect(script: String, timeoutSec: Long = 10L): ShellResult {
        var process: Process? = null
        var outThread: Thread? = null
        var errThread: Thread? = null
        val outBuilder = StringBuilder()
        val errBuilder = StringBuilder()
        return try {
            val proc = ProcessBuilder("su").start()
            process = proc

            outThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            synchronized(outBuilder) {
                                outBuilder.append(line).append('\n')
                            }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            errThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.errorStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            synchronized(errBuilder) {
                                errBuilder.append(line).append('\n')
                            }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

            proc.outputStream.bufferedWriter().use { writer ->
                writer.write(script)
                writer.write("\nexit\n")
                writer.flush()
            }

            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                runCatching { proc.inputStream.close() }
                runCatching { proc.errorStream.close() }
                outThread.join(300)
                errThread.join(300)
                val partialOut = synchronized(outBuilder) { outBuilder.toString() }
                return ShellResult(-1, partialOut, "Command timeout (${timeoutSec}s)")
            }
            outThread.join(1500)
            errThread.join(1500)
            val finalOut = synchronized(outBuilder) { outBuilder.toString().trimEnd('\n') }
            val finalErr = synchronized(errBuilder) { errBuilder.toString().trimEnd('\n') }
            ShellResult(proc.exitValue(), finalOut, finalErr)
        } catch (t: Throwable) {
            process?.destroyForcibly()
            ShellResult(-2, "", t.message ?: t.javaClass.simpleName)
        } finally {
            process?.let { proc ->
                if (proc.isAlive) {
                    runCatching { proc.destroyForcibly() }
                }
                runCatching { proc.outputStream.close() }
                runCatching { proc.inputStream.close() }
                runCatching { proc.errorStream.close() }
            }
        }
    }

    suspend fun hasRoot(): Boolean {
        val res = run("id -u", timeoutSec = 4L)
        return res.isSuccess && res.stdout.trim() == "0"
    }
}
