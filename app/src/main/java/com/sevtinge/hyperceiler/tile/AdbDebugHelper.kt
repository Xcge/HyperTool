package com.sevtinge.hyperceiler.tile

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemProperties
import android.provider.Settings
import android.service.quicksettings.TileService
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * HyperTool: USB 调试 & 固定端口无线调试底层控制与配置封装
 */
object AdbDebugHelper {

    private const val PREF_NAME = "hypertool_adb_tile"
    private const val KEY_FIXED_PORT = "fixed_port"
    private const val KEY_LOCK_GUARD = "lock_guard"
    private const val KEY_CLOSE_RANDOM_TLS = "close_random_tls"
    private const val KEY_LINK_USB_DEBUG = "link_usb_debug"

    const val DEFAULT_PORT = 5555
    const val MIN_PORT = 1024
    const val MAX_PORT = 65535

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HyperTool-AdbTile").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateListeners = CopyOnWriteArrayList<Runnable>()

    @JvmStatic
    fun addStateListener(listener: Runnable) {
        stateListeners.addIfAbsent(listener)
    }

    @JvmStatic
    fun removeStateListener(listener: Runnable) {
        stateListeners.remove(listener)
    }

    @JvmStatic
    fun notifyStateChanged() {
        val dispatch = Runnable {
            for (listener in stateListeners) {
                try {
                    listener.run()
                } catch (_: Throwable) {
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch.run()
        } else {
            mainHandler.post(dispatch)
        }
    }

    private fun notifyStateChangedWithSettle() {
        notifyStateChanged()
        mainHandler.postDelayed({ notifyStateChanged() }, 450L)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    @JvmStatic
    fun getFixedPort(context: Context): Int {
        val saved = prefs(context).getInt(KEY_FIXED_PORT, DEFAULT_PORT)
        return if (saved in MIN_PORT..MAX_PORT) saved else DEFAULT_PORT
    }

    @JvmStatic
    fun setFixedPort(context: Context, port: Int): Boolean {
        if (port !in MIN_PORT..MAX_PORT) return false
        prefs(context).edit().putInt(KEY_FIXED_PORT, port).apply()
        return true
    }

    @JvmStatic
    fun isLockGuardEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_GUARD, true)

    @JvmStatic
    fun setLockGuardEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_GUARD, enabled).apply()
    }

