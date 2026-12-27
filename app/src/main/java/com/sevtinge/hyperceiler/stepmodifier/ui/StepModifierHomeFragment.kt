package com.sevtinge.hyperceiler.stepmodifier.ui

import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.help.FeatureHelpCatalog
import com.sevtinge.hyperceiler.home.SubSettingLauncher
import com.sevtinge.hyperceiler.stepmodifier.core.StepDeployer
import com.sevtinge.hyperceiler.stepmodifier.data.StepRepository
import fan.appcompat.app.AlertDialog
import fan.appcompat.app.AppCompatActivity

/**
 * 步数修改主控页：
 * - 继承标准 androidx.fragment.app.Fragment，完全复用 SubSettings 单层 ActionBar；
 * - 展示今日总步数、目标进度、真实/写入步数拆分、守护状态；
 * - 合并启动/停止为单状态切换按钮，配合重启守护与快捷加步/撤销；
 * - 跳转核心参数配置页与运行日志/账本页。
 */
class StepModifierHomeFragment : Fragment() {

    private var scrollView: NestedScrollView? = null
    private var bannerBox: LinearLayout? = null
    private var bannerProgress: ProgressBar? = null
    private var bannerText: TextView? = null
    private var bannerRetry: TextView? = null

    private var statusCapsule: TextView? = null
    private var totalCountTv: TextView? = null
    private var targetSuffixTv: TextView? = null
    private var goalProgress: ProgressBar? = null
    private var realCountTv: TextView? = null
    private var addedCountTv: TextView? = null
    private var targetCountTv: TextView? = null
    private var metaInfoTv: TextView? = null
    private var configSummaryTv: TextView? = null
    private var logsSummaryTv: TextView? = null

    private var btnToggle: TextView? = null
    private var btnRestart: TextView? = null
    private var btnAdd1000: TextView? = null
    private var btnAdd5000: TextView? = null
    private var btnCustomAdd: TextView? = null
    private var btnUndo: TextView? = null
    private var entryConfig: View? = null
    private var entryLogs: View? = null

