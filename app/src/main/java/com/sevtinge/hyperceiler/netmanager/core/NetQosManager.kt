package com.sevtinge.hyperceiler.netmanager.core

import android.content.Context
import com.sevtinge.hyperceiler.netmanager.data.ClientAliasStore
import com.sevtinge.hyperceiler.netmanager.data.NetDiagRepository
import java.util.Locale

/**
 * 单设备上下行限速引擎（按需 QoS，无常驻脚本）：
 * - 下行限速：热点网卡 tc HTB 队列 + u32 匹配 dst IPv4；
 * - 上行限速：优先 tc ingress police，若内核不支持自动降级为 filter 表专属链 HYPERTOOL_NET_UP（hashlimit）；
 * - 红线：绝不执行无链名 iptables -F，绝不触碰 nat/mangle 表与 ip rule。
 */
object NetQosManager {

    const val CHAIN_UP = "HYPERTOOL_NET_UP"
    private val KNOWN_AP_IFACES = listOf("swlan0", "ap0", "wlan2", "wlan1", "softap0")

    data class QosStatus(
        val hotspotIface: String = "",
        val tcAvailable: Boolean = false,
        val activeDownCount: Int = 0,
        val activeUpCount: Int = 0,
        val upEngine: String = "",
        val savedLimitCount: Int = 0,
        val needsRestore: Boolean = false,
        val detailSummary: String = ""
    ) {
        val hasActiveRules: Boolean get() = activeDownCount > 0 || activeUpCount > 0
    }

    data class ApplyResult(
        val ok: Boolean,
        val message: String,
        val status: QosStatus
    )

