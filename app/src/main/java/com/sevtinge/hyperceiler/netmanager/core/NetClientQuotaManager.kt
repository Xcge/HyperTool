package com.sevtinge.hyperceiler.netmanager.core

import android.content.Context
import com.sevtinge.hyperceiler.netmanager.data.ClientAliasStore
import com.sevtinge.hyperceiler.netmanager.data.NetDiagRepository
import java.util.Locale

/**
 * 单设备流量配额内核规则管理器：
 * - 使用 filter 表 FORWARD 专属链 HYPERTOOL_NET_QUOTA；
 * - 每台启用「超额断网」的在线设备分配独立子链 HYPERTOOL_NET_Q_<idx>，
 *   双向（上行 -i <ap> -s <ip> 与下行 -o <ap> -d <ip>）共享单条内核 xt_quota 计数器，
 *   超额后直接由内核 DROP，零后台轮询耗电；
 * - 绝不触碰 Surfing 链与热点网卡 clsact。
 */
object NetClientQuotaManager {

    const val CHAIN_QUOTA = "HYPERTOOL_NET_QUOTA"
    private const val CHAIN_DEV_PREFIX = "HYPERTOOL_NET_Q_"

    data class QuotaApplyResult(
        val ok: Boolean,
        val message: String,
        val activeDeviceCount: Int = 0
    )

    fun syncDeviceQuotasAsync(
        context: Context,
        preferredIface: String?,
        neighbors: Map<String, NetDiagRepository.NeighborEntry>,
        stations: Map<String, NetDiagRepository.StationEntry>,
        callback: (QuotaApplyResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = { syncDeviceQuotasSync(appCtx, preferredIface, neighbors, stations) },
            onComplete = callback
        )
    }

    fun syncDeviceQuotasSync(
        context: Context,
        preferredIface: String?,
        neighbors: Map<String, NetDiagRepository.NeighborEntry>,
        stations: Map<String, NetDiagRepository.StationEntry>
    ): QuotaApplyResult {
        clearAllDeviceQuotaChainsSync()
        val quotas = ClientAliasStore.getAllQuotas(context)
        val blockRules = quotas.filter { it.value.isActive && it.value.blockOnExceed }
        if (blockRules.isEmpty()) {
            return QuotaApplyResult(true, "已更新单设备配额规则", 0)
        }

        val iface = NetQosManager.resolveActiveHotspotIfaceSync(preferredIface)
        if (iface.isEmpty()) {
            return QuotaApplyResult(true, "热点未活跃，配额已保存", 0)
        }

        val qIface = NetRootShell.shellQuote(iface)
        val sb = StringBuilder()
        sb.append("iptables -t filter -N ").append(CHAIN_QUOTA).append(" 2>/dev/null || true; ")
        sb.append("iptables -t filter -F ").append(CHAIN_QUOTA)

        var applied = 0
        var idx = 1
        for ((mac, rule) in blockRules) {
            val normMac = ClientAliasStore.normalizeMac(mac)
            val ip = neighbors[normMac]?.ip?.takeIf { isValidIpv4(it) } ?: continue
            val stationTotal = stations[normMac]?.totalBytes ?: 0L
            val used = if (stationTotal >= rule.baseBytes) stationTotal - rule.baseBytes else stationTotal
            val remain = (rule.limitBytes - used).coerceAtLeast(0L)

            val subChain = "$CHAIN_DEV_PREFIX$idx"
            idx++
            sb.append(" && iptables -t filter -N ").append(subChain).append(" 2>/dev/null || true")
            sb.append(" && iptables -t filter -F ").append(subChain)
            if (remain > 0L) {
                sb.append(" && iptables -t filter -A ").append(subChain)
                    .append(" -m quota --quota ").append(remain).append(" -j RETURN")
            }
            sb.append(" && iptables -t filter -A ").append(subChain).append(" -j DROP")
            sb.append(" && iptables -t filter -A ").append(CHAIN_QUOTA)
                .append(" -i ").append(qIface).append(" -s ").append(ip).append(" -j ").append(subChain)
            sb.append(" && iptables -t filter -A ").append(CHAIN_QUOTA)
                .append(" -o ").append(qIface).append(" -d ").append(ip).append(" -j ").append(subChain)
            applied++
        }

        if (applied == 0) {
            clearAllDeviceQuotaChainsSync()
            return QuotaApplyResult(true, "已保存单设备配额（设备获取 IP 后生效）", 0)
        }

        sb.append(" && iptables -t filter -I FORWARD 1 -j ").append(CHAIN_QUOTA)
        val res = NetRootShell.execSync(sb.toString())
        if (!res.isSuccess) {
            clearAllDeviceQuotaChainsSync()
            val errLower = res.stderr.lowercase(Locale.ROOT)
            val msg = if (errLower.contains("no chain/target/match") || errLower.contains("quota")) {
                "当前内核不支持 xt_quota，已降级为仅提示模式"
            } else {
                "下发单设备配额规则失败：${res.stderr}"
            }
            return QuotaApplyResult(false, msg, 0)
        }

        return QuotaApplyResult(true, "已生效 $applied 台设备超额断网配额", applied)
    }

    fun clearAllDeviceQuotaChainsSync() {
        val cmd = """
            while iptables -t filter -D FORWARD -j $CHAIN_QUOTA 2>/dev/null; do :; done
            iptables -t filter -F $CHAIN_QUOTA 2>/dev/null || true
            iptables -t filter -X $CHAIN_QUOTA 2>/dev/null || true
            for c in $(iptables -t filter -S 2>/dev/null | awk '${'$'}1 == "-N" && ${'$'}2 ~ /^${CHAIN_DEV_PREFIX}/ {print ${'$'}2}'); do
                iptables -t filter -F "${'$'}c" 2>/dev/null || true
                iptables -t filter -X "${'$'}c" 2>/dev/null || true
            done
        """.trimIndent()
        NetRootShell.execSync(cmd)
    }

    fun queryQuotaRulesPreviewSync(): String {
        val cmd = """
            iptables -t filter -S $CHAIN_QUOTA 2>/dev/null || true
            for c in $(iptables -t filter -S 2>/dev/null | awk '${'$'}1 == "-N" && ${'$'}2 ~ /^${CHAIN_DEV_PREFIX}/ {print ${'$'}2}'); do
                iptables -t filter -S "${'$'}c" 2>/dev/null || true
            done
        """.trimIndent()
        return NetRootShell.execSync(cmd).stdout.trim()
    }

    fun computeDeviceUsedBytes(rule: ClientAliasStore.DeviceQuotaRule, stationTotalBytes: Long): Long {
        if (stationTotalBytes <= 0L) return 0L
        return if (stationTotalBytes >= rule.baseBytes) {
            (stationTotalBytes - rule.baseBytes).coerceAtLeast(0L)
        } else {
            // 热点重启后 station 计数归零，直接取新累计值
            stationTotalBytes
        }
    }

    private fun isValidIpv4(ip: String): Boolean {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        return parts.all { it.toIntOrNull() in 0..255 }
    }
}
