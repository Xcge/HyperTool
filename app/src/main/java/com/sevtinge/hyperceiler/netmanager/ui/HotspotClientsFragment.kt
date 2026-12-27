package com.sevtinge.hyperceiler.netmanager.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.netmanager.core.NetClientQuotaManager
import com.sevtinge.hyperceiler.netmanager.core.NetHookBridge
import com.sevtinge.hyperceiler.netmanager.core.NetQosManager
import com.sevtinge.hyperceiler.netmanager.data.ClientAliasStore
import com.sevtinge.hyperceiler.netmanager.data.NetDiagRepository
import fan.appcompat.app.AlertDialog
import fan.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * 热点在线设备与黑名单管控页（二期重构）：
 * - 卡片减负：严格 2 行展示（备注名 + 彩色限速胶囊 / IP · MAC 尾段）；
 * - 点击卡片弹出操作菜单：修改备注 / 设置限速 / 踢出并拉黑；
 * - 限速弹窗提供横向快捷档位胶囊（不限速 / 500KB/s / 1MB/s / 2MB/s / 5MB/s）与上下行独立微调；
 * - 热点重启后检测到已保存限速未生效时，顶部展示轻量化「一键恢复」条。
 */
class HotspotClientsFragment : Fragment() {

    private var rootView: LinearLayout? = null
    private var tabOnline: TextView? = null
    private var tabBlocked: TextView? = null
    private var quotaCard: LinearLayout? = null
    private var quotaTitleTv: TextView? = null
    private var quotaValueTv: TextView? = null
    private var quotaBarWrap: View? = null
    private var quotaBarFill: View? = null
    private var restoreBar: LinearLayout? = null
    private var restoreText: TextView? = null
    private var btnRestore: TextView? = null
    private var hintTv: TextView? = null
    private var container: LinearLayout? = null

    private var showBlockedTab = false
    private var snapshot: NetHookBridge.HookSnapshot = NetHookBridge.HookSnapshot()
    private var qosStatus: NetQosManager.QosStatus = NetQosManager.QosStatus()
    private var neighborMap: Map<String, NetDiagRepository.NeighborEntry> = emptyMap()
    private var stationMap: Map<String, NetDiagRepository.StationEntry> = emptyMap()
    private var hotspotIface: String = ""

    private data class SpeedPreset(val label: String, val kbPerSec: Int)
    private data class QuotaPreset(val label: String, val mb: Int)

    private val speedPresets = listOf(
        SpeedPreset("不限速", 0),
        SpeedPreset("500KB/s", 500),
        SpeedPreset("1MB/s", 1024),
        SpeedPreset("2MB/s", 2048),
        SpeedPreset("5MB/s", 5120)
    )

    private val overallQuotaPresets = listOf(
        QuotaPreset("500MB", 500),
        QuotaPreset("1GB", 1024),
        QuotaPreset("2GB", 2048),
        QuotaPreset("5GB", 5120)
    )

    private val deviceQuotaPresets = listOf(
        QuotaPreset("不限", 0),
        QuotaPreset("100MB", 100),
        QuotaPreset("500MB", 500),
        QuotaPreset("1GB", 1024),
        QuotaPreset("2GB", 2048)
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_hotspot_clients, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.appCompatActionBar?.apply {
            setTitle(R.string.net_mgr_entry_clients_title)
            setDisplayHomeAsUpEnabled(true)
        }
        setupMenu()
        rootView = view.findViewById(R.id.net_clients_root)
        tabOnline = view.findViewById(R.id.net_tab_online)
        tabBlocked = view.findViewById(R.id.net_tab_blocked)
        quotaCard = view.findViewById(R.id.net_clients_quota_card)
        quotaTitleTv = view.findViewById(R.id.net_clients_quota_title)
        quotaValueTv = view.findViewById(R.id.net_clients_quota_value)
        quotaBarWrap = view.findViewById(R.id.net_clients_quota_bar_wrap)
        quotaBarFill = view.findViewById(R.id.net_clients_quota_bar_fill)
        restoreBar = view.findViewById(R.id.net_clients_restore_bar)
        restoreText = view.findViewById(R.id.net_clients_restore_text)
        btnRestore = view.findViewById(R.id.net_clients_btn_restore)
        hintTv = view.findViewById(R.id.net_clients_hint)
        container = view.findViewById(R.id.net_clients_container)
        applySafeInsets(view)

        quotaCard?.setOnClickListener { showOverallQuotaDialog() }

        tabOnline?.setOnClickListener {
            showBlockedTab = false
            updateTabStyle()
            renderList()
        }
        tabBlocked?.setOnClickListener {
            showBlockedTab = true
            updateTabStyle()
            renderList()
        }
        btnRestore?.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            restoreBar?.visibility = View.GONE
            NetQosManager.restoreSavedLimitsAsync(ctx, hotspotIface) { res ->
                if (!isAliveUi()) return@restoreSavedLimitsAsync
                qosStatus = res.status
                renderList()
                showToast(res.message)
            }
        }

