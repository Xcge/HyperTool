package com.sevtinge.hyperceiler.netmanager.ui

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.home.SubSettingLauncher
import com.sevtinge.hyperceiler.netmanager.core.NetHookBridge
import com.sevtinge.hyperceiler.netmanager.core.NetOptManager
import com.sevtinge.hyperceiler.netmanager.data.NetDiagRepository
import fan.appcompat.app.AppCompatActivity

/**
 * 网络管理首页：
 * - 顶部实时状态卡（热点启停开关、SSID、热点接口与网关 IP、在线设备数、实时速率、网口优化状态胶囊）；
 * - 4 个功能入口：开机自启与热点配置、在线设备与黑名单、网口性能优化、网卡与端口诊断；
 * - Surfing 共存模式提示。
 */
class NetworkManagerHomeFragment : Fragment() {

    private var scrollView: NestedScrollView? = null
    private var hookBanner: LinearLayout? = null
    private var hookBannerText: TextView? = null
    private var optCapsule: TextView? = null
    private var hotspotCapsule: TextView? = null
    private var ssidTv: TextView? = null
    private var ifaceIpTv: TextView? = null
    private var onlineCountTv: TextView? = null
    private var speedTv: TextView? = null
    private var bootLogTv: TextView? = null
    private var btnToggleHotspot: TextView? = null

    private var entryHotspotCfg: View? = null
    private var entryClients: View? = null
    private var entryNetOpt: View? = null
    private var entryDiag: View? = null
    private var entryHotspotCfgSummary: TextView? = null
    private var entryClientsSummary: TextView? = null
    private var entryNetOptSummary: TextView? = null

    private var lastSnapshot: NetHookBridge.HookSnapshot = NetHookBridge.HookSnapshot()
    private var lastTrafficSample: NetDiagRepository.TrafficSample? = null
    private var currentHotspotIface: String? = null
    private var lastHotspotNeighMacs: Set<String> = emptySet()
    private var optimisticApEnabled: Boolean? = null
    private var toggleSeq: Int = 0

