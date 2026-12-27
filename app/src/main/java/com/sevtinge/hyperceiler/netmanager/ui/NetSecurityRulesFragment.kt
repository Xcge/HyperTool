package com.sevtinge.hyperceiler.netmanager.ui

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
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
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.netmanager.core.NetIsolationManager
import fan.appcompat.app.AlertDialog
import fan.appcompat.app.AppCompatActivity

/**
 * 局域网安全子页：
 * - 禁止设备互访（AP 隔离）开关（乐观更新 + 失败回滚）；
 * - 本机敏感端口防护开关 + 标签式端口管理（默认 5555，硬编码保护 53/67/68）；
 * - 可折叠的规则详情预览；
 * - 一键清理 HyperTool 全部网络规则安全阀。
 */
class NetSecurityRulesFragment : Fragment() {

    private var scrollView: NestedScrollView? = null
    private var switchApIso: Switch? = null
    private var switchPortGuard: Switch? = null
    private var portsRow: LinearLayout? = null
    private var rulesToggle: View? = null
    private var rulesToggleHint: TextView? = null
    private var rulesPreview: TextView? = null
    private var btnClearAll: TextView? = null

    private var currentStatus: NetIsolationManager.SecurityStatus = NetIsolationManager.SecurityStatus()
    private var isUpdatingSwitch = false
    private var rulesExpanded = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_net_security_rules, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.appCompatActionBar?.apply {
            setTitle(R.string.net_mgr_entry_security_title)
            setDisplayHomeAsUpEnabled(true)
        }
        setupMenu()
        bindViews(view)
        applySafeInsets(view)
        bindActions()
        refreshStatus()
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
        scrollView = view.findViewById(R.id.net_sec_scroll)
        switchApIso = view.findViewById(R.id.net_sec_switch_ap_iso)
        switchPortGuard = view.findViewById(R.id.net_sec_switch_port_guard)
        portsRow = view.findViewById(R.id.net_sec_ports_row)
        rulesToggle = view.findViewById(R.id.net_sec_rules_toggle)
        rulesToggleHint = view.findViewById(R.id.net_sec_rules_toggle_hint)
        rulesPreview = view.findViewById(R.id.net_sec_rules_preview)
        btnClearAll = view.findViewById(R.id.net_sec_btn_clear_all)
    }

    private fun bindActions() {
        switchApIso?.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            val ctx = context ?: return@setOnCheckedChangeListener
            NetIsolationManager.setApIsolationAsync(ctx, isChecked) { res ->
                if (!isAliveUi()) return@setApIsolationAsync
                renderStatus(res.status)
                if (!res.ok) showToast(res.message)
            }
        }

        switchPortGuard?.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            val ctx = context ?: return@setOnCheckedChangeListener
            NetIsolationManager.setPortGuardAsync(ctx, isChecked) { res ->
                if (!isAliveUi()) return@setPortGuardAsync
                renderStatus(res.status)
                if (!res.ok) showToast(res.message)
            }
        }

        rulesToggle?.setOnClickListener {
            rulesExpanded = !rulesExpanded
            rulesPreview?.visibility = if (rulesExpanded) View.VISIBLE else View.GONE
            rulesToggleHint?.text = if (rulesExpanded) "收起 ▴" else "展开 ▾"
        }

        btnClearAll?.setOnClickListener {
            showClearAllConfirmDialog()
        }
    }

    private fun refreshStatus() {
        val ctx = context ?: return
        NetIsolationManager.queryStatusAsync(ctx) { status ->
            if (!isAliveUi()) return@queryStatusAsync
            renderStatus(status)
        }
    }

    private fun renderStatus(status: NetIsolationManager.SecurityStatus) {
        currentStatus = status
        isUpdatingSwitch = true
        switchApIso?.isChecked = status.apIsolationActive
        switchPortGuard?.isChecked = status.portGuardActive
        isUpdatingSwitch = false

        renderPortChips(status.guardPorts)
        rulesPreview?.text = status.rulesPreview.ifBlank { "暂无生效规则" }
    }

    private fun renderPortChips(ports: List<Int>) {
        val row = portsRow ?: return
        val ctx = context ?: return
        row.removeAllViews()

        for (port in ports) {
            val label = if (port == 5555) "5555 (ADB)  ×" else "$port  ×"
            val chip = TextView(ctx).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ctx.getColor(R.color.color_on_surface))
                setBackgroundResource(R.drawable.bg_step_capsule)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    removePort(port)
                }
            }
            row.addView(chip)
        }

        val addBtn = TextView(ctx).apply {
            text = "+ 添加端口"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ctx.getColor(R.color.textview_blue))
            setBackgroundResource(R.drawable.bg_step_btn_secondary)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            gravity = Gravity.CENTER
            setOnClickListener { showAddPortDialog() }
        }
        row.addView(addBtn)
    }

    private fun showAddPortDialog() {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "如 5555、22、8080"
            isSingleLine = true
        }
        val box = FrameLayout(ctx).apply {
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
            .setTitle("添加防护端口")
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val (port, err) = NetIsolationManager.validateNewPort(input.text?.toString().orEmpty())
                if (port == null) {
                    showToast(err ?: "端口无效")
                    return@setPositiveButton
                }
                val updated = (currentStatus.guardPorts + port).distinct().sorted()
                NetIsolationManager.saveGuardPorts(ctx, updated)
                if (currentStatus.portGuardActive) {
                    NetIsolationManager.setPortGuardAsync(ctx, true, updated) { res ->
                        if (!isAliveUi()) return@setPortGuardAsync
                        renderStatus(res.status)
                        showToast(res.message)
                    }
                } else {
                    currentStatus = currentStatus.copy(guardPorts = updated)
                    renderPortChips(updated)
                    showToast("已添加端口 $port")
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun removePort(port: Int) {
        val ctx = context ?: return
        val updated = currentStatus.guardPorts.filterNot { it == port }
        NetIsolationManager.saveGuardPorts(ctx, updated)
        if (currentStatus.portGuardActive) {
            val enableAfter = updated.isNotEmpty()
            NetIsolationManager.setPortGuardAsync(ctx, enableAfter, updated) { res ->
                if (!isAliveUi()) return@setPortGuardAsync
                renderStatus(res.status)
                showToast(if (enableAfter) "已移除端口 $port" else "已移除最后一个端口并关闭防护")
            }
        } else {
            currentStatus = currentStatus.copy(guardPorts = updated)
            renderPortChips(updated)
        }
    }

    private fun showClearAllConfirmDialog() {
        val ctx = context ?: return
        val cbStopOpt = CheckBox(ctx).apply {
            text = "同步停用网口性能优化"
            isChecked = false
            setTextColor(ctx.getColor(R.color.color_on_surface))
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(cbStopOpt)
        }
        AlertDialog.Builder(ctx)
            .setTitle("清理 HyperTool 网络规则")
            .setMessage("仅清理限速队列与局域网隔离规则，不影响系统默认网络与代理配置。")
            .setView(box)
            .setPositiveButton("确认清理") { _, _ ->
                NetIsolationManager.clearAllHyperToolRulesAsync(ctx, cbStopOpt.isChecked) { res ->
                    if (!isAliveUi()) return@clearAllHyperToolRulesAsync
                    renderStatus(res.status)
                    showToast(res.message)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun isAliveUi(): Boolean = isAdded && view != null && activity?.isFinishing != true
    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val MENU_REFRESH = 2004
    }
}
