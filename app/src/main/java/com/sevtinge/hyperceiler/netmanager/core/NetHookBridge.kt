package com.sevtinge.hyperceiler.netmanager.core

import android.app.BroadcastOptions
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.sevtinge.hyperceiler.common.utils.PrefsBridge
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * App 与 system_server（NetworkManagerFramework）交互桥接：
 * - 通过 PrefsBridge 同步开机自启热点策略至远端；
 * - 通过受控有序广播（com.xc.hypertool.action.NET_MGR_CMD）实时启停热点、直写 SoftApConfiguration、拉黑/解封设备及查询快照。
 */
object NetHookBridge {

    const val ACTION_NET_MGR_CMD = "com.xc.hypertool.action.NET_MGR_CMD"
    const val EXTRA_CMD = "cmd"
    const val CMD_QUERY_SNAPSHOT = "QUERY_SNAPSHOT"
    const val CMD_TOGGLE_HOTSPOT = "TOGGLE_HOTSPOT"
    const val CMD_APPLY_SOFTAP_CONFIG = "APPLY_SOFTAP_CONFIG"
    const val CMD_BLOCK_CLIENT = "BLOCK_CLIENT"
    const val CMD_UNBLOCK_CLIENT = "UNBLOCK_CLIENT"
    const val CMD_RESET_QUOTA = "RESET_QUOTA"

    // PrefsBridge 键名
    const val KEY_BOOT_HOTSPOT_ENABLE = "net_mgr_boot_hotspot_enable"
    const val KEY_BOOT_HOTSPOT_MODE = "net_mgr_boot_hotspot_mode"
    const val KEY_BOOT_HOTSPOT_DELAY_SEC = "net_mgr_boot_hotspot_delay_sec"
    const val KEY_BOOT_SKIP_WIFI = "net_mgr_boot_skip_wifi"
    const val KEY_BOOT_SKIP_NO_MOBILE = "net_mgr_boot_skip_no_mobile"
    const val KEY_BOOT_SKIP_LOW_BATTERY = "net_mgr_boot_skip_low_battery"
    const val KEY_BFU_AP_SSID = "net_mgr_bfu_ap_ssid"
    const val KEY_BFU_AP_PASSPHRASE = "net_mgr_bfu_ap_passphrase"
    const val KEY_BFU_AP_SECURITY_TYPE = "net_mgr_bfu_ap_security_type"
    const val KEY_BFU_AP_BAND = "net_mgr_bfu_ap_band"
    const val KEY_BFU_AP_HIDDEN = "net_mgr_bfu_ap_hidden"
    const val KEY_STATIC_SUBNET_ENABLE = "net_mgr_static_subnet_enable"
    const val KEY_STATIC_SUBNET_CIDR = "net_mgr_static_subnet_cidr"
    const val DEFAULT_STATIC_SUBNET_CIDR = "192.168.43.1/24"
    const val KEY_QUOTA_ENABLE = "net_mgr_quota_enable"
    const val KEY_QUOTA_LIMIT_MB = "net_mgr_quota_limit_mb"
    const val KEY_QUOTA_ACTION = "net_mgr_quota_action"
    const val DEFAULT_QUOTA_LIMIT_MB = 1024
    const val QUOTA_ACTION_NOTIFY = "notify_only"
    const val QUOTA_ACTION_AUTO_STOP = "auto_stop"

    private const val CMD_TIMEOUT_MS = 5_500L
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var cachedAuthToken: PendingIntent? = null
    @Volatile private var lastSyncedBfuConfig: SoftApConfigSnapshot? = null

    data class SoftApConfigSnapshot(
        val ssid: String = "",
        val passphrase: String = "",
        val securityType: Int = 1,
        val hiddenSsid: Boolean = false,
        val autoShutdownEnabled: Boolean = true,
        val band: Int = 3,
        val maxClients: Int = 10,
        val apStaConcurrency: Boolean = true
    )

