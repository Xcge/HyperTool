package com.sevtinge.hyperceiler.stepmodifier.ui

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
import androidx.core.content.ContextCompat
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.stepmodifier.data.StepRepository
import fan.appcompat.app.AlertDialog
import fan.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 步数修改运行日志与账本查看页：
 * - 继承标准 androidx.fragment.app.Fragment，完全复用 SubSettings 单层 ActionBar；
 * - 按日期切换查看运行日志（Base64 解码倒序展示）与当日写入账本明细；
 * - 支持一键导出诊断报告。
 */
class StepModifierLogFragment : Fragment() {

    private var rootScroll: NestedScrollView? = null
    private var dateLabelTv: TextView? = null
    private var tabLogsBtn: TextView? = null
    private var tabRecordsBtn: TextView? = null
    private var summaryTv: TextView? = null
    private var contentTv: TextView? = null

    private val availableDates = ArrayList<String>()
    private var selectedDate: String = todayDateString()
    private var showLogsTab = true
    private var isExporting = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = inflater.context
        val dp = ctx.resources.displayMetrics.density
        fun dpPx(v: Int) = (v * dp).toInt()

        val onSurface = ContextCompat.getColor(ctx, R.color.color_on_surface)
        val onTertiary = ContextCompat.getColor(ctx, R.color.color_on_surface_tertiary)
        val accentBlue = ContextCompat.getColor(ctx, R.color.textview_blue)

