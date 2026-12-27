package com.sevtinge.hyperceiler.netmanager.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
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
import com.sevtinge.hyperceiler.help.FeatureHelpBridge
import com.sevtinge.hyperceiler.help.FeatureHelpCatalog
import com.sevtinge.hyperceiler.netmanager.core.NetOptManager
import fan.appcompat.app.AppCompatActivity
import fan.slidingwidget.widget.SlidingButton

/**
 * 网口性能优化控制页（去 KSU 化按需版）：
 * - 展示 netif_cpus 状态、CPU 大核簇、msm_irqbalance 状态及 USB/以太网口 rps_cpus；
 * - 独立控制总开关、「锁核心防休眠（高功耗）」子开关与「开机自动启用（service.d）」子开关。
 */
class NetOptFragment : Fragment() {

    private var scrollView: NestedScrollView? = null
    private var statusCapsule: TextView? = null
    private var clusterInfoTv: TextView? = null
    private var irqInfoTv: TextView? = null
    private var switchMaster: SlidingButton? = null
    private var switchLockCores: SlidingButton? = null
    private var switchBootAuto: SlidingButton? = null
    private var usbContainer: LinearLayout? = null

    private var isUpdatingUi = false
    private var isBusy = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_net_opt, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.appCompatActionBar?.apply {
            setTitle(R.string.net_mgr_opt_title)
            setDisplayHomeAsUpEnabled(true)
        }
        setupMenu()
        scrollView = view.findViewById(R.id.net_opt_scroll)
        statusCapsule = view.findViewById(R.id.net_opt_status_capsule)
        clusterInfoTv = view.findViewById(R.id.net_opt_cluster_info)
        irqInfoTv = view.findViewById(R.id.net_opt_irq_info)
        switchMaster = view.findViewById(R.id.net_opt_switch_master)
        switchLockCores = view.findViewById(R.id.net_opt_switch_lock_cores)
        switchBootAuto = view.findViewById(R.id.net_opt_switch_boot_auto)
        usbContainer = view.findViewById(R.id.net_opt_usb_container)

        FeatureHelpBridge.attachViewLongPressHelp(view.findViewById(R.id.net_opt_row_master), "net_opt_master")
        FeatureHelpBridge.attachViewLongPressHelp(view.findViewById(R.id.net_opt_row_lock_cores), "net_opt_lock_cores")
        FeatureHelpBridge.attachViewLongPressHelp(view.findViewById(R.id.net_opt_row_boot_auto), "net_opt_boot_auto")

