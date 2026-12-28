package com.sevtinge.hyperceiler.netmanager.core

import android.content.Context
import com.sevtinge.hyperceiler.common.utils.PrefsBridge
import java.io.File
import java.io.FileOutputStream

/**
 * 网口性能优化管理器（去 KSU 化按需开关版）：
 * - 内置 arm64-v8a/netif_cpus 释放至 /data/adb/hypertool/net_manager/netif_cpus；
 * - 开启总开关：备份 core_ctl/min_cpus -> 临时停用 msm_irqbalance -> setsid 脱离 cgroup 启动 netif_cpus；
 * - 独立子开关「锁核心防休眠」（默认关闭）：仅在总开关开启时写入 min_cpus=max_cpus，关闭时完整还原写权限与原值；
 * - 独立子开关「开机自动启用」（默认关闭）：按需写入/删除 /data/adb/service.d/hypertool_net_opt.sh；
 * - 关闭总开关：停止 netif_cpus、还原 min_cpus 与 USB/以太网口 rps_cpus、重新拉起 msm_irqbalance。
 */
object NetOptManager {

    private const val ASSET_BINARY_PATH = "net_manager/netif_cpus"
    private const val BINARY_VERSION = "250605-v1"
    private const val WORK_DIR = "/data/adb/hypertool/net_manager"
    private const val BIN_PATH = "$WORK_DIR/netif_cpus"
    private const val VERSION_FILE = "$WORK_DIR/version"
    private const val MIN_CPUS_BAK = "$WORK_DIR/min_cpus.bak"
    private const val SERVICE_D_SCRIPT = "/data/adb/service.d/hypertool_net_opt.sh"

    private const val KEY_LOCK_CORES = "net_mgr_opt_lock_cores"

    data class UsbNetInterface(
        val name: String,
        val state: String,
        val rpsCpus: String
    )

    data class BoundCoreInfo(
        val cpuId: Int,
        val currentFreqKhz: Long,
        val maxFreqKhz: Long
    )

    data class NetOptStatus(
        val rootAvailable: Boolean,
        val running: Boolean,
        val pid: String,
        val irqbalanceStopped: Boolean,
        val lockCoresEnabled: Boolean,
        val bootAutoEnabled: Boolean,
        val boundCores: List<BoundCoreInfo> = emptyList(),
        val usbInterfaces: List<UsbNetInterface> = emptyList(),
        val error: String = ""
    )

    fun formatFreqKhz(khz: Long): String {
        if (khz <= 0L) return "—"
        return if (khz >= 1_000_000L) {
            String.format(java.util.Locale.US, "%.2f GHz", khz / 1_000_000.0)
        } else {
            "${khz / 1000L} MHz"
        }
    }

    data class ActionResult(
        val ok: Boolean,
        val message: String,
        val status: NetOptStatus? = null
    )

    fun isLockCoresPrefEnabled(): Boolean = PrefsBridge.getBoolean(KEY_LOCK_CORES, false)
    fun setLockCoresPrefEnabled(enabled: Boolean) = PrefsBridge.putByApp(KEY_LOCK_CORES, enabled)

    fun queryStatusAsync(callback: (NetOptStatus) -> Unit) {
        NetRootShell.runSerialAsync(
            task = { queryStatusSync() },
            onComplete = callback
        )
    }