    data class HookSnapshot(
        val hookActive: Boolean = false,
        val apState: Int = 11,
        val apEnabled: Boolean = false,
        val lastBootTime: String = "",
        val lastBootResult: String = "尚未触发",
        val onlineClients: List<String> = emptyList(),
        val blockedClients: List<String> = emptyList(),
        val softApConfig: SoftApConfigSnapshot = SoftApConfigSnapshot(),
        val staticSubnetEnabled: Boolean = false,
        val staticSubnetCidr: String = DEFAULT_STATIC_SUBNET_CIDR,
        val quotaEnabled: Boolean = false,
        val quotaLimitMb: Int = DEFAULT_QUOTA_LIMIT_MB,
        val quotaLimitBytes: Long = DEFAULT_QUOTA_LIMIT_MB.toLong() * 1024L * 1024L,
        val quotaUsedBytes: Long = 0L,
        val quotaExceeded: Boolean = false,
        val quotaAction: String = QUOTA_ACTION_NOTIFY,
        val quotaIface: String = ""
    )

    data class CommandResponse(
        val ok: Boolean,
        val message: String,
        val snapshot: HookSnapshot
    )

    // --- Boot 策略 PrefsBridge 读写 ---

    fun isBootHotspotEnabled(): Boolean = PrefsBridge.getBoolean(KEY_BOOT_HOTSPOT_ENABLE, false)
    fun setBootHotspotEnabled(enable: Boolean) = PrefsBridge.putByApp(KEY_BOOT_HOTSPOT_ENABLE, enable)

    fun getBootHotspotMode(): String = PrefsBridge.getString(KEY_BOOT_HOTSPOT_MODE, "after_unlock")
    fun setBootHotspotMode(mode: String) = PrefsBridge.putByApp(KEY_BOOT_HOTSPOT_MODE, mode)

    fun getBootHotspotDelaySec(): Int = PrefsBridge.getInt(KEY_BOOT_HOTSPOT_DELAY_SEC, 15)
    fun setBootHotspotDelaySec(sec: Int) = PrefsBridge.putByApp(KEY_BOOT_HOTSPOT_DELAY_SEC, sec.coerceIn(0, 120))

    fun isSkipWifi(): Boolean = PrefsBridge.getBoolean(KEY_BOOT_SKIP_WIFI, true)
    fun setSkipWifi(enable: Boolean) = PrefsBridge.putByApp(KEY_BOOT_SKIP_WIFI, enable)

    fun isSkipNoMobile(): Boolean = PrefsBridge.getBoolean(KEY_BOOT_SKIP_NO_MOBILE, true)
    fun setSkipNoMobile(enable: Boolean) = PrefsBridge.putByApp(KEY_BOOT_SKIP_NO_MOBILE, enable)

    fun isSkipLowBattery(): Boolean = PrefsBridge.getBoolean(KEY_BOOT_SKIP_LOW_BATTERY, true)
    fun setSkipLowBattery(enable: Boolean) = PrefsBridge.putByApp(KEY_BOOT_SKIP_LOW_BATTERY, enable)

    fun isStaticSubnetEnabled(): Boolean = PrefsBridge.getBoolean(KEY_STATIC_SUBNET_ENABLE, false)
    fun setStaticSubnetEnabled(enable: Boolean) = PrefsBridge.putByApp(KEY_STATIC_SUBNET_ENABLE, enable)

    fun getStaticSubnetCidr(): String = PrefsBridge.getString(KEY_STATIC_SUBNET_CIDR, DEFAULT_STATIC_SUBNET_CIDR)
        .ifBlank { DEFAULT_STATIC_SUBNET_CIDR }

    fun setStaticSubnetCidr(cidr: String) {
        val normalized = normalizeAndValidateStaticSubnet(cidr) ?: return
        PrefsBridge.putByApp(KEY_STATIC_SUBNET_CIDR, normalized)
    }

    fun isQuotaEnabled(): Boolean = PrefsBridge.getBoolean(KEY_QUOTA_ENABLE, false)
    fun setQuotaEnabled(enable: Boolean) = PrefsBridge.putByApp(KEY_QUOTA_ENABLE, enable)