        applySafeInsets(view)
        bindListeners()
        refreshStatus()
    }

    private fun setupMenu() {
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(Menu.NONE, MENU_HELP, Menu.NONE, "功能帮助")
                        .setIcon(com.sevtinge.hyperceiler.core.R.drawable.ic_help_outline)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, R.string.net_mgr_refresh)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    return when (menuItem.itemId) {
                        android.R.id.home -> {
                            activity?.onBackPressedDispatcher?.onBackPressed()
                            true
                        }
                        MENU_HELP -> {
                            context?.let { FeatureHelpCatalog.openHelpCenter(it, "网络管理") }
                            true
                        }
                        MENU_REFRESH -> {
                            refreshStatus()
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
            val top = contentInset?.top ?: 0
            val bottom = maxOf(sysBars.bottom, contentInset?.bottom ?: 0)
            v.setPadding(sysBars.left, top, sysBars.right, bottom)
            insets
        }
        root.post { ViewCompat.requestApplyInsets(scroll) }
    }

    private fun bindListeners() {
        switchMaster?.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi || isBusy) return@setOnCheckedChangeListener
            val ctx = context ?: return@setOnCheckedChangeListener
            setSwitchesEnabled(false)
            NetOptManager.setMasterEnabledAsync(ctx, isChecked) { res ->
                if (!isAliveUi()) return@setMasterEnabledAsync
                setSwitchesEnabled(true)
                res.status?.let { renderStatus(it) }
                if (res.message.isNotBlank()) showToast(res.message)
            }
        }

        switchLockCores?.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi || isBusy) return@setOnCheckedChangeListener
            setSwitchesEnabled(false)
            NetOptManager.setLockCoresAsync(isChecked) { res ->
                if (!isAliveUi()) return@setLockCoresAsync
                setSwitchesEnabled(true)
                res.status?.let { renderStatus(it) }
                if (res.message.isNotBlank()) showToast(res.message)
            }
        }

        switchBootAuto?.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi || isBusy) return@setOnCheckedChangeListener
            val ctx = context ?: return@setOnCheckedChangeListener
            setSwitchesEnabled(false)
            NetOptManager.setBootAutoEnabledAsync(ctx, isChecked) { res ->
                if (!isAliveUi()) return@setBootAutoEnabledAsync
                setSwitchesEnabled(true)
                res.status?.let { renderStatus(it) }
                if (res.message.isNotBlank()) showToast(res.message)
            }
        }
    }

    private fun refreshStatus() {
        setSwitchesEnabled(false)
        NetOptManager.queryStatusAsync { status ->
            if (!isAliveUi()) return@queryStatusAsync
            setSwitchesEnabled(true)
            renderStatus(status)
        }
    }

    private fun renderStatus(status: NetOptManager.NetOptStatus) {
        isUpdatingUi = true
        if (!status.rootAvailable) {
            statusCapsule?.text = "无 Root"
            statusCapsule?.setTextColor(Color.parseColor("#FFE05A47"))
            clusterInfoTv?.text = status.error.ifBlank { "需要授予 Root 权限" }
            irqInfoTv?.text = "中断均衡：—"
            switchMaster?.isChecked = false
            switchLockCores?.isChecked = status.lockCoresEnabled
            switchBootAuto?.isChecked = false
            renderUsbInterfaces(emptyList())
            isUpdatingUi = false
            return
        }

        if (status.running) {
            statusCapsule?.text = "运行中 · PID ${status.pid}"
            statusCapsule?.setTextColor(Color.parseColor("#FF25C26E"))
        } else {
            statusCapsule?.text = "未运行"
            statusCapsule?.setTextColor(Color.parseColor("#FF808080"))
        }

        clusterInfoTv?.text = "CPU 调频簇：${status.cpuClusterInfo}"
        irqInfoTv?.text = if (status.irqbalanceStopped) {
            "中断均衡：已暂停"
        } else {
            "中断均衡：运行中"
        }

        switchMaster?.isChecked = status.running
        switchLockCores?.isChecked = status.lockCoresEnabled
        switchBootAuto?.isChecked = status.bootAutoEnabled
        renderUsbInterfaces(status.usbInterfaces)
        isUpdatingUi = false
    }

    private fun renderUsbInterfaces(list: List<NetOptManager.UsbNetInterface>) {
        val box = usbContainer ?: return
        box.removeAllViews()
        val ctx = requireContext()
        if (list.isEmpty()) {
            val emptyTv = TextView(ctx).apply {
                text = "暂未检测到活跃的 USB 或以太网接口，接入后刷新查看"
                textSize = 12f
                setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            }
            box.addView(emptyTv)
            return
        }

        list.forEachIndexed { idx, item ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val title = TextView(ctx).apply {
                text = "${item.name}  [${item.state}]"
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ctx.getColor(R.color.color_on_surface))
            }
            val sub = TextView(ctx).apply {
                text = "rx-0 rps_cpus 掩码：0x${item.rpsCpus}"
                textSize = 12f
                setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            }
            row.addView(title)
            row.addView(sub)
            box.addView(row)

            if (idx < list.lastIndex) {
                val divider = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
                    setBackgroundColor(Color.parseColor("#1F808080"))
                }
                box.addView(divider)
            }
        }
    }

    private fun setSwitchesEnabled(enabled: Boolean) {
        isBusy = !enabled
        switchMaster?.isEnabled = enabled
        switchLockCores?.isEnabled = enabled
        switchBootAuto?.isEnabled = enabled
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun isAliveUi(): Boolean = isAdded && view != null && activity?.isFinishing != true
    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val MENU_HELP = 2006
        private const val MENU_REFRESH = 2003
    }
}
