package com.sevtinge.hyperceiler.netmanager.data

import com.sevtinge.hyperceiler.netmanager.core.NetRootShell
import java.util.Locale

/**
 * 本地只读网络诊断仓储（全程零 INTERNET / ACCESS_NETWORK_STATE 权限）：
 * - ip addr 解析网卡列表、热点接口与网关 IP；
 * - ip neigh 解析 MAC ↔ IPv4 邻居表（用于补齐热点在线设备 IP）；
 * - ss -tulnp（兜底 netstat）解析本机监听端口；
 * - /proc/net/dev 采集接口收发字节，用于首页实时速率计算。
 */
object NetDiagRepository {

    data class InterfaceInfo(
        val name: String,
        val state: String,
        val ipv4: String,
        val ipv6: String,
        val mac: String
    )

    data class NeighborEntry(
        val ip: String,
        val iface: String,
        val mac: String,
        val state: String
    )

    data class ListeningPort(
        val proto: String,
        val localAddr: String,
        val process: String
    )

    data class TrafficSample(
        val iface: String,
        val rxBytes: Long,
        val txBytes: Long,
        val timestampMs: Long
    )

    data class StationEntry(
        val mac: String,
        val iface: String,
        val rxBytes: Long = 0L,
        val txBytes: Long = 0L,
        val inactiveMs: Long = 0L
    ) {
        val totalBytes: Long
            get() = (rxBytes + txBytes).coerceAtLeast(0L)
    }

    data class DiagBundle(
        val interfaces: List<InterfaceInfo>,
        val neighbors: List<NeighborEntry>,
        val ports: List<ListeningPort>,
        val hotspotIface: String,
        val hotspotGatewayIp: String,
        val trafficSample: TrafficSample?,
        val stations: List<StationEntry> = emptyList()
    )

    fun collectDiagAsync(callback: (DiagBundle) -> Unit) {
        NetRootShell.runSerialAsync(
            task = { collectDiagSync() },
            onComplete = callback
        )
    }

    fun collectTrafficSampleAsync(targetIface: String?, callback: (TrafficSample?) -> Unit) {
        NetRootShell.runSerialAsync(
            task = { readTrafficSampleSync(targetIface) },
            onComplete = callback
        )
    }

    fun collectHotspotTotalBytesAsync(callback: (Long) -> Unit) {
        NetRootShell.runSerialAsync(
            task = {
                val res = NetRootShell.execSync(
                    "AP_IF=$(ip -o -4 addr show 2>/dev/null | awk '\$2 ~ /^(wlan2|swlan|ap|softap|wlan1)/ {sub(/@.*/, \"\", \$2); print \$2; exit}'); " +
                        "if [ -n \"\$AP_IF\" ]; then cat /proc/net/dev 2>/dev/null | grep -E \"^ *\$AP_IF:\"; fi"
                )
                val line = res.stdout.lines().firstOrNull { it.contains(':') } ?: return@runSerialAsync 0L
                val cols = line.substringAfter(':').trim().split(Regex("\\s+"))
                if (cols.size < 10) return@runSerialAsync 0L
                val rx = cols[0].toLongOrNull() ?: 0L
                val tx = cols[8].toLongOrNull() ?: 0L
                (rx + tx).coerceAtLeast(0L)
            },
            onComplete = callback
        )
    }

    fun collectNeighborsAsync(callback: (Map<String, NeighborEntry>) -> Unit) {
        NetRootShell.runSerialAsync(
            task = {
                val res = NetRootShell.execSync("ip neigh show 2>/dev/null")
                parseNeighbors(res.stdout).associateBy { it.mac.lowercase(Locale.ROOT) }
            },
            onComplete = callback
        )
    }