    fun getQuotaLimitMb(): Int = PrefsBridge.getInt(KEY_QUOTA_LIMIT_MB, DEFAULT_QUOTA_LIMIT_MB).coerceAtLeast(1)
    fun setQuotaLimitMb(limitMb: Int) = PrefsBridge.putByApp(KEY_QUOTA_LIMIT_MB, limitMb.coerceIn(1, 1024 * 1024))

    fun getQuotaAction(): String = PrefsBridge.getString(KEY_QUOTA_ACTION, QUOTA_ACTION_NOTIFY)
        .takeIf { it == QUOTA_ACTION_AUTO_STOP || it == QUOTA_ACTION_NOTIFY } ?: QUOTA_ACTION_NOTIFY

    fun setQuotaAction(action: String) {
        val clean = if (action == QUOTA_ACTION_AUTO_STOP) QUOTA_ACTION_AUTO_STOP else QUOTA_ACTION_NOTIFY
        PrefsBridge.putByApp(KEY_QUOTA_ACTION, clean)
    }

    fun formatQuotaSize(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        val gb = 1024.0 * 1024.0 * 1024.0
        val mb = 1024.0 * 1024.0
        return when {
            b >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f GB", b / gb)
            b >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", b / mb)
            b >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", b / 1024.0)
            else -> "$b B"
        }
    }

    fun formatQuotaLimitLabel(limitMb: Int): String {
        val mb = limitMb.coerceAtLeast(1)
        return if (mb >= 1024 && mb % 1024 == 0) {
            "${mb / 1024} GB"
        } else if (mb >= 1024) {
            String.format(java.util.Locale.US, "%.1f GB", mb / 1024.0)
        } else {
            "$mb MB"
        }
    }

    /**
     * 校验私网固定热点网关 CIDR（仅允许 192.168.x.x/24、10.x.x.x/24 或 172.16-31.x.x/24）。
     * 输入不带掩码时自动补齐 /24；非法输入返回 null。
     */
    fun normalizeAndValidateStaticSubnet(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split("/")
        if (parts.size > 2) return null
        val ipPart = parts[0].trim()
        val prefix = if (parts.size == 2) parts[1].trim().toIntOrNull() else 24
        if (prefix != 24) return null
        val octets = ipPart.split(".")
        if (octets.size != 4) return null
        val nums = octets.map { it.toIntOrNull() ?: return null }
        if (nums.any { it !in 0..255 }) return null
        val isPrivate = (nums[0] == 192 && nums[1] == 168) ||
            (nums[0] == 10) ||
            (nums[0] == 172 && nums[1] in 16..31)
        if (!isPrivate) return null
        if (nums[3] !in 1..254) return null
        return "${nums[0]}.${nums[1]}.${nums[2]}.${nums[3]}/24"
    }

    // --- system_server 受控指令 ---

    fun querySnapshotAsync(context: Context, callback: (HookSnapshot) -> Unit) {
        sendCommand(context, CMD_QUERY_SNAPSHOT) { resp ->
            if (resp.snapshot.hookActive && resp.snapshot.softApConfig.ssid.isNotBlank()) {
                val cfg = resp.snapshot.softApConfig
                val prev = lastSyncedBfuConfig
                if (prev == null ||
                    prev.ssid != cfg.ssid ||
                    prev.passphrase != cfg.passphrase ||
                    prev.securityType != cfg.securityType ||
                    prev.band != cfg.band ||
                    prev.hiddenSsid != cfg.hiddenSsid
                ) {
                    PrefsBridge.putByApp(KEY_BFU_AP_SSID, cfg.ssid)
                    PrefsBridge.putByApp(KEY_BFU_AP_PASSPHRASE, cfg.passphrase)
                    PrefsBridge.putByApp(KEY_BFU_AP_SECURITY_TYPE, cfg.securityType)
                    PrefsBridge.putByApp(KEY_BFU_AP_BAND, cfg.band)
                    PrefsBridge.putByApp(KEY_BFU_AP_HIDDEN, cfg.hiddenSsid)
                    lastSyncedBfuConfig = cfg
                }
            }
            callback(resp.snapshot)
        }
    }