    @JvmStatic
    fun isCloseRandomTlsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CLOSE_RANDOM_TLS, true)

    @JvmStatic
    fun setCloseRandomTlsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CLOSE_RANDOM_TLS, enabled).apply()
    }

    @JvmStatic
    fun isLinkUsbDebugEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LINK_USB_DEBUG, true)

    @JvmStatic
    fun setLinkUsbDebugEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LINK_USB_DEBUG, enabled).apply()
    }

    @JvmStatic
    fun isUsbDebugEnabled(context: Context): Boolean = try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
    } catch (_: Throwable) {
        false
    }

    @JvmStatic
    fun getActiveTcpPort(): Int = try {
        SystemProperties.getInt("service.adb.tcp.port", -1)
    } catch (_: Throwable) {
        -1
    }

    @JvmStatic
    fun isWirelessTcpActive(): Boolean {
        val port = getActiveTcpPort()
        if (port <= 0) return false
        return try {
            "running".equals(SystemProperties.get("init.svc.adbd", ""), ignoreCase = true)
        } catch (_: Throwable) {
            true
        }
    }

    /**
     * 通过 WifiManager 同步获取当前 Wi-Fi IPv4（仅需 ACCESS_WIFI_STATE，无需 INTERNET 权限）。
     */
    @Suppress("DEPRECATION")
    @JvmStatic
    fun getWifiIpv4Fast(context: Context): String? {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt == 0) return null
            val b0 = ipInt and 0xff
            val b1 = (ipInt ushr 8) and 0xff
            val b2 = (ipInt ushr 16) and 0xff
            val b3 = (ipInt ushr 24) and 0xff
            if (b0 == 0 || b0 == 127) null else "$b0.$b1.$b2.$b3"
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 优先取 Wi-Fi (WifiManager / wlan0) IPv4，其次取个人热点 (wlan2/ap/softap/swlan) 与 USB 共享 (rndis/ncm)，
     * 兼容无 INTERNET 权限场景（普通 ip 命令与 NetworkInterface 受限时回退到 Root `su -c "ip -4 -o addr show"`）。
     */
    @JvmStatic
    fun getBestLocalIpv4(context: Context): String? {
        getWifiIpv4Fast(context)?.let { return it }
        getIpv4FromIpCommand(useRoot = false)?.let { return it }
        getIpv4FromNetworkInterfaces()?.let { return it }
        return getIpv4FromIpCommand(useRoot = true)
    }

    @JvmStatic
    fun getBestLocalIpv4Async(context: Context, onResult: (String?) -> Unit) {
        val appCtx = context.applicationContext
        val fast = getWifiIpv4Fast(appCtx)
        if (fast != null) {
            onResult(fast)
            return
        }
        executor.execute {
            val ip = getIpv4FromIpCommand(useRoot = false)
                ?: getIpv4FromNetworkInterfaces()
                ?: getIpv4FromIpCommand(useRoot = true)
            mainHandler.post { onResult(ip) }
        }
    }

    private fun isIgnoredInterface(name: String): Boolean {
        return name == "lo" ||
            name.startsWith("dummy") ||
            name.startsWith("tun") ||
            name.startsWith("rmnet") ||
            name.startsWith("ccmni") ||
            name.startsWith("pdp") ||
            name.startsWith("wwan")
    }

    private fun interfacePriority(name: String): Int = when {
        name == "wlan0" -> 0
        name == "wlan2" || name.startsWith("softap") || name.startsWith("ap") || name.startsWith("swlan") -> 1
        name.startsWith("wlan") -> 2
        name.startsWith("eth") || name.startsWith("rndis") || name.startsWith("ncm") -> 3
        else -> 10
    }

    private fun getIpv4FromIpCommand(useRoot: Boolean): String? {
        var proc: Process? = null
        return try {
            val pb = if (useRoot) {
                ProcessBuilder("su", "-c", "ip -4 -o addr show")
            } else {
                ProcessBuilder("ip", "-4", "-o", "addr", "show")
            }
            proc = pb.redirectErrorStream(true).start()
            val candidates = ArrayList<Pair<Int, String>>()
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    // 格式: 28: wlan2    inet 10.94.143.195/24 brd ...
                    val parts = line.trim().split(Regex("\\s+"))
                    if (parts.size < 4) continue
                    val iface = parts[1].lowercase()
                    if (isIgnoredInterface(iface)) continue
                    val inetIdx = parts.indexOf("inet")
                    if (inetIdx < 0 || inetIdx + 1 >= parts.size) continue
                    val ip = parts[inetIdx + 1].substringBefore('/')
                    if (ip.isEmpty() || ip.startsWith("127.") || ip.startsWith("169.254.")) continue
                    candidates.add(interfacePriority(iface) to ip)
                }
            }
            proc.waitFor(2, TimeUnit.SECONDS)
            candidates.minByOrNull { it.first }?.second
        } catch (_: Throwable) {
            null
        } finally {
            proc?.destroy()
        }
    }

    private fun getIpv4FromNetworkInterfaces(): String? {
        return try {
            val candidates = ArrayList<Pair<Int, String>>()
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.orEmpty().lowercase()
                if (isIgnoredInterface(name)) continue
                val priority = interfacePriority(name)
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress
                        if (!ip.isNullOrEmpty()) {
                            candidates.add(priority to ip)
                        }
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun toggleWirelessAdbAsync(context: Context, enable: Boolean, onDone: (Boolean) -> Unit) {
        val appCtx = context.applicationContext
        val port = getFixedPort(appCtx)
        val closeRandom = isCloseRandomTlsEnabled(appCtx)
        val linkUsb = isLinkUsbDebugEnabled(appCtx)
        executor.execute {
            val cmd = if (enable) {
                buildString {
                    append("settings put global development_settings_enabled 1")
                    if (linkUsb) append(" && settings put global adb_enabled 1")
                    if (closeRandom) append(" && settings put global adb_wifi_enabled 0")
                    append(" && setprop service.adb.tcp.port ").append(port)
                    append(" && stop adbd && start adbd")
                }
            } else {
                "setprop service.adb.tcp.port -1 && stop adbd && start adbd"
            }
            val ok = runRootCommand(cmd)
            requestTilesUpdate(appCtx)
            mainHandler.post {
                onDone(ok)
                notifyStateChangedWithSettle()
            }
        }
    }

    @JvmStatic
    fun toggleUsbDebugAsync(context: Context, enable: Boolean, onDone: (Boolean) -> Unit) {
        val appCtx = context.applicationContext
        executor.execute {
            val cmd = if (enable) {
                "settings put global development_settings_enabled 1 && settings put global adb_enabled 1"
            } else {
                "setprop service.adb.tcp.port -1 && settings put global adb_enabled 0 && stop adbd"
            }
            val ok = runRootCommand(cmd)
            requestTilesUpdate(appCtx)
            mainHandler.post {
                onDone(ok)
                notifyStateChangedWithSettle()
            }
        }
    }

    @JvmStatic
    fun applyPortIfRunningAsync(context: Context, port: Int, onDone: (Boolean) -> Unit) {
        val appCtx = context.applicationContext
        if (!isWirelessTcpActive()) {
            requestTilesUpdate(appCtx)
            mainHandler.post { onDone(true) }
            return
        }
        executor.execute {
            val ok = runRootCommand("setprop service.adb.tcp.port $port && stop adbd && start adbd")
            requestTilesUpdate(appCtx)
            mainHandler.post {
                onDone(ok)
                notifyStateChangedWithSettle()
            }
        }
    }

    @JvmStatic
    fun requestTilesUpdate(context: Context) {
        val appCtx = context.applicationContext
        try {
            TileService.requestListeningState(appCtx, ComponentName(appCtx, WirelessAdbTileService::class.java))
        } catch (_: Throwable) {
        }
        try {
            TileService.requestListeningState(appCtx, ComponentName(appCtx, UsbDebugTileService::class.java))
        } catch (_: Throwable) {
        }
    }

    private fun runRootCommand(cmd: String): Boolean {
        var proc: Process? = null
        return try {
            val devNull = File("/dev/null")
            proc = ProcessBuilder("su", "-c", cmd)
                .redirectOutput(devNull)
                .redirectError(devNull)
                .start()
            if (!proc.waitFor(4, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                false
            } else {
                proc.exitValue() == 0
            }
        } catch (_: Throwable) {
            false
        } finally {
            proc?.destroy()
        }
    }
}