    private fun collectDiagSync(): DiagBundle {
        val cmd = """
            echo "===LINK==="
            ip -o link show 2>/dev/null
            echo "===ADDR==="
            ip -o addr show 2>/dev/null
            echo "===NEIGH==="
            ip neigh show 2>/dev/null
            echo "===PORTS==="
            if command -v ss >/dev/null 2>&1; then
                ss -tulnp 2>/dev/null | tail -n +2
            else
                netstat -tulnp 2>/dev/null | tail -n +3
            fi
            echo "===DEV==="
            cat /proc/net/dev 2>/dev/null
            echo "===STATIONS==="
            AP_IF=$(ip -o -4 addr show 2>/dev/null | awk '${'$'}2 ~ /^(swlan|ap|softap|wlan2|wlan1)/ {sub(/@.*/, "", ${'$'}2); print ${'$'}2; exit}')
            if [ -n "${'$'}AP_IF" ] && command -v iw >/dev/null 2>&1; then
                iw dev "${'$'}AP_IF" station dump 2>/dev/null || true
            fi
        """.trimIndent()

        val res = NetRootShell.execSync(cmd)
        val sections = splitSections(res.stdout)
        val interfaces = parseInterfaces(sections["LINK"].orEmpty(), sections["ADDR"].orEmpty())
        val neighbors = parseNeighbors(sections["NEIGH"].orEmpty())
        val ports = parsePorts(sections["PORTS"].orEmpty())
        val stations = parseStations(sections["STATIONS"].orEmpty())

        val hotspotInfo = detectHotspotInterface(interfaces)
        val resolvedHotspotIface = hotspotInfo?.name.orEmpty().ifBlank {
            stations.firstOrNull()?.iface.orEmpty()
        }
        val sample = parseTrafficFromProc(sections["DEV"].orEmpty(), resolvedHotspotIface.ifBlank { null })

        return DiagBundle(
            interfaces = interfaces,
            neighbors = neighbors,
            ports = ports,
            hotspotIface = resolvedHotspotIface,
            hotspotGatewayIp = hotspotInfo?.ipv4.orEmpty(),
            trafficSample = sample,
            stations = stations
        )
    }

    private fun readTrafficSampleSync(targetIface: String?): TrafficSample? {
        val res = NetRootShell.execSync("cat /proc/net/dev 2>/dev/null")
        if (!res.isSuccess) return null
        return parseTrafficFromProc(res.stdout, targetIface)
    }

    private fun splitSections(output: String): Map<String, String> {
        val map = LinkedHashMap<String, StringBuilder>()
        var current = ""
        for (line in output.lines()) {
            if (line.startsWith("===") && line.endsWith("===")) {
                current = line.removePrefix("===").removeSuffix("===")
                map[current] = StringBuilder()
            } else if (current.isNotEmpty()) {
                map[current]?.append(line)?.append('\n')
            }
        }
        return map.mapValues { it.value.toString() }
    }

    private fun parseInterfaces(linkOut: String, addrOut: String): List<InterfaceInfo> {
        val stateMap = LinkedHashMap<String, String>()
        val macMap = LinkedHashMap<String, String>()
        val ipv4Map = LinkedHashMap<String, String>()
        val ipv6Map = LinkedHashMap<String, String>()

        for (raw in linkOut.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 3) continue
            val name = parts[1].removeSuffix(":").substringBefore("@")
            val stateIdx = parts.indexOf("state")
            val state = if (stateIdx != -1 && stateIdx + 1 < parts.size) parts[stateIdx + 1] else "UNKNOWN"
            stateMap[name] = state
            val etherIdx = parts.indexOf("link/ether")
            if (etherIdx != -1 && etherIdx + 1 < parts.size) {
                macMap[name] = parts[etherIdx + 1]
            }
        }

