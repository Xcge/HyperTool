package com.sevtinge.hyperceiler.stepmodifier.core

import com.sevtinge.hyperceiler.utils.RootShellCore
import java.util.concurrent.Executors

/**
 * 步数修改专用异步 Root 执行器：
 * - 单线程串行队列，避免并发写配置/账本引发竞态；
 * - 底层进程管理委托给 RootShellCore。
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

    fun postToMain(block: () -> Unit) = RootShellCore.postToMain(block)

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
        val r = RootShellCore.execRootSync(command, timeoutMs)
        return Result(r.exitCode, r.stdout, r.stderr, r.timedOut)
    }

    fun shellQuote(arg: String): String = RootShellCore.shellQuote(arg)
}
