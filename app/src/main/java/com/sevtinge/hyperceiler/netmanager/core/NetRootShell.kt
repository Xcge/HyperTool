package com.sevtinge.hyperceiler.netmanager.core

import com.sevtinge.hyperceiler.utils.RootShellCore
import java.util.concurrent.Executors

/**
 * 网络管理独立异步单线程串行 Root 执行器：
 * - 单线程串行队列，避免网口优化开关与节点备份/还原竞态；
 * - 底层进程管理委托给 RootShellCore。
 */
object NetRootShell {

    private const val DEFAULT_TIMEOUT_MS = 12_000L

    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean = false
    ) {
        val isSuccess: Boolean get() = !timedOut && exitCode == 0
    }

    private val serialExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HyperTool-NetRoot").apply { isDaemon = true }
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