        for (raw in addrOut.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 4) continue
            val name = parts[1].substringBefore("@")
            val family = parts[2]
            val addr = parts[3].substringBefore("/")
            if (family == "inet" && !ipv4Map.containsKey(name)) {
                ipv4Map[name] = addr
            } else if (family == "inet6" && !addr.startsWith("fe80") && !ipv6Map.containsKey(name)) {
                ipv6Map[name] = addr
            }
            if (!stateMap.containsKey(name)) {
                stateMap[name] = "UP"
            }
        }

        return stateMap.keys.map { name ->
            InterfaceInfo(
                name = name,
                state = stateMap[name] ?: "UNKNOWN",
                ipv4 = ipv4Map[name].orEmpty(),
                ipv6 = ipv6Map[name].orEmpty(),
                mac = macMap[name].orEmpty()
            )
        }.sortedWith(
            compareByDescending<InterfaceInfo> { it.ipv4.isNotEmpty() }
                .thenByDescending { it.state == "UP" }
                .thenBy { it.name }
        )
    }

    private fun parseNeighbors(neighOut: String): List<NeighborEntry> {
        val list = mutableListOf<NeighborEntry>()
        for (raw in neighOut.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 5) continue
            val ip = parts[0]
            val devIdx = parts.indexOf("dev")
            val llIdx = parts.indexOf("lladdr")
            if (devIdx == -1 || llIdx == -1 || devIdx + 1 >= parts.size || llIdx + 1 >= parts.size) continue
            val iface = parts[devIdx + 1]
            val mac = parts[llIdx + 1].lowercase(Locale.ROOT)
            val state = parts.last()
            list.add(NeighborEntry(ip = ip, iface = iface, mac = mac, state = state))
        }
        return list
    }

    private fun parseStations(stationOut: String): List<StationEntry> {
        if (stationOut.isBlank()) return emptyList()
        val result = mutableListOf<StationEntry>()
        var curMac = ""
        var curIface = ""
        var rxBytes = 0L
        var txBytes = 0L
        var inactiveMs = 0L

        fun flush() {
            if (curMac.isNotEmpty()) {
                result.add(
                    StationEntry(
                        mac = curMac,
                        iface = curIface,
                        rxBytes = rxBytes,
                        txBytes = txBytes,
                        inactiveMs = inactiveMs
                    )
                )
            }
        }

        for (raw in stationOut.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("Station ")) {
                flush()
                val parts = line.split(Regex("\\s+"))
                curMac = parts.getOrNull(1)?.lowercase(Locale.ROOT).orEmpty()
                val onIdx = parts.indexOf("(on")
                curIface = if (onIdx != -1 && onIdx + 1 < parts.size) {
                    parts[onIdx + 1].removeSuffix(")")
                } else {
                    ""
                }
                rxBytes = 0L
                txBytes = 0L
                inactiveMs = 0L
            } else if (curMac.isNotEmpty()) {
                when {
                    line.startsWith("rx bytes:") -> {
                        rxBytes = line.substringAfter("rx bytes:").trim().toLongOrNull() ?: rxBytes
                    }
                    line.startsWith("tx bytes:") -> {
                        txBytes = line.substringAfter("tx bytes:").trim().toLongOrNull() ?: txBytes
                    }
                    line.startsWith("inactive time:") -> {
                        inactiveMs = line.substringAfter("inactive time:").trim()
                            .substringBefore(" ").toLongOrNull() ?: inactiveMs
                    }
                }
            }
        }
        flush()
        return result
    }

    private fun parsePorts(portsOut: String): List<ListeningPort> {
        val list = mutableListOf<ListeningPort>()
        for (raw in portsOut.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 5) continue
            val proto = parts[0].uppercase(Locale.ROOT)
            // ss -tulnp: Netid State Recv-Q Send-Q Local_Address:Port Peer_Address:Port Process
            val localAddr = if (parts.size >= 5) parts[4] else parts[3]
            val proc = if (parts.size >= 7) parts.drop(6).joinToString(" ") else ""
            list.add(ListeningPort(proto = proto, localAddr = localAddr, process = proc))
        }
        return list
    }

    private fun detectHotspotInterface(interfaces: List<InterfaceInfo>): InterfaceInfo? {
        val priorityPrefixes = listOf("swlan", "ap", "softap", "wlan1", "wlan2")
        for (prefix in priorityPrefixes) {
            val match = interfaces.firstOrNull {
                it.name.startsWith(prefix) && it.ipv4.isNotEmpty()
            }
            if (match != null) return match
        }
        return interfaces.firstOrNull {
            (it.name.startsWith("wlan") || it.name.startsWith("rndis")) &&
                it.ipv4.startsWith("192.168.") &&
                it.state == "UP"
        }
    }

    private fun parseTrafficFromProc(devOut: String, preferredIface: String?): TrafficSample? {
        val map = LinkedHashMap<String, Pair<Long, Long>>()
        for (raw in devOut.lines()) {
            val idx = raw.indexOf(':')
            if (idx <= 0) continue
            val iface = raw.substring(0, idx).trim()
            val cols = raw.substring(idx + 1).trim().split(Regex("\\s+"))
            if (cols.size < 10) continue
            val rx = cols[0].toLongOrNull() ?: continue
            val tx = cols[8].toLongOrNull() ?: continue
            map[iface] = rx to tx
        }
        val target = preferredIface?.takeIf { it.isNotEmpty() && map.containsKey(it) }
            ?: listOf("swlan0", "ap0", "wlan1", "wlan0", "rmnet_data0").firstOrNull { map.containsKey(it) }
            ?: return null
        val (rx, tx) = map[target] ?: return null
        return TrafficSample(
            iface = target,
            rxBytes = rx,
            txBytes = tx,
            timestampMs = System.currentTimeMillis()
        )
    }

    fun formatSpeed(bytesPerSec: Long): String {
        val b = bytesPerSec.coerceAtLeast(0L)
        return when {
            b >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB/s", b / (1024.0 * 1024.0))
            b >= 1024L -> String.format(Locale.US, "%.1f KB/s", b / 1024.0)
            else -> "$b B/s"
        }
    }
}