    private var isBusy = false
    private var isReady = false
    private var hasBootedOnce = false
    private var isStepRunning = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_step_modifier_home, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.appCompatActionBar?.apply {
            setTitle(R.string.step_modifier_title)
            setDisplayHomeAsUpEnabled(true)
        }
        setupMenu()
        bindViews(view)
        applySafeInsets(view)
        bindActions()
        updateToggleButtonStyle()
        bootAndLoad()
    }

    override fun onResume() {
        super.onResume()
        if (hasBootedOnce && isReady && !isBusy) {
            refreshStatusOnly()
        }
    }

    private fun setupMenu() {
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(Menu.NONE, MENU_HELP, Menu.NONE, "功能帮助")
                        .setIcon(com.sevtinge.hyperceiler.core.R.drawable.ic_help_outline)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, R.string.step_modifier_btn_refresh)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    return when (menuItem.itemId) {
                        android.R.id.home -> {
                            activity?.onBackPressedDispatcher?.onBackPressed()
                            true
                        }
                        MENU_HELP -> {
                            context?.let { FeatureHelpCatalog.openHelpCenter(it, "步数修改") }
                            true
                        }
                        MENU_REFRESH -> {
                            if (isReady) refreshStatusOnly() else bootAndLoad()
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
        scrollView = view.findViewById(R.id.step_home_scroll)
        bannerBox = view.findViewById(R.id.step_banner_box)
        bannerProgress = view.findViewById(R.id.step_banner_progress)
        bannerText = view.findViewById(R.id.step_banner_text)
        bannerRetry = view.findViewById(R.id.step_banner_retry)

        statusCapsule = view.findViewById(R.id.step_status_capsule)
        totalCountTv = view.findViewById(R.id.step_total_count)
        targetSuffixTv = view.findViewById(R.id.step_target_suffix)
        goalProgress = view.findViewById(R.id.step_goal_progress)
        realCountTv = view.findViewById(R.id.step_real_count)
        addedCountTv = view.findViewById(R.id.step_added_count)
        targetCountTv = view.findViewById(R.id.step_target_count)
        metaInfoTv = view.findViewById(R.id.step_meta_info)
        configSummaryTv = view.findViewById(R.id.step_entry_config_summary)
        logsSummaryTv = view.findViewById(R.id.step_entry_logs_summary)

        btnToggle = view.findViewById(R.id.step_btn_toggle)
        btnRestart = view.findViewById(R.id.step_btn_restart)
        btnAdd1000 = view.findViewById(R.id.step_btn_add_1000)
        btnAdd5000 = view.findViewById(R.id.step_btn_add_5000)
        btnCustomAdd = view.findViewById(R.id.step_btn_custom_add)
        btnUndo = view.findViewById(R.id.step_btn_undo)
        entryConfig = view.findViewById(R.id.step_entry_config)
        entryLogs = view.findViewById(R.id.step_entry_logs)
    }

    private fun bindActions() {
        bannerRetry?.setOnClickListener { bootAndLoad() }

        btnToggle?.setOnClickListener {
            if (!canOperate()) return@setOnClickListener
            if (isStepRunning) {
                setBusy(true, "正在停止计步进程…")
                StepRepository.stopAsync { res ->
                    if (!isAliveUi()) return@stopAsync
                    setBusy(false)
                    res.status?.let { renderStatus(it) }
                    if (!res.ok && res.message.isNotBlank()) {
                        showToast(res.message)
                    }
                }
            } else {
                setBusy(true, "正在启动计步进程…")
                StepRepository.startAsync { res ->
                    if (!isAliveUi()) return@startAsync
                    setBusy(false)
                    res.status?.let { renderStatus(it) }
                    if (!res.ok && res.message.isNotBlank()) {
                        showToast(res.message)
                    }
                }
            }
        }

        btnRestart?.setOnClickListener {
            if (!canOperate()) return@setOnClickListener
            setBusy(true, "正在重建守护与计步进程…")
            StepRepository.restartAllAsync { res ->
                if (!isAliveUi()) return@restartAllAsync
                setBusy(false)
                res.status?.let { renderStatus(it) }
                showToast(if (res.ok) "守护进程已重启" else res.message.ifBlank { "重启失败" })
            }
        }

        btnAdd1000?.setOnClickListener { performAddSteps(1000) }
        btnAdd5000?.setOnClickListener { performAddSteps(5000) }
        btnCustomAdd?.setOnClickListener { showCustomAddDialog() }
        btnUndo?.setOnClickListener { showUndoDialog() }

        entryConfig?.setOnClickListener {
            if (!isReady) {
                showToast("请先完成 Root 环境初始化")
                return@setOnClickListener
            }
            SubSettingLauncher(requireContext())
                .setDestination(StepModifierConfigFragment::class.java.name)
                .setTitleRes(R.string.step_modifier_config_title)
                .setIsSecondLayerPage(true)
                .launch()
        }

        entryLogs?.setOnClickListener {
            if (!isReady) {
                showToast("请先完成 Root 环境初始化")
                return@setOnClickListener
            }
            SubSettingLauncher(requireContext())
                .setDestination(StepModifierLogFragment::class.java.name)
                .setTitleRes(R.string.step_modifier_log_title)
                .setIsSecondLayerPage(true)
                .launch()
        }
    }

    private fun bootAndLoad() {
        val ctx = context ?: return
        setBusy(true, getString(R.string.step_modifier_deploying))
        StepRepository.ensureReadyAndBootAsync(ctx) { boot ->
            if (!isAliveUi()) return@ensureReadyAndBootAsync
            hasBootedOnce = true
            when (val state = boot.deployState) {
                is StepDeployer.DeployState.NonXiaomiDevice -> {
                    isReady = false
                    setBusy(false)
                    showErrorBanner(getString(R.string.step_modifier_non_xiaomi), allowRetry = false)
                }
                is StepDeployer.DeployState.RootDenied -> {
                    isReady = false
                    setBusy(false)
                    showErrorBanner(getString(R.string.step_modifier_root_denied), allowRetry = true)
                }
                is StepDeployer.DeployState.Failed -> {
                    isReady = false
                    setBusy(false)
                    showErrorBanner(state.reason, allowRetry = true)
                }
                is StepDeployer.DeployState.Ready -> {
                    isReady = true
                    setBusy(false)
                    if (boot.status != null) {
                        hideBanner()
                        renderStatus(boot.status)
                    } else if (!boot.error.isNullOrBlank()) {
                        showErrorBanner(boot.error, allowRetry = true)
                    }
                }
            }
            updateButtonsEnabled()
        }
    }

    private fun refreshStatusOnly() {
        setBusy(true, "正在同步步数状态…")
        StepRepository.refreshStatusAsync { status, err ->
            if (!isAliveUi()) return@refreshStatusAsync
            setBusy(false)
            if (status != null) {
                hideBanner()
                renderStatus(status)
            } else if (!err.isNullOrBlank()) {
                showErrorBanner(err, allowRetry = true)
            }
        }
    }

    private fun performAddSteps(steps: Int) {
        if (!canOperate()) return
        setBusy(true, "正在写入 +$steps 步…")
        StepRepository.addStepsAsync(steps) { res ->
            if (!isAliveUi()) return@addStepsAsync
            setBusy(false)
            res.status?.let { renderStatus(it) }
            if (res.ok) {
                showToast("已增加 ${res.added} 步")
            } else {
                showToast(res.message.ifBlank { "写入步数失败" })
            }
        }
    }

    private fun showCustomAddDialog() {
        if (!canOperate()) return
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.step_modifier_dialog_add_hint)
        }
        val container = wrapDialogInput(input)
        AlertDialog.Builder(ctx)
            .setTitle(R.string.step_modifier_dialog_add_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = input.text?.toString()?.trim()?.toIntOrNull()
                if (value == null || value !in 1..1_000_000) {
                    showToast("请输入 1 ~ 1000000 之间的有效步数")
                } else {
                    performAddSteps(value)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showUndoDialog() {
        if (!canOperate()) return
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.step_modifier_dialog_undo_hint)
        }
        val container = wrapDialogInput(input)
        AlertDialog.Builder(ctx)
            .setTitle(R.string.step_modifier_dialog_undo_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                val value = if (raw.isEmpty()) null else raw.toIntOrNull()
                if (raw.isNotEmpty() && (value == null || value <= 0)) {
                    showToast("请输入正整数或留空撤销今日全部")
                    return@setPositiveButton
                }
                setBusy(true, "正在撤销写入步数…")
                StepRepository.undoStepsAsync(value) { res ->
                    if (!isAliveUi()) return@undoStepsAsync
                    setBusy(false)
                    res.status?.let { renderStatus(it) }
                    showToast(res.message.ifBlank { if (res.ok) "已撤销" else "撤销失败" })
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun wrapDialogInput(editText: EditText): FrameLayout {
        val ctx = editText.context
        val dp16 = (16 * ctx.resources.displayMetrics.density).toInt()
        val dp8 = (8 * ctx.resources.displayMetrics.density).toInt()
        return FrameLayout(ctx).apply {
            setPadding(dp16, dp8, dp16, dp8)
            addView(
                editText,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun renderStatus(status: StepRepository.StepStatus) {
        totalCountTv?.text = status.steps.toString()
        targetSuffixTv?.text = "/ ${status.target}"
        realCountTv?.text = status.real.toString()
        addedCountTv?.text = status.added.toString()
        targetCountTv?.text = status.target.toString()

        val progress = if (status.target > 0) {
            ((status.steps.toLong() * 100L) / status.target).coerceIn(0L, 100L).toInt()
        } else {
            0
        }
        goalProgress?.progress = progress

        statusCapsule?.text = status.state
        val capsuleColor = when {
            status.state.contains("运行") -> Color.parseColor("#FF25C26E")
            status.state.contains("息屏") || status.state.contains("等待") -> Color.parseColor("#FF0D84FF")
            else -> Color.parseColor("#FFE05A47")
        }
        statusCapsule?.setTextColor(capsuleColor)

        // enabled=true（未生成 disabled 停运标记）或计步进程存活（含运行中、等待活跃时间、息屏累积中等），均视为已启动
        isStepRunning = status.enabled || status.process > 0
        updateToggleButtonStyle()

        val guardText = if (status.guardAlive) {
            getString(R.string.step_modifier_daemon_running)
        } else {
            getString(R.string.step_modifier_daemon_stopped)
        }
        val modeText = if (status.follow) "倍数 ×${status.mult}" else status.pace
        val lastWriteText = getString(R.string.step_modifier_last_write, status.lastWrite)
        metaInfoTv?.text = "$guardText · 时段 ${status.start}-${status.end} · $lastWriteText"
        configSummaryTv?.text = modeText
        logsSummaryTv?.text = if (status.guardAlive) "正常" else "未运行"
    }

    private fun updateToggleButtonStyle() {
        val btn = btnToggle ?: return
        if (isStepRunning) {
            btn.setText(R.string.step_modifier_btn_stop)
            btn.setBackgroundResource(R.drawable.bg_step_btn_danger)
            btn.setTextColor(Color.parseColor("#FFE05A47"))
        } else {
            btn.setText(R.string.step_modifier_btn_start)
            btn.setBackgroundResource(R.drawable.bg_step_btn_primary)
            btn.setTextColor(Color.WHITE)
        }
    }

    private fun setBusy(busy: Boolean, loadingMessage: String? = null) {
        isBusy = busy
        if (busy && !loadingMessage.isNullOrBlank()) {
            bannerBox?.visibility = View.VISIBLE
            bannerProgress?.visibility = View.VISIBLE
            bannerRetry?.visibility = View.GONE
            bannerText?.text = loadingMessage
        } else if (!busy && bannerProgress?.visibility == View.VISIBLE) {
            hideBanner()
        }
        updateButtonsEnabled()
    }

    private fun showErrorBanner(message: String, allowRetry: Boolean) {
        bannerBox?.visibility = View.VISIBLE
        bannerProgress?.visibility = View.GONE
        bannerText?.text = message
        bannerRetry?.visibility = if (allowRetry) View.VISIBLE else View.GONE
    }

    private fun hideBanner() {
        bannerBox?.visibility = View.GONE
    }

    private fun updateButtonsEnabled() {
        val enabled = isReady && !isBusy
        val alpha = if (enabled) 1.0f else 0.45f
        listOf(btnToggle, btnRestart, btnAdd1000, btnAdd5000, btnCustomAdd, btnUndo).forEach { v ->
            v?.isEnabled = enabled
            v?.alpha = alpha
        }
    }

    private fun canOperate(): Boolean = isReady && !isBusy

    private fun isAliveUi(): Boolean = isAdded && view != null && activity?.isFinishing != true

    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val MENU_HELP = 1000
        private const val MENU_REFRESH = 1001
    }
}
