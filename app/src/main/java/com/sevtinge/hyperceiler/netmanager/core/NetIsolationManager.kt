package com.sevtinge.hyperceiler.netmanager.core

import android.content.Context
import org.json.JSONArray

/**
 * 局域网安全规则与安全兜底阀管理器：
 * - AP 隔离（禁止热点设备互访）：filter 表 FORWARD 跳转专属链 HYPERTOOL_NET_ISO；
 * - 本机敏感端口防护：filter 表 INPUT 跳转专属链 HYPERTOOL_NET_ISO_IN（首条硬编码放行 DHCP 67/68 与 DNS 53）；
 * - 一键清理安全阀：精准清理 tc 队列与 HYPERTOOL_NET_* 专属链，可选同步停用 netif_cpus，绝不触碰 Surfing 链。
 */
object NetIsolationManager {

    const val CHAIN_ISO_FWD = "HYPERTOOL_NET_ISO"
    const val CHAIN_ISO_IN = "HYPERTOOL_NET_ISO_IN"

    val PROTECTED_ESSENTIAL_PORTS = setOf(53, 67, 68)
    private const val PREF_NAME = "hypertool_net_security_store"
    private const val KEY_GUARD_PORTS = "guard_ports_json"
    private val DEFAULT_GUARD_PORTS = listOf(5555)

    data class SecurityStatus(
        val hotspotIface: String = "",
        val apIsolationActive: Boolean = false,
        val portGuardActive: Boolean = false,
        val guardPorts: List<Int> = DEFAULT_GUARD_PORTS,
        val activeQosSummary: String = "",
        val activeQosCount: Int = 0,
        val appFwCount: Int = 0,
        val ttlEnabled: Boolean = false,
        val ttlValue: Int = NetPolicyManager.DEFAULT_TTL_VALUE,
        val captiveDisabled: Boolean = false,
        val rulesPreview: String = ""
    )

    data class ActionResult(
        val ok: Boolean,
        val message: String,
        val status: SecurityStatus
    )