    fun toggleHotspotAsync(context: Context, enable: Boolean, callback: (CommandResponse) -> Unit) {
        val extras = Intent().apply { putExtra("enable", enable) }
        sendCommand(context, CMD_TOGGLE_HOTSPOT, extras, callback)
    }

    fun applySoftApConfigAsync(
        context: Context,
        ssid: String? = null,
        passphrase: String? = null,
        hiddenSsid: Boolean? = null,
        autoShutdownEnabled: Boolean? = null,
        band: Int? = null,
        maxClients: Int? = null,
        apStaConcurrency: Boolean? = null,
        callback: (CommandResponse) -> Unit
    ) {
        val extras = Intent().apply {
            if (ssid != null) putExtra("ssid", ssid)
            if (passphrase != null) putExtra("passphrase", passphrase)
            if (hiddenSsid != null) putExtra("hiddenSsid", hiddenSsid)
            if (autoShutdownEnabled != null) putExtra("autoShutdownEnabled", autoShutdownEnabled)
            if (band != null) putExtra("band", band)
            if (maxClients != null) putExtra("maxClients", maxClients)
            if (apStaConcurrency != null) putExtra("apStaConcurrency", apStaConcurrency)
        }
        sendCommand(context, CMD_APPLY_SOFTAP_CONFIG, extras, callback)
    }

    fun blockClientAsync(context: Context, mac: String, callback: (CommandResponse) -> Unit) {
        val extras = Intent().apply { putExtra("mac", mac) }
        sendCommand(context, CMD_BLOCK_CLIENT, extras, callback)
    }

    fun unblockClientAsync(context: Context, mac: String, callback: (CommandResponse) -> Unit) {
        val extras = Intent().apply { putExtra("mac", mac) }
        sendCommand(context, CMD_UNBLOCK_CLIENT, extras, callback)
    }

    fun resetQuotaAsync(context: Context, callback: (CommandResponse) -> Unit) {
        sendCommand(context, CMD_RESET_QUOTA, null, callback)
    }

