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
import android.widget.CheckBox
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
import com.sevtinge.hyperceiler.netmanager.core.NetIsolationManager
import com.sevtinge.hyperceiler.netmanager.core.NetOptManager
import com.sevtinge.hyperceiler.netmanager.data.NetDiagRepository
import fan.appcompat.app.AlertDialog
import fan.appcompat.app.AppCompatActivity

/**
 * 网络管理首页：
 * - 顶部状态卡：热点启停、SSID、极简生效状态胶囊、网关 / 在线 / 实时速率；
 * - 5 个功能入口：热点配置、在线设备与管控、局域网安全、网口性能优化、网卡与端口诊断；
 * - 菜单内置「重置规则」安全兜底阀。
 */
class NetworkManagerHomeFragment : Fragment() {

    private var scrollView: NestedScrollView? = null
    private var hookBanner: LinearLayout? = null
    private var hookBannerText: TextView? = null
    private var optCapsule: TextView? = null
    private var hotspotCapsule: TextView? = null
    private var activeRulesCapsule: TextView? = null
    private var ssidTv: TextView? = null
    private var ifaceIpTv: TextView? = null
    private var onlineCountTv: TextView? = null
    private var speedTv: TextView? = null
    private var btnToggleHotspot: TextView? = null

    private var entryHotspotCfg: View? = null
    private var entryClients: View? = null
    private var entrySecurity: View? = null
    private var entryNetOpt: View? = null
    private var entryDiag: View? = null
    private var entryHotspotCfgSummary: TextView? = null
    private var entryClientsSummary: TextView? = null
    private var entrySecuritySummary: TextView? = null
    private var entryNetOptSummary: TextView? = null