    fun getSavedGuardPorts(context: Context): List<Int> {
        val raw = prefs(context).getString(KEY_GUARD_PORTS, null).orEmpty()
        if (raw.isBlank()) return DEFAULT_GUARD_PORTS
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<Int>()
            for (i in 0 until arr.length()) {
                val p = arr.optInt(i, -1)
                if (p in 1..65535 && !PROTECTED_ESSENTIAL_PORTS.contains(p)) {
                    list.add(p)
                }
            }
            list.distinct().sorted()
        } catch (_: Throwable) {
            DEFAULT_GUARD_PORTS
        }
    }

    fun saveGuardPorts(context: Context, ports: List<Int>): List<Int> {
        val clean = ports
            .filter { it in 1..65535 && !PROTECTED_ESSENTIAL_PORTS.contains(it) }
            .distinct()
            .sorted()
        val arr = JSONArray()
        clean.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_GUARD_PORTS, arr.toString()).apply()
        return clean
    }

    fun validateNewPort(raw: String): Pair<Int?, String?> {
        val port = raw.trim().toIntOrNull()
            ?: return null to "请输入有效端口号（1 ~ 65535）"
        if (port !in 1..65535) {
            return null to "端口范围需在 1 ~ 65535 之间"
        }
        if (PROTECTED_ESSENTIAL_PORTS.contains(port)) {
            return null to "53 / 67 / 68 为基础网络服务端口，禁止阻断"
        }
        return port to null
    }

    fun queryStatusAsync(context: Context, callback: (SecurityStatus) -> Unit) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = { queryStatusSync(appCtx) },
            onComplete = callback
        )
    }

    fun setApIsolationAsync(context: Context, enable: Boolean, callback: (ActionResult) -> Unit) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = { setApIsolationSync(appCtx, enable) },
            onComplete = callback
        )
    }

    fun setPortGuardAsync(
        context: Context,
        enable: Boolean,
        ports: List<Int>? = null,
        callback: (ActionResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = {
                val targetPorts = if (ports != null) {
                    saveGuardPorts(appCtx, ports)
                } else {
                    getSavedGuardPorts(appCtx)
                }
                setPortGuardSync(appCtx, enable, targetPorts)
            },
            onComplete = callback
        )
    }

    fun clearAllHyperToolRulesAsync(
        context: Context,
        alsoStopNetOpt: Boolean,
        alsoRestoreCaptive: Boolean = false,
        callback: (ActionResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = {
                // 1. 清理热点网卡 tc 队列与上行专属链 HYPERTOOL_NET_UP
                NetQosManager.clearAllQosSync()
                // 2. 清理隔离专属链 HYPERTOOL_NET_ISO 与 HYPERTOOL_NET_ISO_IN
                clearIsolationChainSync()
                clearPortGuardChainSync()
                // 3. 清理应用联网控制链 HYPERTOOL_NET_APP_FW、单设备配额链 HYPERTOOL_NET_QUOTA 与 TTL 链 HYPERTOOL_NET_TTL
                AppFirewallManager.clearAllSync(appCtx)
                NetClientQuotaManager.clearAllDeviceQuotaChainsSync()
                NetPolicyManager.clearTtlChainSync()
                // 4. 可选恢复 captive_portal_mode 原值
                val notes = mutableListOf<String>()
                if (alsoRestoreCaptive) {
                    if (NetPolicyManager.restoreCaptivePortalSync(appCtx)) {
                        notes.add("已恢复 Wi-Fi 探测默认设置")
                    }
                }
                // 5. 可选同步停用并还原 netif_cpus
                if (alsoStopNetOpt) {
                    val optRes = NetOptManager.disableMasterIfRunningSync()
                    if (optRes.ok && optRes.message.isNotBlank()) {
                        notes.add("已停用网口优化")
                    }
                }
                val suffix = if (notes.isEmpty()) "" else "（${notes.joinToString("，")}）"
                val status = queryStatusSync(appCtx)
                ActionResult(
                    ok = true,
                    message = "已清理 HyperTool 全部网络规则$suffix",
                    status = status
                )
            },
            onComplete = callback
        )
    }

    private fun setApIsolationSync(context: Context, enable: Boolean): ActionResult {
        clearIsolationChainSync()
        if (!enable) {
            return ActionResult(true, "已关闭设备互访隔离", queryStatusSync(context))
        }
        val iface = NetQosManager.resolveActiveHotspotIfaceSync(null)
        if (iface.isEmpty()) {
            return ActionResult(false, "请先开启热点后再启用隔离", queryStatusSync(context))
        }
        val qIface = NetRootShell.shellQuote(iface)
        val cmd = """
            iptables -t filter -N $CHAIN_ISO_FWD 2>/dev/null || true
            iptables -t filter -F $CHAIN_ISO_FWD &&
            iptables -t filter -A $CHAIN_ISO_FWD -i $qIface -o $qIface -j DROP &&
            iptables -t filter -I FORWARD 1 -j $CHAIN_ISO_FWD
        """.trimIndent()
        val res = NetRootShell.execSync(cmd)
        val status = queryStatusSync(context)
        return if (res.isSuccess) {
            ActionResult(true, "已禁止热点设备互访", status)
        } else {
            ActionResult(false, "开启隔离失败：${res.stderr}", status)
        }
    }

    private fun setPortGuardSync(context: Context, enable: Boolean, ports: List<Int>): ActionResult {
        clearPortGuardChainSync()
        if (!enable) {
            return ActionResult(true, "已关闭本机端口防护", queryStatusSync(context))
        }
        val cleanPorts = ports.filter { it in 1..65535 && !PROTECTED_ESSENTIAL_PORTS.contains(it) }.distinct()
        if (cleanPorts.isEmpty()) {
            return ActionResult(false, "请至少添加一个需防护的端口", queryStatusSync(context))
        }
        val iface = NetQosManager.resolveActiveHotspotIfaceSync(null)
        if (iface.isEmpty()) {
            return ActionResult(false, "请先开启热点后再启用端口防护", queryStatusSync(context))
        }
        val qIface = NetRootShell.shellQuote(iface)
        val sb = StringBuilder()
        sb.append("iptables -t filter -N ").append(CHAIN_ISO_IN).append(" 2>/dev/null || true; ")
        sb.append("iptables -t filter -F ").append(CHAIN_ISO_IN)
        // 硬编码首条放行 DHCP 67/68 与 DNS 53，防止误锁基础服务
        sb.append(" && iptables -t filter -A ").append(CHAIN_ISO_IN)
            .append(" -i ").append(qIface).append(" -p udp --dport 67:68 -j ACCEPT")
        sb.append(" && iptables -t filter -A ").append(CHAIN_ISO_IN)
            .append(" -i ").append(qIface).append(" -p udp --dport 53 -j ACCEPT")
        sb.append(" && iptables -t filter -A ").append(CHAIN_ISO_IN)
            .append(" -i ").append(qIface).append(" -p tcp --dport 53 -j ACCEPT")
        for (port in cleanPorts) {
            sb.append(" && iptables -t filter -A ").append(CHAIN_ISO_IN)
                .append(" -i ").append(qIface).append(" -p tcp --dport ").append(port).append(" -j DROP")
            sb.append(" && iptables -t filter -A ").append(CHAIN_ISO_IN)
                .append(" -i ").append(qIface).append(" -p udp --dport ").append(port).append(" -j DROP")
        }
        sb.append(" && iptables -t filter -I INPUT 1 -j ").append(CHAIN_ISO_IN)

        val res = NetRootShell.execSync(sb.toString())
        val status = queryStatusSync(context)
        return if (res.isSuccess) {
            ActionResult(true, "已防护 ${cleanPorts.size} 个本机敏感端口", status)
        } else {
            ActionResult(false, "开启端口防护失败：${res.stderr}", status)
        }
    }

    private fun clearIsolationChainSync() {
        val cmd = """
            while iptables -t filter -D FORWARD -j $CHAIN_ISO_FWD 2>/dev/null; do :; done
            iptables -t filter -F $CHAIN_ISO_FWD 2>/dev/null || true
            iptables -t filter -X $CHAIN_ISO_FWD 2>/dev/null || true
        """.trimIndent()
        NetRootShell.execSync(cmd)
    }

    private fun clearPortGuardChainSync() {
        val cmd = """
            while iptables -t filter -D INPUT -j $CHAIN_ISO_IN 2>/dev/null; do :; done
            iptables -t filter -F $CHAIN_ISO_IN 2>/dev/null || true
            iptables -t filter -X $CHAIN_ISO_IN 2>/dev/null || true
        """.trimIndent()
        NetRootShell.execSync(cmd)
    }

    private fun queryStatusSync(context: Context): SecurityStatus {
        val iface = NetQosManager.resolveActiveHotspotIfaceSync(null)
        val savedPorts = getSavedGuardPorts(context)
        val qos = NetQosManager.queryStatusSync(context, iface)
        val fw = AppFirewallManager.queryStatusSync(context)
        val devQuotaRaw = NetClientQuotaManager.queryQuotaRulesPreviewSync()
        val policy = NetPolicyManager.queryPolicyStatusSync(context)

        val probe = """
            echo "===FWD_JUMP==="
            iptables -t filter -S FORWARD 2>/dev/null | grep -F "$CHAIN_ISO_FWD" || true
            echo "===ISO_FWD==="
            iptables -t filter -S $CHAIN_ISO_FWD 2>/dev/null || true
            echo "===IN_JUMP==="
            iptables -t filter -S INPUT 2>/dev/null | grep -F "$CHAIN_ISO_IN" || true
            echo "===ISO_IN==="
            iptables -t filter -S $CHAIN_ISO_IN 2>/dev/null || true
            echo "===UP_CHAIN==="
            iptables -t filter -S ${NetQosManager.CHAIN_UP} 2>/dev/null || true
        """.trimIndent()
        val res = NetRootShell.execSync(probe)
        val sections = splitSections(res.stdout)
        val fwdJump = sections["FWD_JUMP"].orEmpty().trim()
        val isoFwd = sections["ISO_FWD"].orEmpty().trim()
        val inJump = sections["IN_JUMP"].orEmpty().trim()
        val isoIn = sections["ISO_IN"].orEmpty().trim()
        val upChain = sections["UP_CHAIN"].orEmpty().trim()

        val apIsoActive = fwdJump.isNotEmpty() && isoFwd.contains("-A $CHAIN_ISO_FWD")
        val portGuardActive = inJump.isNotEmpty() && isoIn.contains("-j DROP")

        val preview = buildString {
            append("【限速队列】\n").append(qos.detailSummary)
            if (upChain.isNotEmpty()) {
                append("\n").append(upChain)
            }
            append("\n\n【设备隔离链】\n")
            append(if (isoFwd.isNotEmpty()) isoFwd else "未启用")
            append("\n\n【端口防护链】\n")
            append(if (isoIn.isNotEmpty()) isoIn else "未启用")
            append("\n\n【应用联网控制链】\n")
            append(if (fw.rulesRaw.isNotEmpty()) fw.rulesRaw else "未启用")
            append("\n注：TUN 代理模式下如需完全断网，请同时关闭 Wi-Fi 与移动数据图标。")
            append("\n\n【单设备流量配额链】\n")
            append(if (devQuotaRaw.isNotEmpty()) devQuotaRaw else "未启用")
            append("\n\n【防热点共享检测（TTL）】\n")
            append(if (policy.ttlRulesRaw.isNotEmpty()) policy.ttlRulesRaw else "未启用")
            append("\n\n【Wi-Fi 连通性探测】\n")
            append(if (policy.captiveDisabled) "已关闭（captive_portal_mode=0）" else "系统默认（captive_portal_mode=${policy.captiveCurrentValue}）")
        }

        return SecurityStatus(
            hotspotIface = iface,
            apIsolationActive = apIsoActive,
            portGuardActive = portGuardActive,
            guardPorts = savedPorts,
            activeQosSummary = qos.detailSummary,
            activeQosCount = maxOf(qos.activeDownCount, qos.activeUpCount),
            appFwCount = fw.restrictedCount,
            ttlEnabled = policy.ttlEnabled,
            ttlValue = policy.ttlValue,
            captiveDisabled = policy.captiveDisabled,
            rulesPreview = preview
        )
    }

    private fun splitSections(output: String): Map<String, String> {
        val map = LinkedHashMap<String, StringBuilder>()
        var cur = ""
        for (line in output.lines()) {
            if (line.startsWith("===") && line.endsWith("===")) {
                cur = line.removePrefix("===").removeSuffix("===")
                map[cur] = StringBuilder()
            } else if (cur.isNotEmpty()) {
                map[cur]?.append(line)?.append('\n')
            }
        }
        return map.mapValues { it.value.toString() }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
}