    private fun sendCommand(
        context: Context,
        cmd: String,
        extraCarrier: Intent? = null,
        callback: (CommandResponse) -> Unit
    ) {
        val appCtx = context.applicationContext
        val authToken = cachedAuthToken ?: PendingIntent.getBroadcast(
            appCtx,
            0,
            Intent("com.xc.hypertool.NET_MGR_AUTH").setPackage(appCtx.packageName),
            PendingIntent.FLAG_IMMUTABLE
        ).also { cachedAuthToken = it }
        val intent = Intent(ACTION_NET_MGR_CMD).apply {
            putExtra(EXTRA_CMD, cmd)
            putExtra("auth_token", authToken)
            if (extraCarrier?.extras != null) {
                putExtras(extraCarrier.extras!!)
            }
        }

        val completed = AtomicBoolean(false)
        val timeoutRunnable = Runnable {
            if (completed.compareAndSet(false, true)) {
                callback(
                    CommandResponse(
                        ok = false,
                        message = "系统框架 Hook 未响应，请确认已在 LSPosed 勾选「系统框架」作用域并重启手机",
                        snapshot = HookSnapshot(hookActive = false)
                    )
                )
            }
        }
        mainHandler.postDelayed(timeoutRunnable, CMD_TIMEOUT_MS)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (!completed.compareAndSet(false, true)) return
                mainHandler.removeCallbacks(timeoutRunnable)
                val raw = resultData
                if (resultCode != 1 || raw.isNullOrBlank()) {
                    callback(
                        CommandResponse(
                            ok = false,
                            message = "系统框架 Hook 未激活，请确认已勾选「系统框架」作用域并重启手机",
                            snapshot = HookSnapshot(hookActive = false)
                        )
                    )
                    return
                }
                callback(parseResponse(raw))
            }
        }

        try {
            val options = BroadcastOptions.makeBasic()
                .setShareIdentityEnabled(true)
                .toBundle()
            appCtx.sendOrderedBroadcast(
                intent,
                null,
                options,
                receiver,
                mainHandler,
                0,
                null,
                null
            )
        } catch (t: Throwable) {
            if (completed.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(timeoutRunnable)
                callback(
                    CommandResponse(
                        ok = false,
                        message = "发送指令失败：${t.message ?: t.javaClass.simpleName}",
                        snapshot = HookSnapshot(hookActive = false)
                    )
                )
            }
        }
    }

    private fun parseResponse(raw: String): CommandResponse {
        return try {
            val json = JSONObject(raw)
            val ok = json.optBoolean("ok", false)
            val msg = json.optString("message", "")
            val snapObj = json.optJSONObject("snapshot")
            val snapshot = parseSnapshot(snapObj)
            CommandResponse(ok = ok, message = msg, snapshot = snapshot)
        } catch (t: Throwable) {
            CommandResponse(
                ok = false,
                message = "解析 Hook 回执失败：${t.message}",
                snapshot = HookSnapshot(hookActive = false)
            )
        }
    }

    private fun parseSnapshot(obj: JSONObject?): HookSnapshot {
        if (obj == null) return HookSnapshot(hookActive = false)
        val online = mutableListOf<String>()
        val onlineArr = obj.optJSONArray("onlineClients")
        if (onlineArr != null) {
            for (i in 0 until onlineArr.length()) {
                val m = onlineArr.optString(i).trim()
                if (m.isNotEmpty()) online.add(m)
            }
        }
        val blocked = mutableListOf<String>()
        val blockedArr = obj.optJSONArray("blockedClients")
        if (blockedArr != null) {
            for (i in 0 until blockedArr.length()) {
                val m = blockedArr.optString(i).trim()
                if (m.isNotEmpty()) blocked.add(m)
            }
        }
        val cfgObj = obj.optJSONObject("softApConfig")
        val cfg = if (cfgObj != null) {
            SoftApConfigSnapshot(
                ssid = cfgObj.optString("ssid", ""),
                passphrase = cfgObj.optString("passphrase", ""),
                securityType = cfgObj.optInt("securityType", 1),
                hiddenSsid = cfgObj.optBoolean("hiddenSsid", false),
                autoShutdownEnabled = cfgObj.optBoolean("autoShutdownEnabled", true),
                band = cfgObj.optInt("band", 3),
                maxClients = cfgObj.optInt("maxClients", 10),
                apStaConcurrency = cfgObj.optBoolean("apStaConcurrency", true)
            )
        } else {
            SoftApConfigSnapshot()
        }
        return HookSnapshot(
            hookActive = obj.optBoolean("hookActive", false),
            apState = obj.optInt("apState", 11),
            apEnabled = obj.optBoolean("apEnabled", false),
            lastBootTime = obj.optString("lastBootTime", ""),
            lastBootResult = obj.optString("lastBootResult", "尚未触发"),
            onlineClients = online,
            blockedClients = blocked,
            softApConfig = cfg,
            staticSubnetEnabled = obj.optBoolean("staticSubnetEnabled", isStaticSubnetEnabled()),
            staticSubnetCidr = obj.optString("staticSubnetCidr", getStaticSubnetCidr()),
            quotaEnabled = obj.optBoolean("quotaEnabled", isQuotaEnabled()),
            quotaLimitMb = obj.optInt("quotaLimitMb", getQuotaLimitMb()),
            quotaLimitBytes = obj.optLong("quotaLimitBytes", getQuotaLimitMb().toLong() * 1024L * 1024L),
            quotaUsedBytes = obj.optLong("quotaUsedBytes", 0L),
            quotaExceeded = obj.optBoolean("quotaExceeded", false),
            quotaAction = obj.optString("quotaAction", getQuotaAction()),
            quotaIface = obj.optString("quotaIface", "")
        )
    }
}
