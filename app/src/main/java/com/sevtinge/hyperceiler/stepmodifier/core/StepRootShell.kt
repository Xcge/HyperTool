package com.sevtinge.hyperceiler.stepmodifier.core

import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 步数修改专用异步 Root 执行器：
 * - 单线程串行队列，避免并发写配置/账本引发竞态；
 * - 完整捕获 stdout / stderr / exitCode 与超时状态；
 * - 不在主线程执行任何阻塞操作。
 */
object StepRootShell {

    private const val DEFAULT_TIMEOUT_MS = 15_000L

    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean = false
    ) {
        val isSuccess: Boolean get() = !timedOut && exitCode == 0
    }

    private val serialExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HyperTool-StepRoot").apply { isDaemon = true }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun <T> runSerialAsync(
        task: () -> T,
        onComplete: (T) -> Unit
    ) {
        serialExecutor.execute {
            val value = task()
            postToMain { onComplete(value) }
        }
    }

    fun execAsync(
        command: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        onResult: (Result) -> Unit
    ) {
        runSerialAsync(
            task = { execSync(command, timeoutMs) },
            onComplete = onResult
        )
    }

    fun execSync(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): Result {
        var process: Process? = null
        return try {
            val pb = ProcessBuilder("su", "-c", command)
            pb.environment().remove("LD_LIBRARY_PATH")
            pb.environment().remove("LD_PRELOAD")
            process = pb.start()

            val stdoutBuf = ByteArrayOutputStream()
            val stderrBuf = ByteArrayOutputStream()
            val tOut = drainAsync(process.inputStream, stdoutBuf)
            val tErr = drainAsync(process.errorStream, stderrBuf)

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                tOut.join(500)
                tErr.join(500)
                return Result(
                    exitCode = -1,
                    stdout = stdoutBuf.toString(StandardCharsets.UTF_8.name()).trim(),
                    stderr = stderrBuf.toString(StandardCharsets.UTF_8.name()).trim(),
                    timedOut = true
                )
            }

            tOut.join(1000)
            tErr.join(1000)
            Result(
                exitCode = process.exitValue(),
                stdout = stdoutBuf.toString(StandardCharsets.UTF_8.name()).trim(),
                stderr = stderrBuf.toString(StandardCharsets.UTF_8.name()).trim(),
                timedOut = false
            )
        } catch (t: Throwable) {
            Result(
                exitCode = -1,
                stdout = "",
                stderr = t.message ?: t.javaClass.simpleName,
                timedOut = false
            )
        } finally {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * POSIX sh 单引号安全转义。
     */
    fun shellQuote(arg: String): String {
        return "'" + arg.replace("'", "'\"'\"'") + "'"
    }

    private fun drainAsync(stream: InputStream, out: ByteArrayOutputStream): Thread {
        return Thread {
            try {
                val buf = ByteArray(4096)
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }
    }
}
