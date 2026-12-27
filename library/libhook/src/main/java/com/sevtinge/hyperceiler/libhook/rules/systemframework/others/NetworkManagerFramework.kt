/*
 * This file is part of HyperCeiler.
 *
 * HyperCeiler is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Copyright (C) 2023-2026 HyperCeiler Contributions
 */
package com.sevtinge.hyperceiler.libhook.rules.systemframework.others

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.LinkAddress
import android.net.MacAddress
import android.net.wifi.WifiManager
import java.net.InetAddress
import android.os.BatteryManager
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.telephony.TelephonyManager
import com.sevtinge.hyperceiler.common.log.AndroidLog
import com.sevtinge.hyperceiler.common.utils.PrefsBridge
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.libxposed.api.XposedInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Proxy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * system_server 网络管理 Hook：
 * - 开机自动启动热点（支持开机即开 / 首次解锁后开、延迟、跳过条件与退避重试）
 * - 受控命令广播（严格校验发送方 UID 仅允许 com.xc.hypertool 或 root/system）
 * - SoftApConfiguration 直写与 SoftApCallback 在线客户端跟踪
 */
@SuppressLint("UnspecifiedRegisterReceiverFlag")
class NetworkManagerFramework : BaseHook() {

    companion object {
        private const val LOG_TAG = "NetworkManagerFramework"
        private const val ALLOWED_PACKAGE = "com.xc.hypertool"
        private const val HOT_RELOAD_CONTEXT_KEY = "NetworkManagerFramework.systemContext"

        const val ACTION_NET_MGR_CMD = "com.xc.hypertool.action.NET_MGR_CMD"
        const val EXTRA_CMD = "cmd"
        const val CMD_QUERY_SNAPSHOT = "QUERY_SNAPSHOT"
        const val CMD_TOGGLE_HOTSPOT = "TOGGLE_HOTSPOT"
        const val CMD_APPLY_SOFTAP_CONFIG = "APPLY_SOFTAP_CONFIG"
        const val CMD_BLOCK_CLIENT = "BLOCK_CLIENT"
        const val CMD_UNBLOCK_CLIENT = "UNBLOCK_CLIENT"
        const val CMD_RESET_QUOTA = "RESET_QUOTA"

        private const val TETHERING_WIFI = 0
        private const val WIFI_AP_STATE_DISABLED = 11
        private const val WIFI_AP_STATE_ENABLED = 13
        private const val BFU_CACHE_FILE = "/data/system_de/0/hypertool_softap_bfu.json"
        private const val KEY_STATIC_SUBNET_ENABLE = "net_mgr_static_subnet_enable"
        private const val KEY_STATIC_SUBNET_CIDR = "net_mgr_static_subnet_cidr"
        private const val DEFAULT_STATIC_SUBNET_CIDR = "192.168.43.1/24"
        private const val KEY_QUOTA_ENABLE = "net_mgr_quota_enable"
        private const val KEY_QUOTA_LIMIT_MB = "net_mgr_quota_limit_mb"
        private const val KEY_QUOTA_ACTION = "net_mgr_quota_action"
        private const val DEFAULT_QUOTA_LIMIT_MB = 1024
        private const val QUOTA_ACTION_NOTIFY = "notify_only"
        private const val QUOTA_ACTION_AUTO_STOP = "auto_stop"
        private const val QUOTA_POLL_INTERVAL_MS = 10_000L

        private val RETRY_DELAYS_MS = longArrayOf(5_000L, 10_000L, 15_000L)

        @Volatile
        private var sInitialized = false

        @Volatile
        private var sBootScheduled = AtomicBoolean(false)

        @Volatile
        private var sSystemContext: Context? = null

        @Volatile
        private var sApState: Int = WIFI_AP_STATE_DISABLED

        @Volatile
        private var sLastBootTime: String = ""

        @Volatile
        private var sLastBootResult: String = "尚未触发"

        @Volatile
        private var sStartedBeforeUnlock: Boolean = false

        @Volatile
        private var sLastSoftApIface: String = ""

        @Volatile
        private var sQuotaIface: String = ""

        @Volatile
        private var sQuotaBaseBytes: Long = -1L

        @Volatile
        private var sQuotaUsedBytes: Long = 0L

        @Volatile
        private var sQuotaExceeded: Boolean = false

        @Volatile
        private var sQuotaAutoStopped: Boolean = false

        @Volatile
        private var sQuotaPolling: Boolean = false

        private val sOnlineClientsByInstance = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
        private val sOnlineClientMacs = CopyOnWriteArrayList<String>()

        private val workerThread: HandlerThread by lazy {
            HandlerThread("HyperTool-NetMgr").apply { start() }
        }

        private val workerHandler: Handler by lazy {
            Handler(workerThread.looper)
        }

        private val workerExecutor: Executor = Executor { command ->
            workerHandler.post(command)
        }
    }

    private var softApCallbackProxy: Any? = null

    private val quotaCheckRunnable = object : Runnable {
        override fun run() {
            if (!sQuotaPolling || !sInitialized) return
            val ctx = sSystemContext
            if (ctx == null || !isHotspotActive(ctx)) {
                stopQuotaMonitor(preserveExceeded = sQuotaAutoStopped)
                return
            }
            try {
                sampleAndCheckQuota(ctx)
            } catch (t: Throwable) {
                AndroidLog.w(LOG_TAG, "system", "quotaCheckRunnable error", t)
            }
            if (sQuotaPolling && sApState == WIFI_AP_STATE_ENABLED) {
                workerHandler.postDelayed(this, QUOTA_POLL_INTERVAL_MS)
            }
        }
    }