        updateTabStyle()
        refreshData()
    }

    override fun onResume() {
        super.onResume()
        refreshData()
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
                            refreshData()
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

    private fun applySafeInsets(view: View) {
        val root = rootView ?: return
        val dp16 = dp(16)
        val dp12 = dp(12)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val contentInset = (activity as? AppCompatActivity)?.contentInset
            val top = maxOf(sysBars.top, contentInset?.top ?: 0) + dp12
            val bottom = maxOf(sysBars.bottom, contentInset?.bottom ?: 0) + dp16
            v.setPadding(dp16 + sysBars.left, top, dp16 + sysBars.right, bottom)
            insets
        }
        view.post { ViewCompat.requestApplyInsets(root) }
    }

    private fun refreshData() {
        val ctx = context ?: return
        NetHookBridge.querySnapshotAsync(ctx) { snap ->
            if (!isAliveUi()) return@querySnapshotAsync
            snapshot = snap
            renderList()
        }
        NetDiagRepository.collectDiagAsync { bundle ->
            if (!isAliveUi()) return@collectDiagAsync
            hotspotIface = bundle.hotspotIface
            neighborMap = bundle.neighbors
                .filter { !it.ip.contains(":") }
                .associateBy { it.mac.lowercase(Locale.ROOT) }
            stationMap = bundle.stations
                .associateBy { it.mac.lowercase(Locale.ROOT) }
            renderList()
            NetQosManager.queryStatusAsync(ctx, hotspotIface) { status ->
                if (!isAliveUi()) return@queryStatusAsync
                qosStatus = status
                renderList()
            }
        }
    }

    private fun updateTabStyle() {
        val online = tabOnline ?: return
        val blocked = tabBlocked ?: return
        if (!showBlockedTab) {
            online.setBackgroundResource(R.drawable.bg_step_btn_primary)
            online.setTextColor(Color.WHITE)
            blocked.setBackgroundResource(R.drawable.bg_step_btn_secondary)
            blocked.setTextColor(requireContext().getColor(R.color.color_on_surface))
        } else {
            blocked.setBackgroundResource(R.drawable.bg_step_btn_primary)
            blocked.setTextColor(Color.WHITE)
            online.setBackgroundResource(R.drawable.bg_step_btn_secondary)
            online.setTextColor(requireContext().getColor(R.color.color_on_surface))
        }
    }

    private fun renderList() {
        val ctx = context ?: return
        val box = container ?: return
        box.removeAllViews()

        if (!snapshot.hookActive) {
            quotaCard?.visibility = View.GONE
            restoreBar?.visibility = View.GONE
            hintTv?.text = getString(R.string.net_mgr_hook_inactive_hint)
            addEmptyCard(box, getString(R.string.net_mgr_hook_inactive_hint))
            return
        }

        renderOverallQuotaCard()

        val aliases = ClientAliasStore.getAllAliases(ctx)
        val limits = ClientAliasStore.getAllLimits(ctx)
        val devQuotas = ClientAliasStore.getAllQuotas(ctx)

        val blockedSet = snapshot.blockedClients.map { it.lowercase(Locale.ROOT) }.toSet()
        val mergedOnline = LinkedHashSet<String>()
        if (snapshot.apEnabled || stationMap.isNotEmpty()) {
            snapshot.onlineClients.forEach {
                val m = it.lowercase(Locale.ROOT)
                if (!blockedSet.contains(m)) mergedOnline.add(m)
            }
            // 1. 优先采信 Wi-Fi 驱动真实关联表（iw station dump），不惧 ARP STALE
            stationMap.keys.forEach { m ->
                if (!blockedSet.contains(m)) mergedOnline.add(m)
            }
            // 2. 兜底合并邻居表（含 STALE，剔除 FAILED / INCOMPLETE）
            if (hotspotIface.isNotEmpty()) {
                neighborMap.values.forEach { entry ->
                    val m = entry.mac.lowercase(Locale.ROOT)
                    if (entry.iface == hotspotIface &&
                        entry.state != "FAILED" &&
                        entry.state != "INCOMPLETE" &&
                        !blockedSet.contains(m)
                    ) {
                        mergedOnline.add(m)
                    }
                }
            }
        }

        val showRestore = !showBlockedTab && snapshot.apEnabled && qosStatus.needsRestore && mergedOnline.isNotEmpty()
        restoreBar?.visibility = if (showRestore) View.VISIBLE else View.GONE
        if (showRestore) {
            restoreText?.text = "已保存 ${qosStatus.savedLimitCount} 台设备限速"
        }

        val limitActiveCount = limits.count { it.value.isActive }
        val quotaActiveCount = devQuotas.count { it.value.isActive }
        val hintParts = mutableListOf("在线 ${mergedOnline.size} 台")
        if (limitActiveCount > 0) hintParts.add("限速 $limitActiveCount 台")
        if (quotaActiveCount > 0) hintParts.add("单设备配额 $quotaActiveCount 台")
        hintParts.add("黑名单 ${snapshot.blockedClients.size} 台")
        hintTv?.text = hintParts.joinToString(" · ")

        if (!showBlockedTab) {
            if (mergedOnline.isEmpty()) {
                addEmptyCard(box, getString(R.string.net_mgr_clients_empty_online))
                return
            }
            for (mac in mergedOnline) {
                val normMac = ClientAliasStore.normalizeMac(mac)
                val alias = aliases[normMac].orEmpty()
                val rule = limits[normMac] ?: ClientAliasStore.RateLimitRule()
                val qRule = devQuotas[normMac] ?: ClientAliasStore.DeviceQuotaRule()
                val neigh = neighborMap[normMac]
                val station = stationMap[normMac]
                val ip = neigh?.ip.orEmpty()
                val primaryTitle = when {
                    alias.isNotEmpty() -> alias
                    ip.isNotEmpty() -> ip
                    else -> normMac.uppercase(Locale.ROOT)
                }
                val macTail = ClientAliasStore.shortMacSuffix(normMac)
                val stationBytes = station?.totalBytes ?: 0L
                val devUsedBytes = if (qRule.isActive) {
                    NetClientQuotaManager.computeDeviceUsedBytes(qRule, stationBytes)
                } else {
                    stationBytes
                }
                val secondaryParts = mutableListOf<String>()
                if (ip.isNotEmpty()) {
                    secondaryParts.add("$ip · $macTail")
                } else {
                    secondaryParts.add(normMac.uppercase(Locale.ROOT))
                }
                if (station != null) {
                    secondaryParts.add("已用 ${NetHookBridge.formatQuotaSize(devUsedBytes)}")
                }
                val secondaryLine = secondaryParts.joinToString(" · ")
                val limitBadge = ClientAliasStore.formatCapsuleText(rule)
                val (quotaBadge, quotaExceeded) = if (qRule.isActive) {
                    val exceeded = devUsedBytes >= qRule.limitBytes
                    val label = if (exceeded) {
                        "超额 ${NetHookBridge.formatQuotaLimitLabel(qRule.limitMb)}"
                    } else {
                        "限额 ${NetHookBridge.formatQuotaLimitLabel(qRule.limitMb)}"
                    }
                    label to exceeded
                } else {
                    "" to false
                }
                addOnlineClientCard(
                    parent = box,
                    title = primaryTitle,
                    subtitle = secondaryLine,
                    limitBadge = limitBadge,
                    quotaBadge = quotaBadge,
                    quotaExceeded = quotaExceeded
                ) {
                    showOnlineDeviceActions(normMac, primaryTitle, ip, alias, rule, qRule, stationBytes)
                }
            }
        } else {
            if (snapshot.blockedClients.isEmpty()) {
                addEmptyCard(box, getString(R.string.net_mgr_clients_empty_blocked))
                return
            }
            for (mac in snapshot.blockedClients) {
                val normMac = ClientAliasStore.normalizeMac(mac)
                val alias = aliases[normMac].orEmpty()
                val title = alias.ifBlank { normMac.uppercase(Locale.ROOT) }
                val sub = if (alias.isNotBlank()) normMac.uppercase(Locale.ROOT) else "已禁止连接热点"
                addBlockedClientCard(
                    parent = box,
                    title = title,
                    subtitle = sub,
                    onEditAlias = { showAliasDialog(normMac, alias) },
                    onUnblock = { unblockMac(normMac) }
                )
            }
        }
    }

    private fun renderOverallQuotaCard() {
        val card = quotaCard ?: return
        if (showBlockedTab) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        val enabled = NetHookBridge.isQuotaEnabled()
        val limitMb = NetHookBridge.getQuotaLimitMb()
        val limitBytes = limitMb.toLong() * 1024L * 1024L
        if (!enabled) {
            quotaTitleTv?.text = "热点整体流量配额"
            quotaTitleTv?.setTextColor(requireContext().getColor(R.color.color_on_surface))
            quotaValueTv?.text = "未开启 ›"
            quotaValueTv?.setTextColor(requireContext().getColor(R.color.color_on_surface_tertiary))
            quotaBarWrap?.visibility = View.GONE
            return
        }

        val usedBytes = snapshot.quotaUsedBytes.coerceAtLeast(0L)
        val ratio = (usedBytes.toDouble() / limitBytes.coerceAtLeast(1L).toDouble()).toFloat().coerceIn(0f, 1f)
        val exceeded = snapshot.quotaExceeded || usedBytes >= limitBytes
        val actionTag = if (NetHookBridge.getQuotaAction() == NetHookBridge.QUOTA_ACTION_AUTO_STOP) "超额关热点" else "仅提示"

        quotaTitleTv?.text = if (exceeded) "热点整体流量配额 · 已达上限" else "热点整体流量配额 · $actionTag"
        quotaTitleTv?.setTextColor(
            if (exceeded) Color.parseColor("#FFE05A47")
            else requireContext().getColor(R.color.color_on_surface)
        )
        quotaValueTv?.text = "${NetHookBridge.formatQuotaSize(usedBytes)} / ${NetHookBridge.formatQuotaLimitLabel(limitMb)} ›"
        quotaValueTv?.setTextColor(
            if (exceeded) Color.parseColor("#FFE05A47")
            else requireContext().getColor(R.color.textview_blue)
        )

        val wrap = quotaBarWrap ?: return
        val fill = quotaBarFill ?: return
        wrap.visibility = View.VISIBLE
        val barColor = when {
            exceeded -> Color.parseColor("#FFE05A47")
            ratio >= 0.9f -> Color.parseColor("#FFE69A28")
            else -> Color.parseColor("#FF2E7CF6")
        }
        fill.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 3f * resources.displayMetrics.density
            setColor(barColor)
        }
        wrap.post {
            if (!isAliveUi()) return@post
            val totalW = wrap.width
            if (totalW > 0) {
                val targetW = if (usedBytes > 0L) maxOf((totalW * ratio).toInt(), dp(4)) else 0
                val lp = fill.layoutParams
                if (lp.width != targetW) {
                    lp.width = targetW
                    fill.layoutParams = lp
                }
            }
        }
    }

    private fun showOverallQuotaDialog() {
        val ctx = context ?: return
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }

        val swRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val swEnable = Switch(ctx).apply { isChecked = NetHookBridge.isQuotaEnabled() }
        swRow.addView(
            TextView(ctx).apply {
                text = "启用整体单次流量配额"
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ctx.getColor(R.color.color_on_surface))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        swRow.addView(swEnable)
        content.addView(swRow)

        val presetScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val presetRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        presetScroll.addView(presetRow)
        content.addView(presetScroll)

        val limitEdit = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "如 500、1024、2048"
            setText(NetHookBridge.getQuotaLimitMb().toString())
        }

        val presetViews = mutableListOf<Pair<QuotaPreset, TextView>>()
        fun highlight(selectedMb: Int?) {
            for ((p, tv) in presetViews) {
                val active = selectedMb != null && p.mb == selectedMb
                if (active) {
                    tv.setBackgroundResource(R.drawable.bg_step_btn_primary)
                    tv.setTextColor(Color.WHITE)
                } else {
                    tv.setBackgroundResource(R.drawable.bg_step_capsule)
                    tv.setTextColor(ctx.getColor(R.color.color_on_surface))
                }
            }
        }
        for (p in overallQuotaPresets) {
            val chip = TextView(ctx).apply {
                text = p.label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    swEnable.isChecked = true
                    limitEdit.setText(p.mb.toString())
                    highlight(p.mb)
                }
            }
            presetViews.add(p to chip)
            presetRow.addView(chip)
        }
        highlight(NetHookBridge.getQuotaLimitMb())

        content.addView(buildLabeledInputRow("配额上限 (MB)", limitEdit))

        val cbAutoStop = CheckBox(ctx).apply {
            text = "超额后自动关闭热点"
            isChecked = NetHookBridge.getQuotaAction() == NetHookBridge.QUOTA_ACTION_AUTO_STOP
            setTextColor(ctx.getColor(R.color.color_on_surface))
        }
        content.addView(cbAutoStop)

        AlertDialog.Builder(ctx)
            .setTitle("热点整体流量配额")
            .setView(content)
            .setPositiveButton("保存") { _, _ ->
                val enable = swEnable.isChecked
                val mb = limitEdit.text?.toString()?.trim()?.toIntOrNull()
                if (enable && (mb == null || mb !in 1..1048576)) {
                    showToast("请输入 1 ~ 1048576 之间的整数（MB）")
                    return@setPositiveButton
                }
                NetHookBridge.setQuotaEnabled(enable)
                if (mb != null && mb in 1..1048576) {
                    NetHookBridge.setQuotaLimitMb(mb)
                }
                NetHookBridge.setQuotaAction(
                    if (cbAutoStop.isChecked) NetHookBridge.QUOTA_ACTION_AUTO_STOP
                    else NetHookBridge.QUOTA_ACTION_NOTIFY
                )
                refreshData()
                showToast(if (enable) "已保存整体配额" else "已关闭整体配额")
            }
            .setNeutralButton("重置计数") { _, _ ->
                NetHookBridge.resetQuotaAsync(ctx) { resp ->
                    if (!isAliveUi()) return@resetQuotaAsync
                    snapshot = resp.snapshot
                    renderList()
                    showToast(resp.message.ifBlank { "已重置本次流量计数" })
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showOnlineDeviceActions(
        mac: String,
        displayName: String,
        ip: String,
        currentAlias: String,
        currentRule: ClientAliasStore.RateLimitRule,
        currentQuota: ClientAliasStore.DeviceQuotaRule,
        stationTotalBytes: Long
    ) {
        val ctx = context ?: return
        val limitAction = if (currentRule.isActive) {
            "调整限速（${ClientAliasStore.formatCapsuleText(currentRule)}）"
        } else {
            "设置限速"
        }
        val quotaAction = if (currentQuota.isActive) {
            "调整流量配额（${NetHookBridge.formatQuotaLimitLabel(currentQuota.limitMb)}）"
        } else {
            "设置流量配额"
        }
        val items = arrayOf("修改备注", limitAction, quotaAction, "踢出并拉黑")
        AlertDialog.Builder(ctx)
            .setTitle(displayName)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showAliasDialog(mac, currentAlias)
                    1 -> showRateLimitDialog(mac, displayName, ip, currentRule)
                    2 -> showDeviceQuotaDialog(mac, displayName, ip, currentQuota, stationTotalBytes)
                    3 -> confirmAndBlock(mac, displayName)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showDeviceQuotaDialog(
        mac: String,
        displayName: String,
        ip: String,
        currentQuota: ClientAliasStore.DeviceQuotaRule,
        stationTotalBytes: Long
    ) {
        val ctx = context ?: return
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(6))
        }

        val usedBytes = if (currentQuota.isActive) {
            NetClientQuotaManager.computeDeviceUsedBytes(currentQuota, stationTotalBytes)
        } else {
            stationTotalBytes
        }
        content.addView(
            TextView(ctx).apply {
                text = buildString {
                    append(if (ip.isNotEmpty()) "$displayName · $ip" else displayName)
                    if (stationTotalBytes > 0L) {
                        append("\n当前已用：").append(NetHookBridge.formatQuotaSize(usedBytes))
                    }
                }
                textSize = 12f
                setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
                setPadding(0, 0, 0, dp(10))
            }
        )

        val presetScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val presetRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        presetScroll.addView(presetRow)
        content.addView(presetScroll)

        val limitEdit = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "留空或 0 表示不限额"
            if (currentQuota.isActive) {
                setText(currentQuota.limitMb.toString())
            }
        }

        val presetViews = mutableListOf<Pair<QuotaPreset, TextView>>()
        fun highlight(selectedMb: Int?) {
            for ((p, tv) in presetViews) {
                val active = selectedMb != null && p.mb == selectedMb
                if (active) {
                    tv.setBackgroundResource(R.drawable.bg_step_btn_primary)
                    tv.setTextColor(Color.WHITE)
                } else {
                    tv.setBackgroundResource(R.drawable.bg_step_capsule)
                    tv.setTextColor(ctx.getColor(R.color.color_on_surface))
                }
            }
        }
        for (p in deviceQuotaPresets) {
            val chip = TextView(ctx).apply {
                text = p.label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    if (p.mb == 0) {
                        limitEdit.setText("")
                    } else {
                        limitEdit.setText(p.mb.toString())
                    }
                    highlight(p.mb)
                }
            }
            presetViews.add(p to chip)
            presetRow.addView(chip)
        }
        highlight(if (currentQuota.isActive) currentQuota.limitMb else 0)

        content.addView(buildLabeledInputRow("配额上限 (MB)", limitEdit))

        val cbBlockOnExceed = CheckBox(ctx).apply {
            text = "超额后自动断网"
            isChecked = if (currentQuota.isActive) currentQuota.blockOnExceed else true
            setTextColor(ctx.getColor(R.color.color_on_surface))
        }
        content.addView(cbBlockOnExceed)

        val builder = AlertDialog.Builder(ctx)
            .setTitle("单设备流量配额")
            .setView(content)
            .setPositiveButton("应用") { _, _ ->
                val mb = limitEdit.text?.toString()?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                val newRule = if (mb <= 0) {
                    ClientAliasStore.DeviceQuotaRule(enabled = false)
                } else {
                    // 首次为该设备启用配额时，以当前已累计字节为基线重新起算
                    val base = if (currentQuota.isActive) currentQuota.baseBytes else stationTotalBytes
                    ClientAliasStore.DeviceQuotaRule(
                        limitMb = mb,
                        blockOnExceed = cbBlockOnExceed.isChecked,
                        enabled = true,
                        baseBytes = base
                    )
                }
                ClientAliasStore.setQuota(ctx, mac, newRule)
                renderList()
                NetClientQuotaManager.syncDeviceQuotasAsync(
                    ctx,
                    hotspotIface,
                    neighborMap,
                    stationMap
                ) { res ->
                    if (!isAliveUi()) return@syncDeviceQuotasAsync
                    if (!res.ok && newRule.isActive && newRule.blockOnExceed) {
                        ClientAliasStore.setQuota(ctx, mac, newRule.copy(blockOnExceed = false))
                    }
                    renderList()
                    showToast(res.message)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)

        if (currentQuota.isActive) {
            builder.setNeutralButton("重置计数") { _, _ ->
                val resetRule = currentQuota.copy(baseBytes = stationTotalBytes)
                ClientAliasStore.setQuota(ctx, mac, resetRule)
                renderList()
                NetClientQuotaManager.syncDeviceQuotasAsync(
                    ctx,
                    hotspotIface,
                    neighborMap,
                    stationMap
                ) { res ->
                    if (!isAliveUi()) return@syncDeviceQuotasAsync
                    renderList()
                    showToast("已重置该设备流量计数")
                }
            }
        }
        builder.show()
    }

    private fun showAliasDialog(mac: String, currentAlias: String) {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            hint = "如 MacBook、车机（留空清除）"
            setText(currentAlias)
            setSelection(text.length)
            isSingleLine = true
        }
        val container = FrameLayout(ctx).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        AlertDialog.Builder(ctx)
            .setTitle("设备备注")
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                ClientAliasStore.setAlias(ctx, mac, input.text?.toString().orEmpty())
                renderList()
                showToast("备注已更新")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showRateLimitDialog(
        mac: String,
        displayName: String,
        ip: String,
        currentRule: ClientAliasStore.RateLimitRule
    ) {
        val ctx = context ?: return
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }

        val subHeader = TextView(ctx).apply {
            text = if (ip.isNotEmpty()) "$displayName · $ip" else displayName
            textSize = 12f
            setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            setPadding(0, 0, 0, dp(10))
        }
        content.addView(subHeader)

        // 横向快捷档位胶囊行
        val presetScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        val presetRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        presetScroll.addView(presetRow)
        content.addView(presetScroll)

        // 下行 / 上行独立微调输入框
        val downEdit = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "不限速"
            if (currentRule.isActive && currentRule.downKbps > 0) {
                setText(currentRule.downKbps.toString())
            }
        }
        val upEdit = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "不限速"
            if (currentRule.isActive && currentRule.upKbps > 0) {
                setText(currentRule.upKbps.toString())
            }
        }

        val presetViews = mutableListOf<Pair<SpeedPreset, TextView>>()
        fun updatePresetHighlight(selectedKb: Int?) {
            for ((preset, tv) in presetViews) {
                val active = selectedKb != null && preset.kbPerSec == selectedKb
                if (active) {
                    tv.setBackgroundResource(R.drawable.bg_step_btn_primary)
                    tv.setTextColor(Color.WHITE)
                } else {
                    tv.setBackgroundResource(R.drawable.bg_step_capsule)
                    tv.setTextColor(ctx.getColor(R.color.color_on_surface))
                }
            }
        }

        for (preset in speedPresets) {
            val chip = TextView(ctx).apply {
                text = preset.label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    if (preset.kbPerSec == 0) {
                        downEdit.setText("")
                        upEdit.setText("")
                    } else {
                        downEdit.setText(preset.kbPerSec.toString())
                        // 快捷档位同步给一个合理的上行建议值（下行的一半，最低 256KB/s），用户可自由微调或清空
                        val upVal = (preset.kbPerSec / 2).coerceAtLeast(256)
                        upEdit.setText(upVal.toString())
                    }
                    updatePresetHighlight(preset.kbPerSec)
                }
            }
            presetViews.add(preset to chip)
            presetRow.addView(chip)
        }

        val initialMatch = if (!currentRule.isActive) 0 else currentRule.downKbps
        updatePresetHighlight(initialMatch)

        content.addView(buildLabeledInputRow("下行上限 (KB/s)", downEdit))
        content.addView(buildLabeledInputRow("上行上限 (KB/s)", upEdit))

        AlertDialog.Builder(ctx)
            .setTitle("设备限速")
            .setView(content)
            .setPositiveButton("应用") { _, _ ->
                val down = downEdit.text?.toString()?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                val up = upEdit.text?.toString()?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                val newRule = ClientAliasStore.RateLimitRule(
                    downKbps = down,
                    upKbps = up,
                    enabled = down > 0 || up > 0
                )
                // 乐观更新本地存储并立即刷新列表
                ClientAliasStore.setLimit(ctx, mac, newRule)
                renderList()
                NetQosManager.applySingleDeviceLimitAsync(ctx, mac, newRule, hotspotIface) { res ->
                    if (!isAliveUi()) return@applySingleDeviceLimitAsync
                    qosStatus = res.status
                    if (!res.ok) {
                        // 失败回滚原规则
                        ClientAliasStore.setLimit(ctx, mac, currentRule)
                    }
                    renderList()
                    showToast(res.message)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun buildLabeledInputRow(label: String, edit: EditText): LinearLayout {
        val ctx = requireContext()
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            addView(
                TextView(ctx).apply {
                    text = label
                    textSize = 13f
                    setTextColor(ctx.getColor(R.color.color_on_surface))
                    layoutParams = LinearLayout.LayoutParams(dp(116), ViewGroup.LayoutParams.WRAP_CONTENT)
                }
            )
            addView(
                edit.apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            )
        }
    }

    private fun confirmAndBlock(mac: String, displayName: String) {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle("踢出并拉黑")
            .setMessage("确认将「$displayName」移出热点并加入黑名单？")
            .setPositiveButton(android.R.string.ok) { _, _ ->
                NetHookBridge.blockClientAsync(ctx, mac) { resp ->
                    if (!isAliveUi()) return@blockClientAsync
                    snapshot = resp.snapshot
                    renderList()
                    showToast(resp.message.ifBlank { if (resp.ok) "已拉黑" else "操作失败" })
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun unblockMac(mac: String) {
        val ctx = context ?: return
        NetHookBridge.unblockClientAsync(ctx, mac) { resp ->
            if (!isAliveUi()) return@unblockClientAsync
            snapshot = resp.snapshot
            renderList()
            showToast(resp.message.ifBlank { if (resp.ok) "已解除拉黑" else "操作失败" })
        }
    }

    private fun addOnlineClientCard(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        limitBadge: String,
        quotaBadge: String = "",
        quotaExceeded: Boolean = false,
        onClick: () -> Unit
    ) {
        val ctx = requireContext()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_step_card)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            setOnClickListener { onClick() }
        }

        val infoCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(ctx).apply {
            text = title
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(null, Typeface.BOLD)
            setTextColor(ctx.getColor(R.color.color_on_surface))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(titleTv)

        if (limitBadge.isNotEmpty()) {
            val badgeTv = TextView(ctx).apply {
                text = limitBadge
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ctx.getColor(R.color.textview_blue))
                setBackgroundResource(R.drawable.bg_step_capsule)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6) }
            }
            topRow.addView(badgeTv)
        }

        if (quotaBadge.isNotEmpty()) {
            val qTv = TextView(ctx).apply {
                text = quotaBadge
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(
                    if (quotaExceeded) Color.parseColor("#FFE05A47")
                    else Color.parseColor("#FFE69A28")
                )
                setBackgroundResource(R.drawable.bg_step_capsule)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6) }
            }
            topRow.addView(qTv)
        }

        val subTv = TextView(ctx).apply {
            text = subtitle
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            setPadding(0, dp(3), 0, 0)
        }

        infoCol.addView(topRow)
        infoCol.addView(subTv)

        val arrowTv = TextView(ctx).apply {
            text = "›"
            textSize = 22f
            setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            setPadding(dp(10), 0, 0, 0)
        }

        card.addView(infoCol)
        card.addView(arrowTv)
        parent.addView(card)
    }

    private fun addBlockedClientCard(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        onEditAlias: () -> Unit,
        onUnblock: () -> Unit
    ) {
        val ctx = requireContext()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_step_card)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val infoCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onEditAlias() }
        }
        val titleTv = TextView(ctx).apply {
            text = title
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(null, Typeface.BOLD)
            setTextColor(ctx.getColor(R.color.color_on_surface))
        }
        val subTv = TextView(ctx).apply {
            text = subtitle
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            setPadding(0, dp(3), 0, 0)
        }
        infoCol.addView(titleTv)
        infoCol.addView(subTv)

        val actionBtn = TextView(ctx).apply {
            text = getString(R.string.net_mgr_clients_unblock)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_step_btn_secondary)
            setTextColor(ctx.getColor(R.color.textview_blue))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { onUnblock() }
        }

        card.addView(infoCol)
        card.addView(actionBtn)
        parent.addView(card)
    }

    private fun addEmptyCard(parent: LinearLayout, msg: String) {
        val ctx = requireContext()
        val tv = TextView(ctx).apply {
            text = msg
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            setBackgroundResource(R.drawable.bg_step_card)
            setPadding(dp(16), dp(28), dp(16), dp(28))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        parent.addView(tv)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun isAliveUi(): Boolean = isAdded && view != null && activity?.isFinishing != true
    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val MENU_REFRESH = 2002
    }
}