    fun queryStatusAsync(context: Context, hotspotIfaceHint: String? = null, callback: (QosStatus) -> Unit) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = { queryStatusSync(appCtx, hotspotIfaceHint) },
            onComplete = callback
        )
    }

    fun applySingleDeviceLimitAsync(
        context: Context,
        mac: String,
        rule: ClientAliasStore.RateLimitRule,
        hotspotIfaceHint: String? = null,
        callback: (ApplyResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = {
                ClientAliasStore.setLimit(appCtx, mac, rule)
                applyAllSavedLimitsSync(appCtx, hotspotIfaceHint)
            },
            onComplete = callback
        )
    }

    fun restoreSavedLimitsAsync(
        context: Context,
        hotspotIfaceHint: String? = null,
        callback: (ApplyResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = { applyAllSavedLimitsSync(appCtx, hotspotIfaceHint) },
            onComplete = callback
        )
    }

    /**
     * 原子重建当前活跃热点接口上的全部已保存限速规则。
     */
    fun applyAllSavedLimitsSync(context: Context, hotspotIfaceHint: String? = null): ApplyResult {
        val savedLimits = ClientAliasStore.getAllLimits(context).filterValues { it.isActive }
        val iface = resolveActiveHotspotIfaceSync(hotspotIfaceHint)
        if (iface.isEmpty()) {
            val status = queryStatusSync(context, "")
            return ApplyResult(
                ok = savedLimits.isEmpty(),
                message = if (savedLimits.isEmpty()) "已取消限速" else "已保存限速，待热点开启后自动恢复",
                status = status
            )
        }

        // 先精准清理当前热点接口旧的 tc 队列与 HYPERTOOL_NET_UP 链
        clearInterfaceQosSync(iface)

        if (savedLimits.isEmpty()) {
            val status = queryStatusSync(context, iface)
            return ApplyResult(ok = true, message = "已取消限速", status = status)
        }

        val ipByMac = resolveHotspotNeighborsSync(iface)
        val targets = mutableListOf<Triple<String, String, ClientAliasStore.RateLimitRule>>()
        for ((mac, rule) in savedLimits) {
            val ip = ipByMac[mac]
            if (!ip.isNullOrBlank()) {
                targets.add(Triple(mac, ip, rule))
            }
        }

        if (targets.isEmpty()) {
            val status = queryStatusSync(context, iface)
            return ApplyResult(
                ok = true,
                message = "已保存限速（设备暂未分配 IPv4，连入后可点恢复）",
                status = status
            )
        }

        val qIface = NetRootShell.shellQuote(iface)
        val downTargets = targets.filter { it.third.downKbps > 0 }
        val upTargets = targets.filter { it.third.upKbps > 0 }

        var downOk = true
        var downErr = ""
        if (downTargets.isNotEmpty()) {
            val sb = StringBuilder()
            sb.append("tc qdisc replace dev ").append(qIface).append(" root handle 1: htb default 999 && ")
            sb.append("tc class replace dev ").append(qIface).append(" parent 1: classid 1:999 htb rate 1000mbit ceil 1000mbit")
            downTargets.forEachIndexed { idx, (_, ip, rule) ->
                val classId = 10 + idx
                val rateKbit = (rule.downKbps * 8).coerceAtLeast(8)
                val burstKb = (rule.downKbps / 4).coerceIn(16, 256)
                val qIp = NetRootShell.shellQuote("$ip/32")
                sb.append(" && tc class replace dev ").append(qIface)
                    .append(" parent 1: classid 1:").append(classId)
                    .append(" htb rate ").append(rateKbit).append("kbit ceil ").append(rateKbit).append("kbit")
                    .append(" burst ").append(burstKb).append("k")
                sb.append(" && tc filter replace dev ").append(qIface)
                    .append(" protocol ip parent 1: prio 1 u32 match ip dst ").append(qIp)
                    .append(" flowid 1:").append(classId)
            }
            val res = NetRootShell.execSync(sb.toString())
            if (!res.isSuccess) {
                downOk = false
                downErr = res.stderr.ifBlank { "下行限速下发失败（内核可能不支持 HTB/u32）" }
            }
        }

        var upOk = true
        var upErr = ""
        var upEngine = ""
        if (upTargets.isNotEmpty()) {
            // 优先使用 tc ingress police：若系统已挂 clsact（Android 14+ BPF offload），直接复用其 ingress 钩子（prio 1），绝不破坏 clsact
            val ingressSb = StringBuilder()
            ingressSb.append("(tc qdisc show dev ").append(qIface)
                .append(" 2>/dev/null | grep -Eq 'clsact|ingress' || tc qdisc add dev ")
                .append(qIface).append(" handle ffff: ingress)")
            upTargets.forEach { (_, ip, rule) ->
                val rateKbit = (rule.upKbps * 8).coerceAtLeast(8)
                val burstKb = (rule.upKbps / 2).coerceIn(32, 512)
                val qIp = NetRootShell.shellQuote("$ip/32")
                ingressSb.append(" && tc filter add dev ").append(qIface)
                    .append(" ingress protocol ip prio 1 u32 match ip src ").append(qIp)
                    .append(" police rate ").append(rateKbit).append("kbit burst ").append(burstKb)
                    .append("k drop")
            }
            val ingressRes = NetRootShell.execSync(ingressSb.toString())
            if (ingressRes.isSuccess) {
                upEngine = "tc-ingress"
            } else {
                // 清理失败残留的 prio 1 filter，自动降级至 filter 表专属链 HYPERTOOL_NET_UP（hashlimit）
                NetRootShell.execSync("tc filter del dev $qIface ingress prio 1 2>/dev/null || true")
                val hlSb = StringBuilder()
                hlSb.append("iptables -t filter -N ").append(CHAIN_UP).append(" 2>/dev/null || true; ")
                hlSb.append("iptables -t filter -F ").append(CHAIN_UP).append(" && ")
                hlSb.append("while iptables -t filter -D FORWARD -j ").append(CHAIN_UP).append(" 2>/dev/null; do :; done; ")
                hlSb.append("iptables -t filter -I FORWARD 1 -j ").append(CHAIN_UP)
                upTargets.forEachIndexed { idx, (_, ip, rule) ->
                    val kbPerSec = rule.upKbps.coerceAtLeast(1)
                    val burstKb = kbPerSec.coerceAtLeast(16)
                    hlSb.append(" && iptables -t filter -A ").append(CHAIN_UP)
                        .append(" -i ").append(qIface)
                        .append(" -s ").append(NetRootShell.shellQuote(ip))
                        .append(" -m hashlimit --hashlimit-name ht_up_").append(idx)
                        .append(" --hashlimit-mode srcip --hashlimit-above ").append(kbPerSec).append("kb/s")
                        .append(" --hashlimit-burst ").append(burstKb).append("kb -j DROP")
                }
                val hlRes = NetRootShell.execSync(hlSb.toString())
                if (hlRes.isSuccess) {
                    upEngine = "hashlimit"
                } else {
                    upOk = false
                    upErr = hlRes.stderr.ifBlank { "上行限速下发失败" }
                }
            }
        }

        val status = queryStatusSync(context, iface)
        val ok = downOk && upOk
        val msg = when {
            ok -> {
                val extra = if (upEngine == "hashlimit") "（上行已降级兼容模式）" else ""
                "限速已生效$extra"
            }
            !downOk && !upOk -> "限速失败：$downErr；$upErr"
            !downOk -> "下行限速失败：$downErr"
            else -> "上行限速失败：$upErr"
        }
        return ApplyResult(ok = ok, message = msg, status = status)
    }

    /**
     * 精准清理所有可能热点网卡的 tc 队列及专属链 HYPERTOOL_NET_UP（绝不触碰其他链）。
     */
    fun clearAllQosSync(extraIface: String? = null) {
        val ifaces = LinkedHashSet<String>()
        if (!extraIface.isNullOrBlank()) ifaces.add(extraIface.trim())
        val active = resolveActiveHotspotIfaceSync(null)
        if (active.isNotEmpty()) ifaces.add(active)
        ifaces.addAll(KNOWN_AP_IFACES)

        val sb = StringBuilder()
        for (dev in ifaces) {
            if (!isSafeIfaceName(dev)) continue
            val q = NetRootShell.shellQuote(dev)
            sb.append("tc qdisc del dev ").append(q).append(" root 2>/dev/null || true; ")
            sb.append("tc filter del dev ").append(q).append(" ingress prio 1 2>/dev/null || true; ")
            sb.append("(tc qdisc show dev ").append(q).append(" 2>/dev/null | grep -q 'qdisc ingress' && tc qdisc del dev ")
                .append(q).append(" ingress 2>/dev/null || true); ")
        }
        sb.append("while iptables -t filter -D FORWARD -j ").append(CHAIN_UP).append(" 2>/dev/null; do :; done; ")
        sb.append("iptables -t filter -F ").append(CHAIN_UP).append(" 2>/dev/null || true; ")
        sb.append("iptables -t filter -X ").append(CHAIN_UP).append(" 2>/dev/null || true")
        NetRootShell.execSync(sb.toString())
    }

    private fun clearInterfaceQosSync(iface: String) {
        if (!isSafeIfaceName(iface)) return
        val q = NetRootShell.shellQuote(iface)
        val cmd = """
            tc qdisc del dev $q root 2>/dev/null || true
            tc filter del dev $q ingress prio 1 2>/dev/null || true
            (tc qdisc show dev $q 2>/dev/null | grep -q 'qdisc ingress' && tc qdisc del dev $q ingress 2>/dev/null || true)
            while iptables -t filter -D FORWARD -j $CHAIN_UP 2>/dev/null; do :; done
            iptables -t filter -F $CHAIN_UP 2>/dev/null || true
            iptables -t filter -X $CHAIN_UP 2>/dev/null || true
        """.trimIndent()
        NetRootShell.execSync(cmd)
    }

    fun queryStatusSync(context: Context, hotspotIfaceHint: String? = null): QosStatus {
        val savedCount = ClientAliasStore.getAllLimits(context).count { it.value.isActive }
        val iface = resolveActiveHotspotIfaceSync(hotspotIfaceHint)
        val tcCheck = NetRootShell.execSync("command -v tc >/dev/null 2>&1 && echo 1 || echo 0")
        val tcAvailable = tcCheck.stdout.trim() == "1"

        if (iface.isEmpty()) {
            return QosStatus(
                hotspotIface = "",
                tcAvailable = tcAvailable,
                savedLimitCount = savedCount,
                needsRestore = false,
                detailSummary = "热点未开启"
            )
        }

        val q = NetRootShell.shellQuote(iface)
        val probe = """
            echo "===QDISC==="
            tc qdisc show dev $q 2>/dev/null || true
            echo "===FILTERS_DOWN==="
            tc filter show dev $q parent 1: 2>/dev/null || true
            echo "===FILTERS_UP==="
            tc filter show dev $q ingress prio 1 2>/dev/null || true
            echo "===CHAIN_UP==="
            iptables -t filter -S $CHAIN_UP 2>/dev/null || true
        """.trimIndent()
        val res = NetRootShell.execSync(probe)
        val sections = splitSections(res.stdout)
        val qdiscOut = sections["QDISC"].orEmpty()
        val downFilters = sections["FILTERS_DOWN"].orEmpty()
        val upFilters = sections["FILTERS_UP"].orEmpty()
        val chainUp = sections["CHAIN_UP"].orEmpty()

        val downCount = downFilters.lines().count { it.contains("flowid 1:") }
        val ingressCount = upFilters.lines().count { it.contains("police") }
        val hlCount = chainUp.lines().count { it.trim().startsWith("-A $CHAIN_UP") }
        val upCount = maxOf(ingressCount, hlCount)
        val upEngine = when {
            ingressCount > 0 -> "tc-ingress"
            hlCount > 0 -> "hashlimit"
            else -> ""
        }
        val hasHtb = qdiscOut.contains("htb 1:")
        val hasActive = (hasHtb && downCount > 0) || upCount > 0
        val needsRestore = savedCount > 0 && !hasActive

        val detail = buildString {
            append("接口 ").append(iface)
            if (downCount > 0) append(" · 下行 ").append(downCount).append(" 条")
            if (upCount > 0) append(" · 上行 ").append(upCount).append(" 条(").append(upEngine).append(")")
            if (!hasActive) append(" · 当前无生效限速")
        }

        return QosStatus(
            hotspotIface = iface,
            tcAvailable = tcAvailable,
            activeDownCount = downCount,
            activeUpCount = upCount,
            upEngine = upEngine,
            savedLimitCount = savedCount,
            needsRestore = needsRestore,
            detailSummary = detail
        )
    }

    fun resolveActiveHotspotIfaceSync(hint: String?): String {
        if (!hint.isNullOrBlank() && isSafeIfaceName(hint.trim())) {
            val check = NetRootShell.execSync("ip -o -4 addr show dev ${NetRootShell.shellQuote(hint.trim())} 2>/dev/null")
            if (check.isSuccess && check.stdout.isNotBlank()) return hint.trim()
        }
        val res = NetRootShell.execSync("ip -o -4 addr show 2>/dev/null")
        val candidates = LinkedHashMap<String, String>()
        for (line in res.stdout.lines()) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 4) {
                val dev = parts[1].substringBefore("@")
                val ip = parts[3].substringBefore("/")
                if (!candidates.containsKey(dev)) candidates[dev] = ip
            }
        }
        val priorityPrefixes = listOf("swlan", "ap", "softap", "wlan2", "wlan1")
        for (prefix in priorityPrefixes) {
            val match = candidates.keys.firstOrNull { it.startsWith(prefix) && isSafeIfaceName(it) }
            if (match != null) return match
        }
        return candidates.entries.firstOrNull {
            (it.key.startsWith("wlan") || it.key.startsWith("rndis")) &&
                it.value.startsWith("192.168.") &&
                isSafeIfaceName(it.key)
        }?.key.orEmpty()
    }

    private fun resolveHotspotNeighborsSync(iface: String): Map<String, String> {
        val res = NetRootShell.execSync("ip neigh show dev ${NetRootShell.shellQuote(iface)} 2>/dev/null")
        val map = LinkedHashMap<String, String>()
        for (raw in res.stdout.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 4) continue
            val ip = parts[0]
            if (ip.contains(":")) continue
            val llIdx = parts.indexOf("lladdr")
            if (llIdx != -1 && llIdx + 1 < parts.size) {
                val mac = parts[llIdx + 1].lowercase(Locale.ROOT)
                map[mac] = ip
            }
        }
        return map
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

    private fun isSafeIfaceName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 24 && name.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
}
