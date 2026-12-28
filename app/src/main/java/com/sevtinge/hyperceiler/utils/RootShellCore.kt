package com.sevtinge.hyperceiler.utils

import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * 统一 Root / Shell 子进程底层执行器：
 * - 统一清理 LD_LIBRARY_PATH / LD_PRELOAD，避免应用环境污染系统二进制；
 * - 异步排空 stdout 与 stderr，防止管道缓冲区满导致死锁；
 * - 强制超时终止并回收子进程。
 *
 * 各业务模块（步数修改、网络管理、调试磁贴）保留各自独立的单线程串行 Executor，
 * 避免跨模块阻塞的同时消除重复进程管理代码。
 */
object RootShellCore {

    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean = false
    ) {
        val isSuccess: Boolean get() = !timedOut && exitCode == 0
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun execRootSync(command: String, timeoutMs: Long): Result =
        execProcessSync(listOf("su", "-c", command), timeoutMs)

    fun execProcessSync(cmdArgs: List<String>, timeoutMs: Long): Result {
        var process: Process? = null
        return try {
            val pb = ProcessBuilder(cmdArgs)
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
