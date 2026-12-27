package com.sevtinge.hyperceiler.netmanager.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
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
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.netmanager.core.NetHookBridge
import com.sevtinge.hyperceiler.netmanager.data.NetDiagRepository
import fan.appcompat.app.AlertDialog
import fan.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * 热点在线设备与黑名单管控页：
 * - 在线设备 Tab：将 SoftApCallback 返回的在线 MAC 与本地只读 ip neigh 映射关联，补齐 IPv4 与状态，支持一键踢出并拉黑；
 * - 黑名单 Tab：展示 SoftApConfiguration.blockedClientList，支持一键解除拉黑。
 */
class HotspotClientsFragment : Fragment() {

    private var rootView: LinearLayout? = null
    private var tabOnline: TextView? = null
    private var tabBlocked: TextView? = null
    private var hintTv: TextView? = null
    private var container: LinearLayout? = null

    private var showBlockedTab = false
    private var snapshot: NetHookBridge.HookSnapshot = NetHookBridge.HookSnapshot()
    private var neighborMap: Map<String, NetDiagRepository.NeighborEntry> = emptyMap()
    private var hotspotIface: String = ""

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
        hintTv = view.findViewById(R.id.net_clients_hint)
        container = view.findViewById(R.id.net_clients_container)
        applySafeInsets(view)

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

        updateTabStyle()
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
            renderList()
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
        val box = container ?: return
        box.removeAllViews()

        if (!snapshot.hookActive) {
            hintTv?.text = getString(R.string.net_mgr_hook_inactive_hint)
            addEmptyCard(box, getString(R.string.net_mgr_hook_inactive_hint))
            return
        }

        val blockedSet = snapshot.blockedClients.map { it.lowercase(Locale.ROOT) }.toSet()
        val mergedOnline = LinkedHashSet<String>()
        if (snapshot.apEnabled) {
            snapshot.onlineClients.forEach { mergedOnline.add(it.lowercase(Locale.ROOT)) }
            if (hotspotIface.isNotEmpty()) {
                neighborMap.values.forEach { entry ->
                    if (entry.iface == hotspotIface &&
                        (entry.state == "REACHABLE" || entry.state == "DELAY" || entry.state == "PROBE") &&
                        !blockedSet.contains(entry.mac.lowercase(Locale.ROOT))
                    ) {
                        mergedOnline.add(entry.mac.lowercase(Locale.ROOT))
                    }
                }
            }
        }

        hintTv?.text = "在线 ${mergedOnline.size} 台 · 黑名单 ${snapshot.blockedClients.size} 台（SoftApCallback + ip neigh）"

        if (!showBlockedTab) {
            if (mergedOnline.isEmpty()) {
                addEmptyCard(box, getString(R.string.net_mgr_clients_empty_online))
                return
            }
            for (mac in mergedOnline) {
                val neigh = neighborMap[mac.lowercase(Locale.ROOT)]
                val title = neigh?.ip?.takeIf { it.isNotBlank() } ?: mac.uppercase(Locale.ROOT)
                val subtitle = buildString {
                    append("MAC: ").append(mac.uppercase(Locale.ROOT))
                    if (neigh != null) {
                        append("\n接口: ").append(neigh.iface).append(" · 状态: ").append(neigh.state)
                    }
                }
                addClientCard(
                    parent = box,
                    title = title,
                    subtitle = subtitle,
                    actionText = getString(R.string.net_mgr_clients_kick_block),
                    isDanger = true
                ) {
                    confirmAndBlock(mac)
                }
            }
        } else {
            if (snapshot.blockedClients.isEmpty()) {
                addEmptyCard(box, getString(R.string.net_mgr_clients_empty_blocked))
                return
            }
            for (mac in snapshot.blockedClients) {
                addClientCard(
                    parent = box,
                    title = mac.uppercase(Locale.ROOT),
                    subtitle = "已禁止连接本机热点",
                    actionText = getString(R.string.net_mgr_clients_unblock),
                    isDanger = false
                ) {
                    unblockMac(mac)
                }
            }
        }
    }

    private fun confirmAndBlock(mac: String) {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle("踢出并拉黑设备")
            .setMessage("确认将 $mac 踢出热点并加入黑名单？加入后该设备将无法重新连接。")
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

    private fun addClientCard(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        actionText: String,
        isDanger: Boolean,
        onAction: () -> Unit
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
        }
        val titleTv = TextView(ctx).apply {
            text = title
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ctx.getColor(R.color.color_on_surface))
        }
        val subTv = TextView(ctx).apply {
            text = subtitle
            textSize = 12f
            setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            setPadding(0, dp(3), 0, 0)
        }
        infoCol.addView(titleTv)
        infoCol.addView(subTv)

        val actionBtn = TextView(ctx).apply {
            text = actionText
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(if (isDanger) R.drawable.bg_step_btn_danger else R.drawable.bg_step_btn_secondary)
            setTextColor(if (isDanger) Color.parseColor("#FFE05A47") else ctx.getColor(R.color.textview_blue))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { onAction() }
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