    fun setMasterEnabledAsync(context: Context, enable: Boolean, callback: (ActionResult) -> Unit) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = {
                if (enable) enableMasterSync(appCtx) else disableMasterSync()
            },
            onComplete = callback
        )
    }

    /**
     * 供「一键清理 HyperTool 网络规则」安全阀联动调用：若 netif_cpus 正在运行则停用并还原节点。
     */
    fun disableMasterIfRunningSync(): ActionResult {
        return if (isDaemonRunningSync()) {
            disableMasterSync()
        } else {
            ActionResult(ok = true, message = "")
        }
    }

    fun setLockCoresAsync(enable: Boolean, callback: (ActionResult) -> Unit) {
        NetRootShell.runSerialAsync(
            task = {
                setLockCoresPrefEnabled(enable)
                val running = isDaemonRunningSync()
                if (!running) {
                    val status = queryStatusSync()
                    if (!enable) {
                        restoreMinCpusSync()
                    }
                    syncBootScriptIfExistsSync(enable)
                    return@runSerialAsync ActionResult(
                        ok = true,
                        message = if (enable) "已保存设置，将在开启总开关后生效" else "已关闭锁核心",
                        status = status
                    )
                }
                val res = if (enable) applyLockCoresSync() else restoreMinCpusSync()
                syncBootScriptIfExistsSync(enable)
                val status = queryStatusSync()
                ActionResult(
                    ok = res.isSuccess,
                    message = if (res.isSuccess) {
                        if (enable) "已锁定性能核心防休眠" else "已还原核心防休眠节点"
                    } else {
                        "操作核心节点失败：${res.stderr}"
                    },
                    status = status
                )
            },
            onComplete = callback
        )
    }

    fun setBootAutoEnabledAsync(context: Context, enable: Boolean, callback: (ActionResult) -> Unit) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = {
                if (enable) {
                    val deployErr = ensureBinaryDeployedSync(appCtx)
                    if (deployErr != null) {
                        return@runSerialAsync ActionResult(false, deployErr, queryStatusSync())
                    }
                    val writeRes = writeBootScriptSync(isLockCoresPrefEnabled())
                    val status = queryStatusSync()
                    ActionResult(
                        ok = writeRes.isSuccess,
                        message = if (writeRes.isSuccess) "已启用开机自动优化（service.d）" else "写入开机脚本失败：${writeRes.stderr}",
                        status = status
                    )
                } else {
                    val rmRes = NetRootShell.execSync("rm -f ${NetRootShell.shellQuote(SERVICE_D_SCRIPT)}")
                    val status = queryStatusSync()
                    ActionResult(
                        ok = rmRes.isSuccess,
                        message = if (rmRes.isSuccess) "已关闭开机自动优化并移除脚本" else "移除开机脚本失败：${rmRes.stderr}",
                        status = status
                    )
                }
            },
            onComplete = callback
        )
    }

    private fun enableMasterSync(context: Context): ActionResult {
        val deployErr = ensureBinaryDeployedSync(context)
        if (deployErr != null) {
            return ActionResult(false, deployErr, queryStatusSync())
        }

        // 1. 备份当前 min_cpus
        backupMinCpusSync()

        // 2. 停用 msm_irqbalance（失败不阻断）
        val stopIrqCmd = """
            stop vendor.msm_irqbalance 2>/dev/null || true
            stop msm_irqbalance 2>/dev/null || true
            pkill -x msm_irqbalance 2>/dev/null || true
        """.trimIndent()
        NetRootShell.execSync(stopIrqCmd)

        // 3. 清理旧实例并脱离 App cgroup 拉起 netif_cpus
        val launchCmd = """
            for P in $(pidof netif_cpus 2>/dev/null); do kill -9 "${'$'}P" 2>/dev/null || true; done
            sleep 0.2
            cd '$WORK_DIR'
            if command -v setsid >/dev/null 2>&1; then
                setsid '$BIN_PATH' </dev/null >/dev/null 2>&1 &
            else
                nohup '$BIN_PATH' </dev/null >/dev/null 2>&1 &
            fi
            PID=${'$'}!
            if [ -w /dev/cpuset/background/tasks ]; then
                echo "${'$'}PID" > /dev/cpuset/background/tasks 2>/dev/null || true
            fi
            sleep 0.3
            pidof netif_cpus 2>/dev/null || true
        """.trimIndent()
        val launchRes = NetRootShell.execSync(launchCmd)

        // 4. 若用户已勾选锁核心防休眠，立即应用
        if (isLockCoresPrefEnabled()) {
            applyLockCoresSync()
        }

        val status = queryStatusSync()
        return if (status.running) {
            ActionResult(true, "网口性能优化已启动（PID ${status.pid}）", status)
        } else {
            ActionResult(
                false,
                "启动 netif_cpus 失败：${launchRes.stderr.ifBlank { "进程未存活，请检查 Root 权限" }}",
                status
            )
        }
    }

    private fun disableMasterSync(): ActionResult {
        // 1. 停止 netif_cpus（使用 pidof 精准匹配进程名，避免 pkill -f 误杀 sh -c 自身）
        val killCmd = """
            for P in $(pidof netif_cpus 2>/dev/null); do kill -15 "${'$'}P" 2>/dev/null || true; done
            sleep 0.2
            for P in $(pidof netif_cpus 2>/dev/null); do kill -9 "${'$'}P" 2>/dev/null || true; done
        """.trimIndent()
        NetRootShell.execSync(killCmd)
        // 2. 还原 min_cpus 写权限与原值
        restoreMinCpusSync()
        // 3. 还原已检测 USB / 以太网口 rps_cpus
        val restoreRpsCmd = """
            for IFACE in /sys/class/net/rndis* /sys/class/net/usb* /sys/class/net/eth*; do
                [ -d "${'$'}IFACE" ] || continue
                for RPS in "${'$'}IFACE"/queues/rx-*/rps_cpus; do
                    [ -w "${'$'}RPS" ] && echo 0 > "${'$'}RPS" 2>/dev/null || true
                done
            done
        """.trimIndent()
        NetRootShell.execSync(restoreRpsCmd)
        // 4. 恢复 msm_irqbalance
        NetRootShell.execSync(
            "start vendor.msm_irqbalance 2>/dev/null || start msm_irqbalance 2>/dev/null || true"
        )

        val status = queryStatusSync()
        return ActionResult(
            ok = !status.running,
            message = if (!status.running) "已停止网口优化并完整还原系统节点" else "停止进程失败",
            status = status
        )
    }

    private fun ensureBinaryDeployedSync(context: Context): String? {
        val checkCmd = "test -x '$BIN_PATH' && cat '$VERSION_FILE' 2>/dev/null"
        val checkRes = NetRootShell.execSync(checkCmd)
        if (checkRes.isSuccess && checkRes.stdout.trim() == BINARY_VERSION) {
            return null
        }

        val tmpFile = File(context.cacheDir, "netif_cpus_stage")
        try {
            context.assets.open(ASSET_BINARY_PATH).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output)
                }
            }
        } catch (t: Throwable) {
            return "读取内置 netif_cpus 失败：${t.message}"
        }

        val src = NetRootShell.shellQuote(tmpFile.absolutePath)
        val deployCmd = """
            mkdir -p '$WORK_DIR' &&
            cp $src '$BIN_PATH' &&
            chmod 0755 '$BIN_PATH' &&
            printf '%s' '$BINARY_VERSION' > '$VERSION_FILE' &&
            chmod 0644 '$VERSION_FILE'
        """.trimIndent()
        val deployRes = NetRootShell.execSync(deployCmd)
        tmpFile.delete()
        return if (deployRes.isSuccess) null else "释放 netif_cpus 失败：${deployRes.stderr}"
    }

    private fun backupMinCpusSync() {
        val cmd = """
            if [ ! -f '$MIN_CPUS_BAK' ]; then
                mkdir -p '$WORK_DIR'
                : > '$MIN_CPUS_BAK'
                for NODE in /sys/devices/system/cpu/cpu*/core_ctl/min_cpus; do
                    [ -e "${'$'}NODE" ] || continue
                    VAL=$(cat "${'$'}NODE" 2>/dev/null || echo "")
                    [ -n "${'$'}VAL" ] && echo "${'$'}NODE=${'$'}VAL" >> '$MIN_CPUS_BAK'
                done
            fi
        """.trimIndent()
        NetRootShell.execSync(cmd)
    }

    private fun applyLockCoresSync(): NetRootShell.Result {
        backupMinCpusSync()
        val cmd = """
            for MAX_NODE in /sys/devices/system/cpu/cpu*/core_ctl/max_cpus; do
                [ -e "${'$'}MAX_NODE" ] || continue
                MIN_NODE="${'$'}{MAX_NODE%/*}/min_cpus"
                [ -e "${'$'}MIN_NODE" ] || continue
                MAX_VAL=$(cat "${'$'}MAX_NODE" 2>/dev/null)
                if [ -n "${'$'}MAX_VAL" ]; then
                    chmod 0644 "${'$'}MIN_NODE" 2>/dev/null || true
                    echo "${'$'}MAX_VAL" > "${'$'}MIN_NODE" 2>/dev/null || true
                    chmod 0444 "${'$'}MIN_NODE" 2>/dev/null || true
                fi
            done
        """.trimIndent()
        return NetRootShell.execSync(cmd)
    }

    private fun restoreMinCpusSync(): NetRootShell.Result {
        val cmd = """
            if [ -f '$MIN_CPUS_BAK' ]; then
                while IFS='=' read -r NODE VAL; do
                    [ -n "${'$'}NODE" ] && [ -e "${'$'}NODE" ] || continue
                    chmod 0644 "${'$'}NODE" 2>/dev/null || true
                    [ -n "${'$'}VAL" ] && echo "${'$'}VAL" > "${'$'}NODE" 2>/dev/null || true
                done < '$MIN_CPUS_BAK'
            else
                for NODE in /sys/devices/system/cpu/cpu*/core_ctl/min_cpus; do
                    [ -e "${'$'}NODE" ] && chmod 0644 "${'$'}NODE" 2>/dev/null || true
                done
            fi
        """.trimIndent()
        return NetRootShell.execSync(cmd)
    }

    private fun syncBootScriptIfExistsSync(lockCores: Boolean) {
        val exists = NetRootShell.execSync("test -f '$SERVICE_D_SCRIPT'").isSuccess
        if (exists) {
            writeBootScriptSync(lockCores)
        }
    }

    private fun writeBootScriptSync(lockCores: Boolean): NetRootShell.Result {
        val lockBlock = if (lockCores) {
            """
            for MAX_NODE in /sys/devices/system/cpu/cpu*/core_ctl/max_cpus; do
                [ -e "${'$'}MAX_NODE" ] || continue
                MIN_NODE="${'$'}{MAX_NODE%/*}/min_cpus"
                [ -e "${'$'}MIN_NODE" ] || continue
                MAX_VAL=$(cat "${'$'}MAX_NODE" 2>/dev/null)
                if [ -n "${'$'}MAX_VAL" ]; then
                    chmod 0644 "${'$'}MIN_NODE" 2>/dev/null || true
                    echo "${'$'}MAX_VAL" > "${'$'}MIN_NODE" 2>/dev/null || true
                    chmod 0444 "${'$'}MIN_NODE" 2>/dev/null || true
                fi
            done
            """.trimIndent()
        } else {
            "# 锁核心防休眠未开启"
        }

        val script = """
            #!/system/bin/sh
            # Generated by HyperTool Network Manager
            sleep 15
            [ -x '$BIN_PATH' ] || exit 0
            stop vendor.msm_irqbalance 2>/dev/null || stop msm_irqbalance 2>/dev/null || true
            pkill -x msm_irqbalance 2>/dev/null || true
            cd '$WORK_DIR'
            setsid '$BIN_PATH' </dev/null >/dev/null 2>&1 &
            $lockBlock
        """.trimIndent() + "\n"

        val quoted = NetRootShell.shellQuote(script)
        val cmd = """
            mkdir -p /data/adb/service.d &&
            printf '%s' $quoted > '$SERVICE_D_SCRIPT' &&
            chmod 0755 '$SERVICE_D_SCRIPT'
        """.trimIndent()
        return NetRootShell.execSync(cmd)
    }

    private fun isDaemonRunningSync(): Boolean {
        val res = NetRootShell.execSync("pidof netif_cpus 2>/dev/null | awk '{print \$1}'")
        return res.isSuccess && res.stdout.isNotBlank()
    }

    private fun queryStatusSync(): NetOptStatus {
        val idRes = NetRootShell.execSync("id -u")
        if (!idRes.isSuccess || idRes.stdout.trim() != "0") {
            return NetOptStatus(
                rootAvailable = false,
                running = false,
                pid = "",
                irqbalanceStopped = false,
                lockCoresEnabled = isLockCoresPrefEnabled(),
                bootAutoEnabled = false,
                boundCores = emptyList(),
                usbInterfaces = emptyList(),
                error = "未获取到 Root 权限"
            )
        }

        val probeCmd = """
            PID=$(pidof netif_cpus 2>/dev/null | awk '{print ${'$'}1}')
            IRQ=$(pidof msm_irqbalance 2>/dev/null | awk '{print ${'$'}1}')
            BOOT=0
            [ -f '$SERVICE_D_SCRIPT' ] && BOOT=1
            echo "PID=${'$'}PID"
            echo "IRQ=${'$'}IRQ"
            echo "BOOT=${'$'}BOOT"
            echo "===POLICIES==="
            for P in /sys/devices/system/cpu/cpufreq/policy*; do
                [ -d "${'$'}P" ] || continue
                CPUS=$(cat "${'$'}P/related_cpus" 2>/dev/null | tr '\n' ' ')
                CUR=$(cat "${'$'}P/scaling_cur_freq" 2>/dev/null || echo "0")
                MAX=$(cat "${'$'}P/cpuinfo_max_freq" 2>/dev/null || echo "0")
                echo "${'$'}CPUS|${'$'}CUR|${'$'}MAX"
            done
            echo "===CPU_FREQS==="
            for C in /sys/devices/system/cpu/cpu[0-9]*; do
                [ -d "${'$'}C" ] || continue
                CID=${'$'}{C##*cpu}
                CUR=$(cat "${'$'}C/cpufreq/scaling_cur_freq" 2>/dev/null || echo "0")
                MAX=$(cat "${'$'}C/cpufreq/cpuinfo_max_freq" 2>/dev/null || echo "0")
                echo "${'$'}CID|${'$'}CUR|${'$'}MAX"
            done
            echo "===USB_IFACES==="
            for IFACE in /sys/class/net/rndis* /sys/class/net/usb* /sys/class/net/eth*; do
                [ -d "${'$'}IFACE" ] || continue
                NAME=${'$'}{IFACE##*/}
                STATE=$(cat "${'$'}IFACE/operstate" 2>/dev/null || echo "unknown")
                RPS=$(cat "${'$'}IFACE/queues/rx-0/rps_cpus" 2>/dev/null || echo "-")
                echo "${'$'}NAME|${'$'}STATE|${'$'}RPS"
            done
        """.trimIndent()

        val res = NetRootShell.execSync(probeCmd)
        var pid = ""
        var irqPid = ""
        var bootAuto = false
        val policyList = mutableListOf<Triple<List<Int>, Long, Long>>()
        val cpuFreqMap = HashMap<Int, Pair<Long, Long>>()
        val ifaces = mutableListOf<UsbNetInterface>()
        var section = "HEAD"

        for (rawLine in res.stdout.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when (line) {
                "===POLICIES===" -> section = "POLICIES"
                "===CPU_FREQS===" -> section = "CPU_FREQS"
                "===USB_IFACES===" -> section = "IFACES"
                else -> when (section) {
                    "HEAD" -> {
                        when {
                            line.startsWith("PID=") -> pid = line.removePrefix("PID=").trim()
                            line.startsWith("IRQ=") -> irqPid = line.removePrefix("IRQ=").trim()
                            line.startsWith("BOOT=") -> bootAuto = line.removePrefix("BOOT=").trim() == "1"
                        }
                    }
                    "POLICIES" -> {
                        val parts = line.split("|")
                        if (parts.size >= 3) {
                            val cpus = parts[0].trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
                            val cur = parts[1].trim().toLongOrNull() ?: 0L
                            val max = parts[2].trim().toLongOrNull() ?: 0L
                            if (cpus.isNotEmpty()) {
                                policyList.add(Triple(cpus, cur, max))
                                for (cid in cpus) {
                                    if (!cpuFreqMap.containsKey(cid) || (cpuFreqMap[cid]?.first ?: 0L) <= 0L) {
                                        cpuFreqMap[cid] = cur to max
                                    }
                                }
                            }
                        }
                    }
                    "CPU_FREQS" -> {
                        val parts = line.split("|")
                        if (parts.size >= 3) {
                            val cid = parts[0].trim().toIntOrNull() ?: continue
                            val cur = parts[1].trim().toLongOrNull() ?: 0L
                            val max = parts[2].trim().toLongOrNull() ?: 0L
                            if (cur > 0L || max > 0L) {
                                val old = cpuFreqMap[cid]
                                cpuFreqMap[cid] = (if (cur > 0L) cur else old?.first ?: 0L) to
                                    (if (max > 0L) max else old?.second ?: 0L)
                            }
                        }
                    }
                    "IFACES" -> {
                        val parts = line.split("|")
                        if (parts.size >= 3) {
                            ifaces.add(
                                UsbNetInterface(
                                    name = parts[0].trim(),
                                    state = parts[1].trim(),
                                    rpsCpus = parts[2].trim()
                                )
                            )
                        }
                    }
                }
            }
        }

        // 确定已绑定核心：
        // 1. 若存在已设置非零 rps_cpus 掩码的 USB/以太网接口，优先解析实际位掩码对应的核心；
        // 2. 否则按 netif_cpus 的 get_perf_core() 规则，取最高 cpuinfo_max_freq 对应的性能核心簇。
        val boundCpuIds = LinkedHashSet<Int>()
        for (iface in ifaces) {
            boundCpuIds.addAll(parseCpuMaskHex(iface.rpsCpus))
        }
        if (boundCpuIds.isEmpty() && policyList.isNotEmpty()) {
            val highestMax = policyList.maxOf { it.third }
            for ((cpus, _, max) in policyList) {
                if (max == highestMax && highestMax > 0L) {
                    boundCpuIds.addAll(cpus)
                }
            }
        }

        val boundCores = boundCpuIds.sorted().map { cid ->
            val (cur, max) = cpuFreqMap[cid] ?: (0L to 0L)
            BoundCoreInfo(cpuId = cid, currentFreqKhz = cur, maxFreqKhz = max)
        }

        return NetOptStatus(
            rootAvailable = true,
            running = pid.isNotEmpty(),
            pid = pid,
            irqbalanceStopped = irqPid.isEmpty(),
            lockCoresEnabled = isLockCoresPrefEnabled(),
            bootAutoEnabled = bootAuto,
            boundCores = boundCores,
            usbInterfaces = ifaces
        )
    }

    private fun parseCpuMaskHex(rawMask: String): List<Int> {
        val cleaned = rawMask.trim().removePrefix("0x").removePrefix("0X").replace(",", "")
        if (cleaned.isEmpty() || cleaned == "-") return emptyList()
        val mask = cleaned.toLongOrNull(16) ?: return emptyList()
        if (mask <= 0L) return emptyList()
        val result = mutableListOf<Int>()
        for (bit in 0 until 64) {
            if ((mask and (1L shl bit)) != 0L) {
                result.add(bit)
            }
        }
        return result
    }
}