    private var lastSnapshot: NetHookBridge.HookSnapshot = NetHookBridge.HookSnapshot()
    private var lastSecurityStatus: NetIsolationManager.SecurityStatus = NetIsolationManager.SecurityStatus()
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
                    menu.add(Menu.NONE, MENU_RESET_RULES, Menu.NONE, R.string.net_mgr_reset_rules)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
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
                        MENU_RESET_RULES -> {
                            showResetRulesDialog()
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
        activeRulesCapsule = view.findViewById(R.id.net_active_rules_capsule)
        ssidTv = view.findViewById(R.id.net_hotspot_ssid)
        ifaceIpTv = view.findViewById(R.id.net_hotspot_iface_ip)
        onlineCountTv = view.findViewById(R.id.net_online_count)
        speedTv = view.findViewById(R.id.net_realtime_speed)
        btnToggleHotspot = view.findViewById(R.id.net_btn_toggle_hotspot)

        entryHotspotCfg = view.findViewById(R.id.net_entry_hotspot_cfg)
        entryClients = view.findViewById(R.id.net_entry_clients)
        entrySecurity = view.findViewById(R.id.net_entry_security)
        entryNetOpt = view.findViewById(R.id.net_entry_net_opt)
        entryDiag = view.findViewById(R.id.net_entry_diag)
        entryHotspotCfgSummary = view.findViewById(R.id.net_entry_hotspot_cfg_summary)
        entryClientsSummary = view.findViewById(R.id.net_entry_clients_summary)
        entrySecuritySummary = view.findViewById(R.id.net_entry_security_summary)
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
                refreshSecurity()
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

        entrySecurity?.setOnClickListener {
            SubSettingLauncher(requireContext())
                .setDestination(NetSecurityRulesFragment::class.java.name)
                .setTitleRes(R.string.net_mgr_entry_security_title)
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
        refreshSecurity()
        NetOptManager.queryStatusAsync { status ->
            if (!isAliveUi()) return@queryStatusAsync
            if (status.running) {
                optCapsule?.visibility = View.VISIBLE
                optCapsule?.text = "网口优化中"
                entryNetOptSummary?.text = "运行中 · ${status.usbInterfaces.size} 个外置网口"
            } else {
                optCapsule?.visibility = View.GONE
                entryNetOptSummary?.text = getString(R.string.net_mgr_entry_net_opt_summary)
            }
        }
    }

    private fun refreshSecurity() {
        val ctx = context ?: return
        NetIsolationManager.queryStatusAsync(ctx) { sec ->
            if (!isAliveUi()) return@queryStatusAsync
            lastSecurityStatus = sec
            renderSecuritySummary()
            updateOnlineCountUi()
        }
    }

    private fun refreshDiag() {
        NetDiagRepository.collectDiagAsync { bundle ->
            if (!isAliveUi()) return@collectDiagAsync
            currentHotspotIface = bundle.hotspotIface.ifBlank { null }
            ifaceIpTv?.text = when {
                bundle.hotspotGatewayIp.isNotEmpty() -> bundle.hotspotGatewayIp
                bundle.hotspotIface.isNotEmpty() -> bundle.hotspotIface
                else -> "未活跃"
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
            ssidTv?.text = "未激活"
            onlineCountTv?.text = "0 台"
            updateToggleButton(enabled = false)
            return
        }

        hookBanner?.visibility = View.GONE
        val shownEnabled = optimisticApEnabled ?: snap.apEnabled
        renderHotspotState(enabled = shownEnabled)
        ssidTv?.text = snap.softApConfig.ssid.ifBlank { "未命名热点" }
        updateOnlineCountUi()
        renderHotspotCfgSummary()
        renderSecuritySummary()
    }

    private fun renderHotspotCfgSummary() {
        val parts = mutableListOf<String>()
        if (NetHookBridge.isBootHotspotEnabled()) {
            val modeText = if (NetHookBridge.getBootHotspotMode() == "immediate") "开机即开" else "解锁后开"
            parts.add("自启：$modeText")
        }
        if (NetHookBridge.isStaticSubnetEnabled()) {
            val gw = NetHookBridge.getStaticSubnetCidr().substringBefore("/")
            parts.add("固定 $gw")
        }
        entryHotspotCfgSummary?.text = if (parts.isEmpty()) {
            getString(R.string.net_mgr_entry_hotspot_cfg_summary)
        } else {
            parts.joinToString(" · ")
        }
    }

    private fun renderSecuritySummary() {
        val sec = lastSecurityStatus
        val secParts = mutableListOf<String>()
        if (sec.apIsolationActive) secParts.add("隔离已开")
        if (sec.portGuardActive) secParts.add("防护 ${sec.guardPorts.size} 端口")
        entrySecuritySummary?.text = if (secParts.isEmpty()) {
            getString(R.string.net_mgr_entry_security_summary)
        } else {
            secParts.joinToString(" · ")
        }

        val capsuleParts = mutableListOf<String>()
        if (sec.activeQosCount > 0) capsuleParts.add("限速 ${sec.activeQosCount} 台")
        if (sec.apIsolationActive) capsuleParts.add("隔离已开")
        if (sec.portGuardActive) capsuleParts.add("端口防护")
        if (NetHookBridge.isStaticSubnetEnabled()) capsuleParts.add("固定网段")

        if (capsuleParts.isEmpty()) {
            activeRulesCapsule?.visibility = View.GONE
        } else {
            activeRulesCapsule?.visibility = View.VISIBLE
            activeRulesCapsule?.text = capsuleParts.joinToString(" · ")
        }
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
        val parts = mutableListOf("在线 $mergedOnline 台")
        if (lastSecurityStatus.activeQosCount > 0) {
            parts.add("限速 ${lastSecurityStatus.activeQosCount} 台")
        }
        if (lastSnapshot.blockedClients.isNotEmpty()) {
            parts.add("黑名单 ${lastSnapshot.blockedClients.size} 台")
        }
        entryClientsSummary?.text = parts.joinToString(" · ")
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

    private fun showResetRulesDialog() {
        val ctx = context ?: return
        val dp16 = (16 * resources.displayMetrics.density).toInt()
        val dp8 = (8 * resources.displayMetrics.density).toInt()
        val cbStopOpt = CheckBox(ctx).apply {
            text = "同步停用网口性能优化"
            isChecked = false
            setTextColor(ctx.getColor(R.color.color_on_surface))
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp16, dp8, dp16, dp8)
            addView(cbStopOpt)
        }
        AlertDialog.Builder(ctx)
            .setTitle("重置 HyperTool 网络规则")
            .setMessage("仅清除限速与局域网隔离规则，不影响系统默认网络与代理配置。")
            .setView(box)
            .setPositiveButton("确认清理") { _, _ ->
                NetIsolationManager.clearAllHyperToolRulesAsync(ctx, cbStopOpt.isChecked) { res ->
                    if (!isAliveUi()) return@clearAllHyperToolRulesAsync
                    lastSecurityStatus = res.status
                    renderSecuritySummary()
                    refreshAll()
                    showToast(res.message)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun isAliveUi(): Boolean = isAdded && view != null && activity?.isFinishing != true

    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val MENU_REFRESH = 2001
        private const val MENU_RESET_RULES = 2003
        private const val SPEED_POLL_INTERVAL_MS = 2_000L
    }
}