    private val speedHandler = Handler(Looper.getMainLooper())
    private val speedTicker = object : Runnable {
        override fun run() {
            if (!isAliveUi()) return
            NetDiagRepository.collectTrafficSampleAsync(currentHotspotIface) { sample ->
                if (!isAliveUi() || sample == null) return@collectTrafficSampleAsync
                val prev = lastTrafficSample
                if (prev != null && prev.iface == sample.iface && sample.timestampMs > prev.timestampMs) {
                    val dtSec = (sample.timestampMs - prev.timestampMs) / 1000.0
                    if (dtSec > 0.2) {
                        val rxRate = ((sample.rxBytes - prev.rxBytes) / dtSec).toLong().coerceAtLeast(0L)
                        val txRate = ((sample.txBytes - prev.txBytes) / dtSec).toLong().coerceAtLeast(0L)
                        speedTv?.text = "↓ ${NetDiagRepository.formatSpeed(rxRate)}  ↑ ${NetDiagRepository.formatSpeed(txRate)}"
                    }
                }
                lastTrafficSample = sample
            }
            speedHandler.postDelayed(this, SPEED_POLL_INTERVAL_MS)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_network_manager_home, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.appCompatActionBar?.apply {
            setTitle(R.string.network_manager_title)
            setDisplayHomeAsUpEnabled(true)
        }
        setupMenu()
        bindViews(view)
        applySafeInsets(view)
        bindActions()
        refreshAll()
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
        speedHandler.removeCallbacks(speedTicker)
        speedHandler.postDelayed(speedTicker, SPEED_POLL_INTERVAL_MS)
    }

    override fun onPause() {
        super.onPause()
        speedHandler.removeCallbacks(speedTicker)
    }

    private fun setupMenu() {
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, R.string.net_mgr_refresh)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    return when (menuItem.itemId) {
                        android.R.id.home -> {
                            activity?.onBackPressedDispatcher?.onBackPressed()
                            true
                        }
                        MENU_REFRESH -> {
                            refreshAll()
                            true
                        }
                        else -> false
                    }
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED
        )
    }

    private fun applySafeInsets(root: View) {
        val scroll = scrollView ?: return
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val contentInset = (activity as? AppCompatActivity)?.contentInset
            val top = maxOf(sysBars.top, contentInset?.top ?: 0)
            val bottom = maxOf(sysBars.bottom, contentInset?.bottom ?: 0)
            v.setPadding(sysBars.left, top, sysBars.right, bottom)
            insets
        }
        root.post {
            val contentInset = (activity as? AppCompatActivity)?.contentInset
            if (contentInset != null && (contentInset.top > scroll.paddingTop || contentInset.bottom > scroll.paddingBottom)) {
                scroll.setPadding(
                    maxOf(scroll.paddingLeft, contentInset.left),
                    maxOf(scroll.paddingTop, contentInset.top),
                    maxOf(scroll.paddingRight, contentInset.right),
                    maxOf(scroll.paddingBottom, contentInset.bottom)
                )
            }
            ViewCompat.requestApplyInsets(scroll)
        }
    }

    private fun bindViews(view: View) {
        scrollView = view.findViewById(R.id.net_home_scroll)
        hookBanner = view.findViewById(R.id.net_hook_banner)
        hookBannerText = view.findViewById(R.id.net_hook_banner_text)
        optCapsule = view.findViewById(R.id.net_opt_capsule)
        hotspotCapsule = view.findViewById(R.id.net_hotspot_capsule)
        ssidTv = view.findViewById(R.id.net_hotspot_ssid)
        ifaceIpTv = view.findViewById(R.id.net_hotspot_iface_ip)
        onlineCountTv = view.findViewById(R.id.net_online_count)
        speedTv = view.findViewById(R.id.net_realtime_speed)
        bootLogTv = view.findViewById(R.id.net_boot_log_summary)
        btnToggleHotspot = view.findViewById(R.id.net_btn_toggle_hotspot)

        entryHotspotCfg = view.findViewById(R.id.net_entry_hotspot_cfg)
        entryClients = view.findViewById(R.id.net_entry_clients)
        entryNetOpt = view.findViewById(R.id.net_entry_net_opt)
        entryDiag = view.findViewById(R.id.net_entry_diag)
        entryHotspotCfgSummary = view.findViewById(R.id.net_entry_hotspot_cfg_summary)
        entryClientsSummary = view.findViewById(R.id.net_entry_clients_summary)
        entryNetOptSummary = view.findViewById(R.id.net_entry_net_opt_summary)
    }

    private fun bindActions() {
        btnToggleHotspot?.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            if (!lastSnapshot.hookActive) {
                showToast(getString(R.string.net_mgr_hook_inactive_hint))
                return@setOnClickListener
            }
            val currentShown = optimisticApEnabled ?: lastSnapshot.apEnabled
            val targetEnable = !currentShown
            val mySeq = ++toggleSeq
            // 乐观更新：点击瞬间切换按钮与状态胶囊，避免操作延迟感
            optimisticApEnabled = targetEnable
            renderHotspotState(enabled = targetEnable)

            NetHookBridge.toggleHotspotAsync(ctx, targetEnable) { resp ->
                if (!isAliveUi() || mySeq != toggleSeq) return@toggleHotspotAsync
                optimisticApEnabled = null
                if (!resp.ok) {
                    renderHookSnapshot(resp.snapshot)
                    if (resp.message.isNotBlank()) showToast(resp.message)
                } else {
                    renderHookSnapshot(resp.snapshot)
                }
                refreshDiag()
            }
        }

        entryHotspotCfg?.setOnClickListener {
            SubSettingLauncher(requireContext())
                .setDestination(HotspotConfigFragment::class.java.name)
                .setTitleRes(R.string.net_mgr_entry_hotspot_cfg_title)
                .setIsSecondLayerPage(true)
                .launch()
        }

        entryClients?.setOnClickListener {
            SubSettingLauncher(requireContext())
                .setDestination(HotspotClientsFragment::class.java.name)
                .setTitleRes(R.string.net_mgr_entry_clients_title)
                .setIsSecondLayerPage(true)
                .launch()
        }

        entryNetOpt?.setOnClickListener {
            SubSettingLauncher(requireContext())
                .setDestination(NetOptFragment::class.java.name)
                .setTitleRes(R.string.net_mgr_opt_title)
                .setIsSecondLayerPage(true)
                .launch()
        }

        entryDiag?.setOnClickListener {
            SubSettingLauncher(requireContext())
                .setDestination(NetDiagFragment::class.java.name)
                .setTitleRes(R.string.net_mgr_diag_title)
                .setIsSecondLayerPage(true)
                .launch()
        }
    }

    private fun refreshAll() {
        val ctx = context ?: return
        NetHookBridge.querySnapshotAsync(ctx) { snap ->
            if (!isAliveUi()) return@querySnapshotAsync
            renderHookSnapshot(snap)
        }
        refreshDiag()
        NetOptManager.queryStatusAsync { status ->
            if (!isAliveUi()) return@queryStatusAsync
            if (status.running) {
                optCapsule?.text = "网口优化：开"
                optCapsule?.setTextColor(Color.parseColor("#FF25C26E"))
                entryNetOptSummary?.text = "运行中（PID ${status.pid}）· 检测到 ${status.usbInterfaces.size} 个 USB/以太网口"
            } else {
                optCapsule?.text = "网口优化：关"
                optCapsule?.setTextColor(Color.parseColor("#FF808080"))
                entryNetOptSummary?.text = getString(R.string.net_mgr_entry_net_opt_summary)
            }
        }
    }

    private fun refreshDiag() {
        NetDiagRepository.collectDiagAsync { bundle ->
            if (!isAliveUi()) return@collectDiagAsync
            currentHotspotIface = bundle.hotspotIface.ifBlank { null }
            ifaceIpTv?.text = if (bundle.hotspotIface.isNotEmpty() && bundle.hotspotGatewayIp.isNotEmpty()) {
                "${bundle.hotspotIface} · ${bundle.hotspotGatewayIp}"
            } else if (bundle.hotspotIface.isNotEmpty()) {
                bundle.hotspotIface
            } else {
                "未活跃"
            }
            val activeIface = bundle.hotspotIface
            lastHotspotNeighMacs = if (activeIface.isNotEmpty()) {
                bundle.neighbors
                    .filter {
                        it.iface == activeIface &&
                            !it.ip.contains(":") &&
                            (it.state == "REACHABLE" || it.state == "DELAY" || it.state == "PROBE")
                    }
                    .map { it.mac.lowercase() }
                    .toSet()
            } else {
                emptySet()
            }
            updateOnlineCountUi()
            if (bundle.trafficSample != null && lastTrafficSample == null) {
                lastTrafficSample = bundle.trafficSample
            }
        }
    }

    private fun renderHookSnapshot(snap: NetHookBridge.HookSnapshot) {
        lastSnapshot = snap
        if (!snap.hookActive) {
            hookBanner?.visibility = View.VISIBLE
            hookBannerText?.setText(R.string.net_mgr_hook_inactive_hint)
            hotspotCapsule?.text = "Hook 未激活"
            hotspotCapsule?.setTextColor(Color.parseColor("#FFE05A47"))
            ssidTv?.text = "等待系统框架 Hook 生效"
            onlineCountTv?.text = "0"
            updateToggleButton(enabled = false)
            return
        }

        hookBanner?.visibility = View.GONE
        val shownEnabled = optimisticApEnabled ?: snap.apEnabled
        renderHotspotState(enabled = shownEnabled)
        ssidTv?.text = snap.softApConfig.ssid.ifBlank { "未命名热点" }
        updateOnlineCountUi()

        val bootTimePrefix = if (snap.lastBootTime.isNotBlank()) "${snap.lastBootTime} · " else ""
        bootLogTv?.text = "最近开机自启：$bootTimePrefix${snap.lastBootResult}"

        val bootOnText = if (NetHookBridge.isBootHotspotEnabled()) {
            val modeText = if (NetHookBridge.getBootHotspotMode() == "immediate") "开机即开" else "解锁后开"
            "已开启（$modeText · 延迟 ${NetHookBridge.getBootHotspotDelaySec()}s）"
        } else {
            "未开启开机自动启动热点"
        }
        entryHotspotCfgSummary?.text = bootOnText
    }

    private fun renderHotspotState(enabled: Boolean) {
        hotspotCapsule?.text = getString(if (enabled) R.string.net_mgr_hotspot_on else R.string.net_mgr_hotspot_off)
        hotspotCapsule?.setTextColor(
            Color.parseColor(if (enabled) "#FF25C26E" else "#FF808080")
        )
        updateToggleButton(enabled = enabled)
    }

    private fun updateOnlineCountUi() {
        if (!lastSnapshot.hookActive) return
        val enabled = optimisticApEnabled ?: lastSnapshot.apEnabled
        val mergedOnline = if (enabled) {
            val blocked = lastSnapshot.blockedClients.map { it.lowercase() }.toSet()
            val set = LinkedHashSet<String>()
            lastSnapshot.onlineClients.forEach { set.add(it.lowercase()) }
            lastHotspotNeighMacs.forEach { if (!blocked.contains(it)) set.add(it) }
            set.size
        } else {
            0
        }
        onlineCountTv?.text = "$mergedOnline 台"
        entryClientsSummary?.text = "在线 $mergedOnline 台 · 黑名单 ${lastSnapshot.blockedClients.size} 台"
    }

    private fun updateToggleButton(enabled: Boolean) {
        val btn = btnToggleHotspot ?: return
        if (enabled) {
            btn.setText(R.string.net_mgr_btn_stop_hotspot)
            btn.setBackgroundResource(R.drawable.bg_step_btn_danger)
            btn.setTextColor(Color.parseColor("#FFE05A47"))
        } else {
            btn.setText(R.string.net_mgr_btn_start_hotspot)
            btn.setBackgroundResource(R.drawable.bg_step_btn_primary)
            btn.setTextColor(Color.WHITE)
        }
    }

    private fun isAliveUi(): Boolean = isAdded && view != null && activity?.isFinishing != true

    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val MENU_REFRESH = 2001
        private const val SPEED_POLL_INTERVAL_MS = 2_000L
    }
}
