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
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.netmanager.data.NetDiagRepository
import fan.appcompat.app.AppCompatActivity

/**
 * 网卡接口与本机监听端口只读诊断页（零网络权限）。
 */
class NetDiagFragment : Fragment() {

    private var rootView: LinearLayout? = null
    private var tabIfaces: TextView? = null
    private var tabPorts: TextView? = null
    private var summaryTv: TextView? = null
    private var container: LinearLayout? = null

    private var showPortsTab = false
    private var diagBundle: NetDiagRepository.DiagBundle? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_net_diag, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.appCompatActionBar?.apply {
            setTitle(R.string.net_mgr_diag_title)
            setDisplayHomeAsUpEnabled(true)
        }
        setupMenu()
        rootView = view.findViewById(R.id.net_diag_root)
        tabIfaces = view.findViewById(R.id.net_diag_tab_ifaces)
        tabPorts = view.findViewById(R.id.net_diag_tab_ports)
        summaryTv = view.findViewById(R.id.net_diag_summary)
        container = view.findViewById(R.id.net_diag_container)

        applySafeInsets(view)

        tabIfaces?.setOnClickListener {
            showPortsTab = false
            updateTabStyle()
            renderContent()
        }
        tabPorts?.setOnClickListener {
            showPortsTab = true
            updateTabStyle()
            renderContent()
        }

        updateTabStyle()
        refreshDiag()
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
                            refreshDiag()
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

    private fun refreshDiag() {
        summaryTv?.text = "正在本地只读采集网卡与端口信息…"
        NetDiagRepository.collectDiagAsync { bundle ->
            if (!isAliveUi()) return@collectDiagAsync
            diagBundle = bundle
            summaryTv?.text = "网卡 ${bundle.interfaces.size} 个 · 邻居 ${bundle.neighbors.size} 条 · 监听端口 ${bundle.ports.size} 个"
            renderContent()
        }
    }

    private fun updateTabStyle() {
        val ifaces = tabIfaces ?: return
        val ports = tabPorts ?: return
        if (!showPortsTab) {
            ifaces.setBackgroundResource(R.drawable.bg_step_btn_primary)
            ifaces.setTextColor(Color.WHITE)
            ports.setBackgroundResource(R.drawable.bg_step_btn_secondary)
            ports.setTextColor(requireContext().getColor(R.color.color_on_surface))
        } else {
            ports.setBackgroundResource(R.drawable.bg_step_btn_primary)
            ports.setTextColor(Color.WHITE)
            ifaces.setBackgroundResource(R.drawable.bg_step_btn_secondary)
            ifaces.setTextColor(requireContext().getColor(R.color.color_on_surface))
        }
    }

    private fun renderContent() {
        val box = container ?: return
        box.removeAllViews()
        val bundle = diagBundle ?: return

        if (!showPortsTab) {
            if (bundle.interfaces.isEmpty()) {
                addEmptyCard(box, "未采集到网卡信息（请确认已授予 Root 权限）")
                return
            }
            for (iface in bundle.interfaces) {
                val sub = buildString {
                    if (iface.ipv4.isNotEmpty()) append("IPv4: ${iface.ipv4}\n")
                    if (iface.ipv6.isNotEmpty()) append("IPv6: ${iface.ipv6}\n")
                    if (iface.mac.isNotEmpty()) append("MAC: ${iface.mac}")
                }.trim().ifEmpty { "无分配地址" }
                addInfoCard(
                    parent = box,
                    title = iface.name,
                    badge = iface.state,
                    badgePositive = iface.state == "UP",
                    body = sub
                )
            }
        } else {
            if (bundle.ports.isEmpty()) {
                addEmptyCard(box, "未采集到本机监听端口（请确认已授予 Root 权限）")
                return
            }
            for (port in bundle.ports) {
                val body = port.process.ifBlank { "未知进程" }
                addInfoCard(
                    parent = box,
                    title = port.localAddr,
                    badge = port.proto,
                    badgePositive = true,
                    body = body
                )
            }
        }
    }

    private fun addInfoCard(
        parent: LinearLayout,
        title: String,
        badge: String,
        badgePositive: Boolean,
        body: String
    ) {
        val ctx = requireContext()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_step_card)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(ctx).apply {
            text = title
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ctx.getColor(R.color.color_on_surface))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val badgeTv = TextView(ctx).apply {
            text = badge
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_step_capsule)
            setTextColor(if (badgePositive) Color.parseColor("#FF25C26E") else Color.parseColor("#FF808080"))
            setPadding(dp(8), dp(2), dp(8), dp(2))
        }
        header.addView(titleTv)
        header.addView(badgeTv)

        val bodyTv = TextView(ctx).apply {
            text = body
            textSize = 12f
            setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            setPadding(0, dp(4), 0, 0)
        }

        card.addView(header)
        card.addView(bodyTv)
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

    companion object {
        private const val MENU_REFRESH = 2004
    }
}