    private val systemEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctx = context ?: sSystemContext ?: return
            val action = intent?.action ?: return
            try {
                when (action) {
                    Intent.ACTION_BOOT_COMPLETED -> {
                        val mode = PrefsBridge.getString("net_mgr_boot_hotspot_mode", "after_unlock")
                        if (mode == "immediate") {
                            scheduleBootHotspot(ctx, "BOOT_COMPLETED")
                        }
                    }
                    Intent.ACTION_USER_UNLOCKED -> {
                        val mode = PrefsBridge.getString("net_mgr_boot_hotspot_mode", "after_unlock")
                        if (mode == "after_unlock") {
                            scheduleBootHotspot(ctx, "USER_UNLOCKED")
                        } else if (sStartedBeforeUnlock && PrefsBridge.getBoolean("net_mgr_boot_hotspot_enable", false)) {
                            // 若在解锁前（CE 分区未解密时）以占位配置启动了热点，解锁后自动重启一次以加载真实 SSID/密码
                            sStartedBeforeUnlock = false
                            workerHandler.postDelayed({
                                refreshHotspotAfterUnlock(ctx)
                            }, 3_000L)
                        }
                    }
                }
            } catch (t: Throwable) {
                AndroidLog.w(LOG_TAG, "system", "systemEventReceiver error", t)
            }
        }
    }

    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctx = context ?: sSystemContext ?: return
            if (intent == null || intent.action != ACTION_NET_MGR_CMD) return

            val callerUid = try {
                sentFromUid
            } catch (_: Throwable) {
                -1
            }
            val callerPkg = try {
                sentFromPackage
            } catch (_: Throwable) {
                null
            }

            if (!isAuthorizedCaller(ctx, callerUid, callerPkg, intent)) {
                AndroidLog.w(LOG_TAG, "system", "Rejected unauthorized NET_MGR_CMD from uid=$callerUid pkg=$callerPkg")
                return
            }

            val cmd = intent.getStringExtra(EXTRA_CMD).orEmpty()
            val pendingResult = try {
                goAsync()
            } catch (_: Throwable) {
                null
            }

            workerHandler.post {
                val token = Binder.clearCallingIdentity()
                val response = JSONObject()
                try {
                    when (cmd) {
                        CMD_QUERY_SNAPSHOT -> {
                            response.put("ok", true)
                            response.put("snapshot", buildSnapshotJson(ctx))
                        }
                        CMD_TOGGLE_HOTSPOT -> {
                            val enable = intent.getBooleanExtra("enable", false)
                            val res = toggleHotspotSync(ctx, enable)
                            response.put("ok", res.first)
                            response.put("message", res.second)
                            response.put("snapshot", buildSnapshotJson(ctx))
                        }
                        CMD_APPLY_SOFTAP_CONFIG -> {
                            val res = applySoftApConfig(ctx, intent)
                            response.put("ok", res.first)
                            response.put("message", res.second)
                            response.put("snapshot", buildSnapshotJson(ctx))
                        }
                        CMD_BLOCK_CLIENT -> {
                            val mac = intent.getStringExtra("mac").orEmpty().trim()
                            val res = updateBlockedClient(ctx, mac, block = true)
                            response.put("ok", res.first)
                            response.put("message", res.second)
                            response.put("snapshot", buildSnapshotJson(ctx))
                        }
                        CMD_UNBLOCK_CLIENT -> {
                            val mac = intent.getStringExtra("mac").orEmpty().trim()
                            val res = updateBlockedClient(ctx, mac, block = false)
                            response.put("ok", res.first)
                            response.put("message", res.second)
                            response.put("snapshot", buildSnapshotJson(ctx))
                        }
                        CMD_RESET_QUOTA -> {
                            val res = resetQuotaBaseline(ctx)
                            response.put("ok", res.first)
                            response.put("message", res.second)
                            response.put("snapshot", buildSnapshotJson(ctx))
                        }
                        else -> {
                            response.put("ok", false)
                            response.put("message", "Unknown cmd: $cmd")
                        }
                    }
                } catch (t: Throwable) {
                    AndroidLog.w(LOG_TAG, "system", "handle cmd=$cmd failed", t)
                    try {
                        response.put("ok", false)
                        response.put("message", t.message ?: t.javaClass.simpleName)
                    } catch (_: Throwable) {
                    }
                } finally {
                    Binder.restoreCallingIdentity(token)
                    try {
                        if (pendingResult != null) {
                            pendingResult.resultCode = 1
                            pendingResult.resultData = response.toString()
                            pendingResult.finish()
                        } else {
                            setResultCode(1)
                            setResultData(response.toString())
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    override fun init() {
        val restored = getHotReloadRuntimeState(HOT_RELOAD_CONTEXT_KEY, Context::class.java)
        if (restored != null) {
            setupInSystemServer(restored)
        } else {
            resolveFallbackSystemContext()?.let { setupInSystemServer(it) }
        }

        try {
            chainAllConstructors(
                "com.android.server.accessibility.AccessibilityManagerService",
                object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        val result = chain.proceed()
                        try {
                            val ctx = chain.getArg(0) as? Context
                            if (ctx != null) setupInSystemServer(ctx)
                        } catch (_: Throwable) {
                        }
                        return result
                    }
                }
            )
        } catch (_: Throwable) {
        }

        try {
            chainAllMethods(
                "com.android.server.policy.PhoneWindowManager",
                "init",
                object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        val result = chain.proceed()
                        try {
                            val ctx = getObjectField(chain.thisObject, "mContext") as? Context
                            if (ctx != null) setupInSystemServer(ctx)
                        } catch (_: Throwable) {
                        }
                        return result
                    }
                }
            )
        } catch (_: Throwable) {
        }

        try {
            chainAllMethods(
                "com.android.server.am.ActivityManagerService",
                "finishBooting",
                object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        val result = chain.proceed()
                        try {
                            val ams = chain.thisObject
                            val ctx = (getObjectField(ams, "mContext") as? Context)
                                ?: resolveFallbackSystemContext()
                            if (ctx != null) {
                                setupInSystemServer(ctx)
                                val mode = PrefsBridge.getString("net_mgr_boot_hotspot_mode", "after_unlock")
                                if (mode == "immediate") {
                                    scheduleBootHotspot(ctx, "finishBooting")
                                }
                            }
                        } catch (t: Throwable) {
                            AndroidLog.w(LOG_TAG, "system", "finishBooting hook error", t)
                        }
                        return result
                    }
                }
            )
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "Failed to hook ActivityManagerService.finishBooting", t)
        }
    }

    private fun resolveFallbackSystemContext(): Context? {
        return try {
            val atClass = findClass("android.app.ActivityThread", null)
            val at = callStaticMethod(atClass, "currentActivityThread")
            callMethod(at, "getSystemContext") as? Context
        } catch (_: Throwable) {
            null
        }
    }

    private fun setupInSystemServer(context: Context) {
        if (sInitialized) return
        synchronized(NetworkManagerFramework::class.java) {
            if (sInitialized) return
            sSystemContext = context
            try {
                val sysFilter = IntentFilter().apply {
                    addAction(Intent.ACTION_BOOT_COMPLETED)
                    addAction(Intent.ACTION_USER_UNLOCKED)
                }
                context.registerReceiver(systemEventReceiver, sysFilter, Context.RECEIVER_EXPORTED)

                val cmdFilter = IntentFilter(ACTION_NET_MGR_CMD)
                context.registerReceiver(commandReceiver, cmdFilter, Context.RECEIVER_EXPORTED)

                registerSoftApCallback(context)
                sInitialized = true
                putHotReloadRuntimeState(HOT_RELOAD_CONTEXT_KEY, context)
                if (isHotspotActive(context)) {
                    startQuotaMonitor(resetBaseline = false)
                }

                registerHotReloadCleanup {
                    synchronized(NetworkManagerFramework::class.java) {
                        if (!sInitialized) return@synchronized
                        stopQuotaMonitor(preserveExceeded = false)
                        try {
                            context.unregisterReceiver(systemEventReceiver)
                        } catch (_: Throwable) {
                        }
                        try {
                            context.unregisterReceiver(commandReceiver)
                        } catch (_: Throwable) {
                        }
                        unregisterSoftApCallback(context)
                        sInitialized = false
                    }
                }
                AndroidLog.i(LOG_TAG, "system", "NetworkManagerFramework initialized")
            } catch (t: Throwable) {
                AndroidLog.w(LOG_TAG, "system", "setupInSystemServer failed", t)
            }
        }
    }

    private fun isAuthorizedCaller(
        context: Context,
        callerUid: Int,
        callerPkg: String?,
        intent: Intent
    ): Boolean {
        if (callerUid == 0 || callerUid == 1000) return true
        val expectedUid = try {
            context.packageManager.getPackageUid(ALLOWED_PACKAGE, 0)
        } catch (_: Throwable) {
            -1
        }
        if (expectedUid > 0 && callerUid == expectedUid && callerPkg == ALLOWED_PACKAGE) {
            return true
        }
        // 兜底校验由 AMS 签发的不可伪造 PendingIntent 凭证
        return try {
            val token = intent.getParcelableExtra("auth_token", PendingIntent::class.java)
                ?: return false
            expectedUid > 0 &&
                token.creatorUid == expectedUid &&
                token.creatorPackage == ALLOWED_PACKAGE
        } catch (_: Throwable) {
            false
        }
    }

    private fun registerSoftApCallback(context: Context) {
        try {
            val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val callbackInterface = Class.forName("android.net.wifi.WifiManager\$SoftApCallback")
            val proxy = Proxy.newProxyInstance(
                callbackInterface.classLoader,
                arrayOf(callbackInterface)
            ) { _, method, args ->
                try {
                    when (method.name) {
                        "onStateChanged" -> {
                            val state = (args?.getOrNull(0) as? Int) ?: WIFI_AP_STATE_DISABLED
                            sApState = state
                            if (state == WIFI_AP_STATE_DISABLED) {
                                sOnlineClientsByInstance.clear()
                                sOnlineClientMacs.clear()
                                stopQuotaMonitor(preserveExceeded = sQuotaAutoStopped)
                            } else if (state == WIFI_AP_STATE_ENABLED) {
                                startQuotaMonitor(resetBaseline = true)
                                sSystemContext?.let { ctx ->
                                    if (isUserUnlocked(ctx)) {
                                        persistRealSoftApConfigToDe(ctx)
                                    }
                                }
                            }
                        }
                        "onInfoChanged" -> {
                            val iface = extractSoftApIfaceFromInfoArgs(args)
                            if (!iface.isNullOrBlank()) {
                                sLastSoftApIface = iface
                            }
                        }
                        "onConnectedClientsChanged" -> {
                            val clients = extractClientList(args)
                            if (clients != null) {
                                val instanceKey = extractSoftApInstanceKey(args)
                                val macs = mutableListOf<String>()
                                for (c in clients) {
                                    if (c == null) continue
                                    val macObj = try {
                                        callMethod(c, "getMacAddress")
                                    } catch (_: Throwable) {
                                        null
                                    }
                                    val macStr = macObj?.toString()?.lowercase(Locale.ROOT)?.trim()
                                    if (!macStr.isNullOrEmpty()) {
                                        macs.add(macStr)
                                    }
                                }
                                sOnlineClientsByInstance[instanceKey] = macs.distinct()
                                rebuildOnlineClientsList()
                            }
                        }
                    }
                } catch (t: Throwable) {
                    AndroidLog.w(LOG_TAG, "system", "SoftApCallback error", t)
                }
                null
            }
            val regMethod = wifiManager.javaClass.getMethod(
                "registerSoftApCallback",
                Executor::class.java,
                callbackInterface
            )
            regMethod.invoke(wifiManager, workerExecutor, proxy)
            softApCallbackProxy = proxy
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "registerSoftApCallback failed", t)
        }
    }

    private fun unregisterSoftApCallback(context: Context) {
        val proxy = softApCallbackProxy ?: return
        try {
            val wifiManager = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val callbackInterface = Class.forName("android.net.wifi.WifiManager\$SoftApCallback")
            val unregMethod = wifiManager.javaClass.getMethod(
                "unregisterSoftApCallback",
                callbackInterface
            )
            unregMethod.invoke(wifiManager, proxy)
        } catch (_: Throwable) {
        } finally {
            softApCallbackProxy = null
        }
    }

    private fun extractClientList(args: Array<Any?>?): List<*>? {
        if (args == null) return null
        for (arg in args) {
            if (arg is List<*>) return arg
        }
        return null
    }

    private fun extractSoftApInstanceKey(args: Array<Any?>?): String {
        if (args == null) return "default"
        for (arg in args) {
            if (arg == null || arg is List<*>) continue
            try {
                val id = callMethod(arg, "getApInstanceIdentifier") as? String
                if (!id.isNullOrBlank()) return id
            } catch (_: Throwable) {
            }
        }
        return "default"
    }

    private fun rebuildOnlineClientsList() {
        val merged = LinkedHashSet<String>()
        for (list in sOnlineClientsByInstance.values) {
            merged.addAll(list)
        }
        sOnlineClientMacs.clear()
        sOnlineClientMacs.addAll(merged)
    }

    private fun isUserUnlocked(context: Context): Boolean {
        return try {
            val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
            um?.isUserUnlocked ?: true
        } catch (_: Throwable) {
            true
        }
    }

    private fun refreshHotspotAfterUnlock(context: Context) {
        val token = Binder.clearCallingIdentity()
        try {
            if (!isHotspotActive(context)) return
            sLastBootTime = nowString()
            sLastBootResult = "解锁后正在重载真实热点配置…"
            toggleHotspotSync(context, enable = false)
            Thread.sleep(1_500L)
            val res = toggleHotspotSync(context, enable = true)
            sLastBootTime = nowString()
            sLastBootResult = if (res.first) {
                "解锁后重载热点成功（已加载真实 SSID/密码）"
            } else {
                "解锁后重载热点失败（${res.second}）"
            }
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "refreshHotspotAfterUnlock error", t)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun scheduleBootHotspot(context: Context, triggerSource: String) {
        if (!PrefsBridge.getBoolean("net_mgr_boot_hotspot_enable", false)) return
        if (!sBootScheduled.compareAndSet(false, true)) return

        val delaySec = PrefsBridge.getInt("net_mgr_boot_hotspot_delay_sec", 15).coerceIn(0, 120)
        sLastBootTime = nowString()
        sLastBootResult = "已调度（触发源：$triggerSource，延迟 ${delaySec}s）"

        workerHandler.postDelayed({
            runBootHotspotAttempt(context, triggerSource, attempt = 0, startElapsed = SystemClock.elapsedRealtime())
        }, delaySec * 1000L)
    }

    private fun runBootHotspotAttempt(
        context: Context,
        triggerSource: String,
        attempt: Int,
        startElapsed: Long
    ) {
        val token = Binder.clearCallingIdentity()
        try {
            if (!PrefsBridge.getBoolean("net_mgr_boot_hotspot_enable", false)) {
                sLastBootTime = nowString()
                sLastBootResult = "开关已关闭，取消启动"
                return
            }

            if (isHotspotActive(context)) {
                sLastBootTime = nowString()
                sLastBootResult = "热点已处于开启状态，无需重复启动"
                return
            }

            val skipReason = evaluateSkipConditions(context)
            if (skipReason != null) {
                sLastBootTime = nowString()
                sLastBootResult = "已跳过（$skipReason）"
                return
            }

            val unlocked = isUserUnlocked(context)
            val bfuCfg = if (!unlocked) loadBfuSoftApConfig(context) else null
            val result = toggleHotspotSync(context, enable = true, overrideSoftApConfig = bfuCfg)
            if (result.first) {
                val costMs = SystemClock.elapsedRealtime() - startElapsed
                sLastBootTime = nowString()
                if (!unlocked && bfuCfg != null) {
                    sStartedBeforeUnlock = false
                    sLastBootResult = "未解锁前已用缓存配置直启热点（触发：$triggerSource，耗时 ${costMs}ms）"
                } else if (!unlocked) {
                    sStartedBeforeUnlock = true
                    sLastBootResult = "解锁前已预启（无缓存配置，解锁后将自动重载真实配置）"
                } else {
                    persistRealSoftApConfigToDe(context)
                    sLastBootResult = "启动成功（触发：$triggerSource，耗时 ${costMs}ms，重试 $attempt 次）"
                }
            } else if (attempt < RETRY_DELAYS_MS.size) {
                val nextDelay = RETRY_DELAYS_MS[attempt]
                sLastBootTime = nowString()
                sLastBootResult = "第 ${attempt + 1} 次失败（${result.second}），${nextDelay / 1000}s 后重试"
                workerHandler.postDelayed({
                    runBootHotspotAttempt(context, triggerSource, attempt + 1, startElapsed)
                }, nextDelay)
            } else {
                sLastBootTime = nowString()
                sLastBootResult = "启动失败（已重试 ${RETRY_DELAYS_MS.size} 次：${result.second}）"
            }
        } catch (t: Throwable) {
            sLastBootTime = nowString()
            sLastBootResult = "启动异常：${t.message ?: t.javaClass.simpleName}"
            AndroidLog.w(LOG_TAG, "system", "runBootHotspotAttempt error", t)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun evaluateSkipConditions(context: Context): String? {
        if (PrefsBridge.getBoolean("net_mgr_boot_skip_wifi", true)) {
            if (isWifiConnected(context)) {
                return "当前已连接 Wi-Fi"
            }
        }
        if (PrefsBridge.getBoolean("net_mgr_boot_skip_no_mobile", true)) {
            val airplaneOn = Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.AIRPLANE_MODE_ON,
                0
            ) == 1
            if (airplaneOn) return "飞行模式已开启"
            val mobileEnabled = try {
                val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                tm?.isDataEnabled ?: true
            } catch (_: Throwable) {
                true
            }
            if (!mobileEnabled) return "移动数据未开启"
        }
        if (PrefsBridge.getBoolean("net_mgr_boot_skip_low_battery", true)) {
            val level = try {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
            } catch (_: Throwable) {
                100
            }
            if (level in 0..19) return "电量低于 20%（当前 $level%）"
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun isWifiConnected(context: Context): Boolean {
        return try {
            val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return false
            if (!wm.isWifiEnabled) return false
            val info = wm.connectionInfo ?: return false
            info.networkId != -1 && info.ipAddress != 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun isHotspotActive(context: Context): Boolean {
        return try {
            val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val state = (callMethod(wm, "getWifiApState") as? Int) ?: sApState
            sApState = state
            state == WIFI_AP_STATE_ENABLED
        } catch (_: Throwable) {
            sApState == WIFI_AP_STATE_ENABLED
        }
    }

    private fun toggleHotspotSync(
        context: Context,
        enable: Boolean,
        overrideSoftApConfig: Any? = null
    ): Pair<Boolean, String> {
        return try {
            val tetheringManager = context.getSystemService("tethering")
                ?: return false to "未找到 TetheringManager 服务"
            if (enable) {
                startTetheringViaManager(context, tetheringManager, overrideSoftApConfig)
            } else {
                callMethod(tetheringManager, "stopTethering", TETHERING_WIFI)
                true to "已关闭热点"
            }
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "toggleHotspotSync enable=$enable failed", t)
            false to (t.message ?: t.javaClass.simpleName)
        }
    }

    private fun startTetheringViaManager(
        context: Context,
        tetheringManager: Any,
        overrideSoftApConfig: Any? = null
    ): Pair<Boolean, String> {
        val tmClass = tetheringManager.javaClass
        val callbackClass = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
        val latch = CountDownLatch(1)
        var ok = false
        var msg = "等待超时"

        val callbackProxy = Proxy.newProxyInstance(
            callbackClass.classLoader,
            arrayOf(callbackClass)
        ) { _, method, args ->
            when (method.name) {
                "onTetheringStarted" -> {
                    ok = true
                    msg = "热点已启动"
                    latch.countDown()
                }
                "onTetheringFailed" -> {
                    ok = false
                    val err = args?.getOrNull(0)
                    msg = "启动失败（错误码：$err）"
                    latch.countDown()
                }
            }
            null
        }

        val staticSubnetEnabled = PrefsBridge.getBoolean(KEY_STATIC_SUBNET_ENABLE, false)
        val staticSubnetCidr = PrefsBridge.getString(KEY_STATIC_SUBNET_CIDR, DEFAULT_STATIC_SUBNET_CIDR)

        // 若携带未解锁阶段缓存的 SoftApConfiguration 或启用了固定热点网段，优先通过 TetheringRequest.Builder 下发
        var invoked = false
        if (overrideSoftApConfig != null || staticSubnetEnabled) {
            invoked = try {
                val reqBuilderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
                val reqBuilder = reqBuilderClass.getConstructor(Int::class.javaPrimitiveType).newInstance(TETHERING_WIFI)
                if (overrideSoftApConfig != null) {
                    val softApCfgClass = Class.forName("android.net.wifi.SoftApConfiguration")
                    reqBuilderClass.getMethod("setSoftApConfiguration", softApCfgClass)
                        .invoke(reqBuilder, overrideSoftApConfig)
                }
                if (staticSubnetEnabled) {
                    applyStaticIpv4ToBuilder(reqBuilderClass, reqBuilder, staticSubnetCidr)
                }
                val request = reqBuilderClass.getMethod("build").invoke(reqBuilder)
                val reqClass = Class.forName("android.net.TetheringManager\$TetheringRequest")
                val method = tmClass.getMethod(
                    "startTethering",
                    reqClass,
                    Executor::class.java,
                    callbackClass
                )
                method.invoke(tetheringManager, request, workerExecutor, callbackProxy)
                true
            } catch (t: Throwable) {
                AndroidLog.w(LOG_TAG, "system", "startTethering via TetheringRequest failed, fallback", t)
                if (overrideSoftApConfig != null) {
                    try {
                        val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                        if (wm != null) callMethod(wm, "setSoftApConfiguration", overrideSoftApConfig)
                    } catch (_: Throwable) {
                    }
                }
                false
            }
        }

        // 常规尝试 startTethering(int type, Executor executor, StartTetheringCallback callback)
        if (!invoked) {
            invoked = try {
                val method = tmClass.getMethod(
                    "startTethering",
                    Int::class.javaPrimitiveType,
                    Executor::class.java,
                    callbackClass
                )
                method.invoke(tetheringManager, TETHERING_WIFI, workerExecutor, callbackProxy)
                true
            } catch (_: NoSuchMethodException) {
                false
            }
        }

        if (!invoked) {
            // 兼容 Android 14+ TetheringRequest 重载
            val reqBuilderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
            val reqBuilder = reqBuilderClass.getConstructor(Int::class.javaPrimitiveType).newInstance(TETHERING_WIFI)
            val request = reqBuilderClass.getMethod("build").invoke(reqBuilder)
            val reqClass = Class.forName("android.net.TetheringManager\$TetheringRequest")
            val method = tmClass.getMethod(
                "startTethering",
                reqClass,
                Executor::class.java,
                callbackClass
            )
            method.invoke(tetheringManager, request, workerExecutor, callbackProxy)
        }

        val completed = latch.await(4500L, TimeUnit.MILLISECONDS)
        return if (completed) ok to msg else (true to "已下发启动指令")
    }

    private fun applyStaticIpv4ToBuilder(
        reqBuilderClass: Class<*>,
        reqBuilder: Any,
        cidrRaw: String
    ) {
        val pair = parseStaticIpv4Pair(cidrRaw)
        if (pair == null) {
            AndroidLog.w(LOG_TAG, "system", "Invalid static subnet CIDR ignored: $cidrRaw")
            return
        }
        try {
            val linkAddrClass = LinkAddress::class.java
            val localLink = createLinkAddress(pair.first, 24)
            val clientLink = createLinkAddress(pair.second, 24)
            reqBuilderClass.getMethod("setStaticIpv4Addresses", linkAddrClass, linkAddrClass)
                .invoke(reqBuilder, localLink, clientLink)
            AndroidLog.i(LOG_TAG, "system", "Applied static hotspot IPv4: local=${pair.first}/24 client=${pair.second}/24")
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "setStaticIpv4Addresses reflection failed, fallback to default subnet", t)
        }
    }

    private fun createLinkAddress(ip: String, prefixLen: Int): LinkAddress {
        val inet = InetAddress.getByName(ip)
        return try {
            val ctor = LinkAddress::class.java.getDeclaredConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
            ctor.isAccessible = true
            ctor.newInstance(inet, prefixLen)
        } catch (_: Throwable) {
            val ctor = LinkAddress::class.java.getDeclaredConstructor(String::class.java)
            ctor.isAccessible = true
            ctor.newInstance("$ip/$prefixLen")
        }
    }

    private fun parseStaticIpv4Pair(cidrRaw: String): Pair<String, String>? {
        val cleaned = cidrRaw.trim()
        val parts = cleaned.split("/")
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
        val host = nums[3]
        if (host !in 1..254) return null
        val clientHost = if (host < 254) host + 1 else host - 1
        val localIp = "${nums[0]}.${nums[1]}.${nums[2]}.$host"
        val clientIp = "${nums[0]}.${nums[1]}.${nums[2]}.$clientHost"
        return localIp to clientIp
    }

    private fun persistRealSoftApConfigToDe(context: Context) {
        try {
            if (!isUserUnlocked(context)) return
            val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val cfg = callMethod(wm, "getSoftApConfiguration") ?: return
            val ssid = try {
                (callMethod(cfg, "getWifiSsid")?.toString()?.removeSurrounding("\""))
                    ?: (callMethod(cfg, "getSsid") as? String)
                    ?: ""
            } catch (_: Throwable) {
                (callMethod(cfg, "getSsid") as? String) ?: ""
            }
            if (ssid.isBlank()) return
            val passphrase = (callMethod(cfg, "getPassphrase") as? String) ?: ""
            val securityType = (callMethod(cfg, "getSecurityType") as? Int) ?: if (passphrase.isEmpty()) 0 else 1
            val band = (callMethod(cfg, "getBand") as? Int) ?: 3
            val hidden = (callMethod(cfg, "isHiddenSsid") as? Boolean) ?: false
            val autoShutdown = (callMethod(cfg, "isAutoShutdownEnabled") as? Boolean) ?: true

            val json = JSONObject().apply {
                put("ssid", ssid)
                put("passphrase", passphrase)
                put("securityType", securityType)
                put("band", band)
                put("hiddenSsid", hidden)
                put("autoShutdownEnabled", autoShutdown)
            }
            val f = File(BFU_CACHE_FILE)
            f.writeText(json.toString())
            f.setReadable(false, false)
            f.setReadable(true, true)
            f.setWritable(false, false)
            f.setWritable(true, true)
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "persistRealSoftApConfigToDe failed", t)
        }
    }

    private fun loadBfuSoftApConfig(context: Context): Any? {
        return try {
            var ssid = ""
            var passphrase = ""
            var securityType = 1
            var band = 3
            var hidden = false
            var autoShutdown = true

            val f = File(BFU_CACHE_FILE)
            if (f.isFile && f.canRead()) {
                val json = JSONObject(f.readText())
                ssid = json.optString("ssid", "")
                passphrase = json.optString("passphrase", "")
                securityType = json.optInt("securityType", if (passphrase.isEmpty()) 0 else 1)
                band = json.optInt("band", 3)
                hidden = json.optBoolean("hiddenSsid", false)
                autoShutdown = json.optBoolean("autoShutdownEnabled", true)
            } else {
                // 兜底从 PrefsBridge（DE 分区）读取
                ssid = PrefsBridge.getString("net_mgr_bfu_ap_ssid", "")
                passphrase = PrefsBridge.getString("net_mgr_bfu_ap_passphrase", "")
                securityType = PrefsBridge.getInt("net_mgr_bfu_ap_security_type", if (passphrase.isEmpty()) 0 else 1)
                band = PrefsBridge.getInt("net_mgr_bfu_ap_band", 3)
                hidden = PrefsBridge.getBoolean("net_mgr_bfu_ap_hidden", false)
            }

            if (ssid.isBlank()) return null

            val builderClass = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
            val builder = builderClass.getDeclaredConstructor().newInstance()
            try {
                callMethod(builder, "setSsid", ssid)
            } catch (_: Throwable) {
                val wifiSsidClass = Class.forName("android.net.wifi.WifiSsid")
                val wifiSsid = callStaticMethod(wifiSsidClass, "fromBytes", ssid.toByteArray())
                callMethod(builder, "setWifiSsid", wifiSsid)
            }
            if (passphrase.isEmpty() || securityType == 0) {
                callMethod(builder, "setPassphrase", null, 0)
            } else {
                callMethod(builder, "setPassphrase", passphrase, securityType)
            }
            try {
                callMethod(builder, "setBand", band)
            } catch (_: Throwable) {
            }
            try {
                callMethod(builder, "setHiddenSsid", hidden)
            } catch (_: Throwable) {
            }
            try {
                callMethod(builder, "setAutoShutdownEnabled", autoShutdown)
            } catch (_: Throwable) {
            }
            callMethod(builder, "build")
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "loadBfuSoftApConfig failed", t)
            null
        }
    }

    private fun applySoftApConfig(context: Context, intent: Intent): Pair<Boolean, String> {
        return try {
            val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return false to "WifiManager 不可用"
            val currentCfg = callMethod(wm, "getSoftApConfiguration")
                ?: return false to "无法读取当前 SoftApConfiguration"

            val builderClass = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
            val cfgClass = Class.forName("android.net.wifi.SoftApConfiguration")
            val builder = builderClass.getConstructor(cfgClass).newInstance(currentCfg)

            if (intent.hasExtra("ssid")) {
                val ssid = intent.getStringExtra("ssid")?.trim().orEmpty()
                if (ssid.isNotEmpty()) {
                    try {
                        callMethod(builder, "setSsid", ssid)
                    } catch (_: Throwable) {
                        val wifiSsidClass = Class.forName("android.net.wifi.WifiSsid")
                        val wifiSsid = callStaticMethod(wifiSsidClass, "fromBytes", ssid.toByteArray())
                        callMethod(builder, "setWifiSsid", wifiSsid)
                    }
                }
            }

            if (intent.hasExtra("passphrase")) {
                val pwd = intent.getStringExtra("passphrase").orEmpty()
                if (pwd.isEmpty()) {
                    callMethod(builder, "setPassphrase", null, 0) // SECURITY_TYPE_OPEN = 0
                } else if (pwd.length >= 8) {
                    val curSecType = (callMethod(currentCfg, "getSecurityType") as? Int) ?: 1
                    val targetSec = if (curSecType == 0) 1 else curSecType // 1 = WPA2_PSK
                    callMethod(builder, "setPassphrase", pwd, targetSec)
                }
            }

            if (intent.hasExtra("hiddenSsid")) {
                callMethod(builder, "setHiddenSsid", intent.getBooleanExtra("hiddenSsid", false))
            }

            if (intent.hasExtra("autoShutdownEnabled")) {
                callMethod(builder, "setAutoShutdownEnabled", intent.getBooleanExtra("autoShutdownEnabled", true))
            }

            if (intent.hasExtra("band")) {
                val band = intent.getIntExtra("band", 3) // 1=2G, 2=5G, 3=2G|5G
                callMethod(builder, "setBand", band)
            }

            if (intent.hasExtra("maxClients")) {
                val maxClients = intent.getIntExtra("maxClients", 10).coerceIn(1, 32)
                try {
                    callMethod(builder, "setMaxNumberOfClients", maxClients)
                } catch (_: Throwable) {
                }
            }

            if (intent.hasExtra("apStaConcurrency")) {
                val enableApSta = intent.getBooleanExtra("apStaConcurrency", true)
                try {
                    callMethod(builder, "setBridgedModeOpportunisticShutdownEnabled", !enableApSta)
                } catch (_: Throwable) {
                }
            }

            val newCfg = callMethod(builder, "build")
            val applied = (callMethod(wm, "setSoftApConfiguration", newCfg) as? Boolean) ?: true
            if (applied) {
                true to "热点配置已即时写入"
            } else {
                false to "系统拒绝写入 SoftApConfiguration"
            }
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "applySoftApConfig failed", t)
            false to (t.message ?: t.javaClass.simpleName)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun updateBlockedClient(context: Context, macStr: String, block: Boolean): Pair<Boolean, String> {
        if (macStr.isEmpty()) return false to "MAC 地址为空"
        return try {
            val targetMac = MacAddress.fromString(macStr)
            val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return false to "WifiManager 不可用"
            val currentCfg = callMethod(wm, "getSoftApConfiguration")
                ?: return false to "无法读取当前 SoftApConfiguration"

            val existing = (callMethod(currentCfg, "getBlockedClientList") as? List<MacAddress>)
                ?.toMutableList() ?: mutableListOf()

            if (block) {
                if (existing.none { it.toString().equals(targetMac.toString(), ignoreCase = true) }) {
                    existing.add(targetMac)
                }
            } else {
                existing.removeAll { it.toString().equals(targetMac.toString(), ignoreCase = true) }
            }

            val builderClass = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
            val cfgClass = Class.forName("android.net.wifi.SoftApConfiguration")
            val builder = builderClass.getConstructor(cfgClass).newInstance(currentCfg)
            callMethod(builder, "setClientControlByUserEnabled", false)
            callMethod(builder, "setBlockedClientList", existing)
            val newCfg = callMethod(builder, "build")
            val applied = (callMethod(wm, "setSoftApConfiguration", newCfg) as? Boolean) ?: true
            if (applied) {
                if (block) {
                    sOnlineClientMacs.removeAll { it.equals(macStr, ignoreCase = true) }
                    true to "已踢出并拉黑 $macStr"
                } else {
                    true to "已解除拉黑 $macStr"
                }
            } else {
                false to "更新黑名单失败"
            }
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "updateBlockedClient mac=$macStr block=$block failed", t)
            false to (t.message ?: t.javaClass.simpleName)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun buildSnapshotJson(context: Context): JSONObject {
        val root = JSONObject()
        val active = isHotspotActive(context)
        if (active) {
            if (!sQuotaPolling && sInitialized) {
                startQuotaMonitor(resetBaseline = false)
            }
            sampleAndCheckQuota(context)
        }
        val quotaEnabled = PrefsBridge.getBoolean(KEY_QUOTA_ENABLE, false)
        val quotaLimitMb = PrefsBridge.getInt(KEY_QUOTA_LIMIT_MB, DEFAULT_QUOTA_LIMIT_MB).coerceAtLeast(1)
        val quotaLimitBytes = quotaLimitMb.toLong() * 1024L * 1024L
        val quotaAction = PrefsBridge.getString(KEY_QUOTA_ACTION, QUOTA_ACTION_NOTIFY)

        root.put("hookActive", true)
        root.put("apState", sApState)
        root.put("apEnabled", active)
        root.put("lastBootTime", sLastBootTime)
        root.put("lastBootResult", sLastBootResult)
        root.put("staticSubnetEnabled", PrefsBridge.getBoolean(KEY_STATIC_SUBNET_ENABLE, false))
        root.put("staticSubnetCidr", PrefsBridge.getString(KEY_STATIC_SUBNET_CIDR, DEFAULT_STATIC_SUBNET_CIDR))
        root.put("quotaEnabled", quotaEnabled)
        root.put("quotaLimitMb", quotaLimitMb)
        root.put("quotaLimitBytes", quotaLimitBytes)
        root.put("quotaUsedBytes", sQuotaUsedBytes)
        root.put("quotaExceeded", sQuotaExceeded)
        root.put("quotaAction", quotaAction)
        root.put("quotaIface", sQuotaIface)

        val onlineArr = JSONArray()
        for (mac in sOnlineClientMacs) {
            onlineArr.put(mac)
        }
        root.put("onlineClients", onlineArr)

        val cfgJson = JSONObject()
        val blockedArr = JSONArray()
        try {
            val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val cfg = if (wm != null) callMethod(wm, "getSoftApConfiguration") else null
            if (cfg != null) {
                val ssid = try {
                    (callMethod(cfg, "getWifiSsid")?.toString()?.removeSurrounding("\""))
                        ?: (callMethod(cfg, "getSsid") as? String)
                        ?: ""
                } catch (_: Throwable) {
                    (callMethod(cfg, "getSsid") as? String) ?: ""
                }
                val passphrase = try {
                    (callMethod(cfg, "getPassphrase") as? String) ?: ""
                } catch (_: Throwable) {
                    ""
                }
                val securityType = try {
                    (callMethod(cfg, "getSecurityType") as? Int) ?: if (passphrase.isEmpty()) 0 else 1
                } catch (_: Throwable) {
                    if (passphrase.isEmpty()) 0 else 1
                }
                val hidden = try {
                    (callMethod(cfg, "isHiddenSsid") as? Boolean) ?: false
                } catch (_: Throwable) {
                    false
                }
                val autoShutdown = try {
                    (callMethod(cfg, "isAutoShutdownEnabled") as? Boolean) ?: true
                } catch (_: Throwable) {
                    true
                }
                val band = try {
                    (callMethod(cfg, "getBand") as? Int) ?: 3
                } catch (_: Throwable) {
                    3
                }
                val maxClients = try {
                    (callMethod(cfg, "getMaxNumberOfClients") as? Int) ?: 10
                } catch (_: Throwable) {
                    10
                }
                val apStaConcurrency = try {
                    val oppShutdown = (callMethod(cfg, "isBridgedModeOpportunisticShutdownEnabled") as? Boolean) ?: false
                    !oppShutdown
                } catch (_: Throwable) {
                    true
                }

                cfgJson.put("ssid", ssid)
                cfgJson.put("passphrase", passphrase)
                cfgJson.put("securityType", securityType)
                cfgJson.put("hiddenSsid", hidden)
                cfgJson.put("autoShutdownEnabled", autoShutdown)
                cfgJson.put("band", band)
                cfgJson.put("maxClients", maxClients)
                cfgJson.put("apStaConcurrency", apStaConcurrency)

                // 解锁状态下同步缓存一份真实配置到 DE 分区，供下次重启未解锁前（BFU）直启热点使用
                if (isUserUnlocked(context) && ssid.isNotBlank()) {
                    persistRealSoftApConfigToDe(context)
                }

                val blocked = callMethod(cfg, "getBlockedClientList") as? List<MacAddress>
                blocked?.forEach { blockedArr.put(it.toString().lowercase(Locale.ROOT)) }
            }
        } catch (t: Throwable) {
            AndroidLog.w(LOG_TAG, "system", "buildSnapshotJson SoftApConfiguration error", t)
        }
        root.put("softApConfig", cfgJson)
        root.put("blockedClients", blockedArr)
        return root
    }

    private fun startQuotaMonitor(resetBaseline: Boolean) {
        workerHandler.removeCallbacks(quotaCheckRunnable)
        if (resetBaseline) {
            sQuotaIface = ""
            sQuotaBaseBytes = -1L
            sQuotaUsedBytes = 0L
            sQuotaExceeded = false
            sQuotaAutoStopped = false
        }
        sQuotaPolling = true
        workerHandler.postDelayed(quotaCheckRunnable, 1_500L)
    }

    private fun stopQuotaMonitor(preserveExceeded: Boolean) {
        sQuotaPolling = false
        workerHandler.removeCallbacks(quotaCheckRunnable)
        sQuotaIface = ""
        sQuotaBaseBytes = -1L
        if (!preserveExceeded) {
            sQuotaUsedBytes = 0L
            sQuotaExceeded = false
        }
        sQuotaAutoStopped = false
    }

    private fun resetQuotaBaseline(context: Context): Pair<Boolean, String> {
        val iface = resolveHotspotStatsIface()
        if (iface.isNotEmpty()) {
            val total = readIfaceTotalBytes(iface)
            if (total != null) {
                sQuotaIface = iface
                sQuotaBaseBytes = total
            } else {
                sQuotaBaseBytes = -1L
            }
        } else {
            sQuotaIface = ""
            sQuotaBaseBytes = -1L
        }
        sQuotaUsedBytes = 0L
        sQuotaExceeded = false
        sQuotaAutoStopped = false
        return true to "已重置本次热点流量计数"
    }

    private fun sampleAndCheckQuota(context: Context) {
        var iface = sQuotaIface
        if (iface.isEmpty() || !isIfaceUp(iface)) {
            iface = resolveHotspotStatsIface()
            if (iface.isEmpty()) return
            if (iface != sQuotaIface) {
                sQuotaIface = iface
                sQuotaBaseBytes = -1L
            }
        }
        val curTotal = readIfaceTotalBytes(iface) ?: return
        if (sQuotaBaseBytes < 0L || curTotal < sQuotaBaseBytes) {
            // 首次采样或网卡重置计数时重锚基线
            sQuotaBaseBytes = curTotal
            sQuotaUsedBytes = 0L
        } else {
            sQuotaUsedBytes = (curTotal - sQuotaBaseBytes).coerceAtLeast(0L)
        }

        val quotaEnabled = PrefsBridge.getBoolean(KEY_QUOTA_ENABLE, false)
        if (!quotaEnabled) {
            sQuotaExceeded = false
            return
        }
        val limitMb = PrefsBridge.getInt(KEY_QUOTA_LIMIT_MB, DEFAULT_QUOTA_LIMIT_MB).coerceAtLeast(1)
        val limitBytes = limitMb.toLong() * 1024L * 1024L
        if (sQuotaUsedBytes >= limitBytes) {
            sQuotaExceeded = true
            val action = PrefsBridge.getString(KEY_QUOTA_ACTION, QUOTA_ACTION_NOTIFY)
            if (action == QUOTA_ACTION_AUTO_STOP && !sQuotaAutoStopped) {
                sQuotaAutoStopped = true
                AndroidLog.i(
                    LOG_TAG,
                    "system",
                    "Hotspot quota exceeded ($sQuotaUsedBytes >= $limitBytes bytes on $iface), auto-stopping hotspot"
                )
                val token = Binder.clearCallingIdentity()
                try {
                    toggleHotspotSync(context, enable = false)
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
            }
        } else {
            sQuotaExceeded = false
        }
    }

    private fun extractSoftApIfaceFromInfoArgs(args: Array<Any?>?): String? {
        if (args == null) return null
        for (arg in args) {
            if (arg == null) continue
            if (arg is List<*>) {
                for (item in arg) {
                    if (item == null) continue
                    val id = try {
                        callMethod(item, "getApInstanceIdentifier") as? String
                    } catch (_: Throwable) {
                        null
                    }
                    if (!id.isNullOrBlank()) return id
                }
            } else {
                val id = try {
                    callMethod(arg, "getApInstanceIdentifier") as? String
                } catch (_: Throwable) {
                    null
                }
                if (!id.isNullOrBlank()) return id
            }
        }
        return null
    }

    private fun resolveHotspotStatsIface(): String {
        val hinted = sLastSoftApIface.trim()
        if (hinted.isNotEmpty() && isIfaceUp(hinted)) {
            return hinted
        }
        val netDir = File("/sys/class/net")
        val names = try {
            netDir.list()?.toList().orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        if (names.isEmpty()) return ""
        val priorityPrefixes = listOf("wlan2", "swlan", "ap", "softap", "wlan1")
        for (prefix in priorityPrefixes) {
            val match = names.firstOrNull { name ->
                name.startsWith(prefix) && isIfaceUp(name)
            }
            if (match != null) return match
        }
        return ""
    }

    private fun isIfaceUp(iface: String): Boolean {
        val dir = File("/sys/class/net/$iface")
        if (!dir.isDirectory) return false
        val oper = try {
            File(dir, "operstate").readText().trim().lowercase(Locale.ROOT)
        } catch (_: Throwable) {
            ""
        }
        if (oper == "up") return true
        val carrier = try {
            File(dir, "carrier").readText().trim()
        } catch (_: Throwable) {
            ""
        }
        return carrier == "1"
    }

    private fun readIfaceTotalBytes(iface: String): Long? {
        return try {
            val rx = File("/sys/class/net/$iface/statistics/rx_bytes").readText().trim().toLongOrNull()
                ?: return null
            val tx = File("/sys/class/net/$iface/statistics/tx_bytes").readText().trim().toLongOrNull()
                ?: return null
            (rx + tx).coerceAtLeast(0L)
        } catch (_: Throwable) {
            null
        }
    }

    private fun nowString(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
    }
}