        val scroll = NestedScrollView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            clipToPadding = false
            isFillViewport = true
        }
        rootScroll = scroll

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpPx(16), dpPx(12), dpPx(16), dpPx(28))
        }
        scroll.addView(body)

        // 顶部控制卡片：日期选择 + Tab 切换
        val controlCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_step_card)
            setPadding(dpPx(14), dpPx(14), dpPx(14), dpPx(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpPx(12) }
        }
        body.addView(controlCard)

        val dateRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        controlCard.addView(dateRow)

        val dateTv = TextView(ctx).apply {
            text = selectedDate
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        dateLabelTv = dateTv
        dateRow.addView(dateTv)

        val pickDateBtn = TextView(ctx).apply {
            setText(R.string.step_modifier_select_date)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(accentBlue)
            setBackgroundResource(R.drawable.bg_step_btn_secondary)
            setPadding(dpPx(12), dpPx(6), dpPx(12), dpPx(6))
            setOnClickListener { showDatePickerDialog() }
        }
        dateRow.addView(pickDateBtn)

        val tabRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpPx(12) }
        }
        controlCard.addView(tabRow)

        val logsBtn = TextView(ctx).apply {
            setText(R.string.step_modifier_tab_logs)
            gravity = Gravity.CENTER
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, dpPx(38), 1f).apply { marginEnd = dpPx(8) }
            setOnClickListener {
                if (!showLogsTab) {
                    showLogsTab = true
                    updateTabStyles()
                    loadSelectedDateContent()
                }
            }
        }
        tabLogsBtn = logsBtn
        tabRow.addView(logsBtn)

        val recordsBtn = TextView(ctx).apply {
            setText(R.string.step_modifier_tab_records)
            gravity = Gravity.CENTER
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, dpPx(38), 1f)
            setOnClickListener {
                if (showLogsTab) {
                    showLogsTab = false
                    updateTabStyles()
                    loadSelectedDateContent()
                }
            }
        }
        tabRecordsBtn = recordsBtn
        tabRow.addView(recordsBtn)

        // 内容展示卡片
        val contentCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_step_card)
            setPadding(dpPx(16), dpPx(16), dpPx(16), dpPx(16))
        }
        body.addView(contentCard)

        val sumTv = TextView(ctx).apply {
            textSize = 13f
            setTextColor(onTertiary)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpPx(10) }
        }
        summaryTv = sumTv
        contentCard.addView(sumTv)

        val bodyTv = TextView(ctx).apply {
            text = "正在加载…"
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(onSurface)
            setTextIsSelectable(true)
            setLineSpacing(dpPx(3).toFloat(), 1f)
        }
        contentTv = bodyTv
        contentCard.addView(bodyTv)

        updateTabStyles()
        return scroll
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.appCompatActionBar?.apply {
            setTitle(R.string.step_modifier_log_title)
            setDisplayHomeAsUpEnabled(true)
        }
        setupMenu()
        applySafeInsets(view)
        loadInitialDatesAndContent()
    }

    private fun setupMenu() {
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(Menu.NONE, MENU_EXPORT, Menu.NONE, R.string.step_modifier_export_diag)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                    menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, R.string.step_modifier_btn_refresh)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    return when (menuItem.itemId) {
                        android.R.id.home -> {
                            activity?.onBackPressedDispatcher?.onBackPressed()
                            true
                        }
                        MENU_REFRESH -> {
                            loadInitialDatesAndContent()
                            true
                        }
                        MENU_EXPORT -> {
                            exportDiagnostic()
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
        val scroll = rootScroll ?: return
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

    private fun updateTabStyles() {
        val ctx = context ?: return
        val onSurface = ContextCompat.getColor(ctx, R.color.color_on_surface)
        if (showLogsTab) {
            tabLogsBtn?.setBackgroundResource(R.drawable.bg_step_btn_primary)
            tabLogsBtn?.setTextColor(0xFFFFFFFF.toInt())
            tabRecordsBtn?.setBackgroundResource(R.drawable.bg_step_btn_secondary)
            tabRecordsBtn?.setTextColor(onSurface)
        } else {
            tabLogsBtn?.setBackgroundResource(R.drawable.bg_step_btn_secondary)
            tabLogsBtn?.setTextColor(onSurface)
            tabRecordsBtn?.setBackgroundResource(R.drawable.bg_step_btn_primary)
            tabRecordsBtn?.setTextColor(0xFFFFFFFF.toInt())
        }
    }

    private fun loadInitialDatesAndContent() {
        contentTv?.text = "正在加载…"
        StepRepository.getLogListAsync { logFiles ->
            if (!isAliveUi()) return@getLogListAsync
            val dateSet = LinkedHashSet<String>()
            dateSet.add(todayDateString())
            logFiles.forEach { fn ->
                val d = fn.removeSuffix(".log")
                if (d.length == 10) dateSet.add(d)
            }
            StepRepository.getRecordsBootAsync(selectedDate) { recBoot ->
                if (!isAliveUi()) return@getRecordsBootAsync
                recBoot?.dates?.forEach { if (it.length == 10) dateSet.add(it) }
                availableDates.clear()
                availableDates.addAll(dateSet.sortedDescending())
                if (!availableDates.contains(selectedDate) && availableDates.isNotEmpty()) {
                    selectedDate = availableDates.first()
                }
                dateLabelTv?.text = selectedDate
                if (!showLogsTab && recBoot != null && recBoot.record.date == selectedDate) {
                    renderRecords(recBoot.record)
                } else {
                    loadSelectedDateContent()
                }
            }
        }
    }

    private fun loadSelectedDateContent() {
        dateLabelTv?.text = selectedDate
        contentTv?.text = "正在加载…"
        if (showLogsTab) {
            summaryTv?.visibility = View.GONE
            StepRepository.readLogAsync("$selectedDate.log") { text ->
                if (!isAliveUi()) return@readLogAsync
                contentTv?.text = text.ifBlank { getString(R.string.step_modifier_no_logs) }
            }
        } else {
            StepRepository.getDayRecordsAsync(selectedDate) { day ->
                if (!isAliveUi()) return@getDayRecordsAsync
                if (day != null) {
                    renderRecords(day)
                } else {
                    summaryTv?.visibility = View.GONE
                    contentTv?.text = getString(R.string.step_modifier_no_records)
                }
            }
        }
    }

    private fun renderRecords(day: StepRepository.StepDayRecords) {
        summaryTv?.visibility = View.VISIBLE
        summaryTv?.text = "总计 ${day.total} 步（真实 ${day.real} + 写入 ${day.added}） · 共 ${day.count} 条"
        if (day.records.isEmpty()) {
            contentTv?.text = getString(R.string.step_modifier_no_records)
            return
        }
        val sb = StringBuilder()
        for (item in day.records.asReversed()) {
            sb.append(item.time)
                .append("  +")
                .append(item.steps)
                .append(" 步")
            if (item.spanSeconds > 1) {
                sb.append("  (").append(item.spanSeconds).append("s)")
            }
            sb.append('\n')
        }
        contentTv?.text = sb.toString().trimEnd()
    }

    private fun showDatePickerDialog() {
        val ctx = context ?: return
        if (availableDates.isEmpty()) {
            showToast("暂无可选日期")
            return
        }
        val items = availableDates.toTypedArray()
        val checked = availableDates.indexOf(selectedDate).coerceAtLeast(0)
        AlertDialog.Builder(ctx)
            .setTitle(R.string.step_modifier_select_date)
            .setSingleChoiceItems(items, checked) { dialog, which ->
                selectedDate = items[which]
                dialog.dismiss()
                loadSelectedDateContent()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun exportDiagnostic() {
        if (isExporting) return
        isExporting = true
        showToast("正在生成诊断报告…")
        StepRepository.exportDiagnosticReportAsync { res ->
            isExporting = false
            if (!isAliveUi()) return@exportDiagnosticReportAsync
            if (res.ok && res.path.isNotBlank()) {
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.step_modifier_export_diag)
                    .setMessage(getString(R.string.step_modifier_export_success, res.path))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            } else {
                showToast(res.error.ifBlank { getString(R.string.step_modifier_export_failed) })
            }
        }
    }

    private fun todayDateString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun isAliveUi(): Boolean = isAdded && view != null && activity?.isFinishing != true

    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val MENU_REFRESH = 2001
        private const val MENU_EXPORT = 2002
    }
}
