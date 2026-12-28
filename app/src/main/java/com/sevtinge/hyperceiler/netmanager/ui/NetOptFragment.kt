package com.sevtinge.hyperceiler.netmanager.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private var boundTitleTv: TextView? = null
    private var boundCoresContainer: LinearLayout? = null
    private var irqInfoTv: TextView? = null
    private var switchMaster: SlidingButton? = null
    private var switchLockCores: SlidingButton? = null
    private var switchBootAuto: SlidingButton? = null
    private var usbContainer: LinearLayout? = null

    private var isUpdatingUi = false
    private var isBusy = false

    private val freqHandler = Handler(Looper.getMainLooper())
    private val freqTicker = object : Runnable {
        override fun run() {
            if (!isAliveUi()) return
            if (!isBusy) {
                NetOptManager.queryStatusAsync { status ->
                    if (isAliveUi() && !isBusy) {
                        renderStatus(status)
                    }
                }
            }
            freqHandler.postDelayed(this, FREQ_POLL_INTERVAL_MS)
        }
    }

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
        boundTitleTv = view.findViewById(R.id.net_opt_bound_title)
        boundCoresContainer = view.findViewById(R.id.net_opt_bound_cores_container)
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

    override fun onResume() {
        super.onResume()
        freqHandler.removeCallbacks(freqTicker)
        freqHandler.postDelayed(freqTicker, FREQ_POLL_INTERVAL_MS)
    }

    override fun onPause() {
        super.onPause()
        freqHandler.removeCallbacks(freqTicker)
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
            boundTitleTv?.text = "已绑定核心"
            renderBoundCoresPlaceholder(status.error.ifBlank { "需要授予 Root 权限" })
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
            boundTitleTv?.text = "已绑定核心（实时频率）"
            renderBoundCores(status.boundCores, active = true)
        } else {
            statusCapsule?.text = "未运行"
            statusCapsule?.setTextColor(Color.parseColor("#FF808080"))
            boundTitleTv?.text = "待绑定核心"
            if (status.boundCores.isEmpty()) {
                renderBoundCoresPlaceholder("未检测到可绑定核心")
            } else {
                renderBoundCores(status.boundCores, active = false)
            }
        }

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

    private fun renderBoundCoresPlaceholder(message: String) {
        val box = boundCoresContainer ?: return
        box.removeAllViews()
        val ctx = requireContext()
        val tv = TextView(ctx).apply {
            text = message
            textSize = 13f
            setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundResource(R.drawable.bg_step_capsule)
        }
        box.addView(
            tv,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun renderBoundCores(cores: List<NetOptManager.BoundCoreInfo>, active: Boolean) {
        val box = boundCoresContainer ?: return
        box.removeAllViews()
        val ctx = requireContext()
        if (cores.isEmpty()) {
            renderBoundCoresPlaceholder(if (active) "已运行，等待核心状态同步" else "未检测到可绑定核心")
            return
        }

        val cols = if (cores.size == 1) 1 else 2
        val chunks = cores.chunked(cols)
        chunks.forEachIndexed { rowIdx, rowItems ->
            val rowLayout = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx > 0) topMargin = dp(8)
                }
            }

            rowItems.forEachIndexed { colIdx, core ->
                val tile = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_step_capsule)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply {
                        if (colIdx > 0) marginStart = dp(8)
                    }
                }

                val headerRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val dot = View(ctx).apply {
                    setBackgroundResource(if (active) R.drawable.bg_ht_dot_green else R.drawable.bg_ht_dot_gray)
                    layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                        marginEnd = dp(6)
                    }
                }
                val coreNameTv = TextView(ctx).apply {
                    text = "CPU ${core.cpuId}"
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ctx.getColor(R.color.color_on_surface))
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }
                val stateTagTv = TextView(ctx).apply {
                    text = if (active) "已绑定" else "未绑定"
                    textSize = 11f
                    setTextColor(
                        if (active) Color.parseColor("#FF25C26E")
                        else ctx.getColor(R.color.color_on_surface_tertiary)
                    )
                }
                headerRow.addView(dot)
                headerRow.addView(coreNameTv)
                headerRow.addView(stateTagTv)

                val freqTv = TextView(ctx).apply {
                    text = NetOptManager.formatFreqKhz(core.currentFreqKhz)
                    textSize = 18f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(
                        if (active) ctx.getColor(R.color.textview_blue)
                        else ctx.getColor(R.color.color_on_surface)
                    )
                    setPadding(0, dp(4), 0, 0)
                }

                tile.addView(headerRow)
                tile.addView(freqTv)
                rowLayout.addView(tile)
            }

            if (cols == 2 && rowItems.size == 1) {
                rowLayout.addView(
                    View(ctx),
                    LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(8) }
                )
            }

            box.addView(rowLayout)
        }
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
        private const val FREQ_POLL_INTERVAL_MS = 2_000L
    }
}
