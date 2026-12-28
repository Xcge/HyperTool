package com.sevtinge.hyperceiler.stepmodifier.ui

import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.preference.Preference
import androidx.preference.SwitchPreference
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.dashboard.SettingsPreferenceFragment
import com.sevtinge.hyperceiler.help.FeatureHelpCatalog
import com.sevtinge.hyperceiler.stepmodifier.data.StepRepository
import fan.appcompat.app.AlertDialog
import fan.preference.DropDownPreference

/**
 * 步数修改核心配置页（一期高频核心项）：
 * - 全部配置由 /data/adb/hypertool/step_modifier/data/step_modifier.conf 托管；
 * - 修改即调用 nibu_web.sh save 并触发 USR1 热生效；
 * - 按「配速模式」与「随机步数」动态显隐对应子项。
 */
class StepModifierConfigFragment : SettingsPreferenceFragment() {

    private var prefPaceMode: DropDownPreference? = null
    private var prefRandomEnable: SwitchPreference? = null
    private var prefRandomMin: Preference? = null
    private var prefRandomMax: Preference? = null
    private var prefFixedSteps: Preference? = null

    private var prefFollowMult: Preference? = null
    private var prefFollowTarget: Preference? = null

    private var prefStopTarget: Preference? = null
    private var prefItemInterval: Preference? = null
    private var prefWriteInterval: Preference? = null

    private var prefActiveStart: Preference? = null
    private var prefActiveEnd: Preference? = null
    private var prefAutoRestart: SwitchPreference? = null
    private var prefScreenMerge: SwitchPreference? = null
    private var prefMergeWrite: SwitchPreference? = null
    private var prefKeepLog: SwitchPreference? = null

    private val currentConfig = LinkedHashMap<String, String>()
    private var isLoading = false

    override fun getPreferenceScreenResId(): Int = R.xml.prefs_step_modifier_config

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(Menu.NONE, 1090, Menu.NONE, "功能帮助")
                        .setIcon(com.sevtinge.hyperceiler.core.R.drawable.ic_help_outline)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    if (menuItem.itemId == 1090) {
                        context?.let { FeatureHelpCatalog.openHelpCenter(it, "步数修改") }
                        return true
                    }
                    return false
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED
        )
    }

    override fun initPrefs() {
        setTitle(R.string.step_modifier_config_title)

        prefPaceMode = findPreference("step_cfg_pace_mode")
        prefRandomEnable = findPreference("step_cfg_random_enable")
        prefRandomMin = findPreference("step_cfg_random_min")
        prefRandomMax = findPreference("step_cfg_random_max")
        prefFixedSteps = findPreference("step_cfg_fixed_steps")

        prefFollowMult = findPreference("step_cfg_follow_mult")
        prefFollowTarget = findPreference("step_cfg_follow_target")

        prefStopTarget = findPreference("step_cfg_stop_target")
        prefItemInterval = findPreference("step_cfg_item_interval")
        prefWriteInterval = findPreference("step_cfg_write_interval")

        prefActiveStart = findPreference("step_cfg_active_start")
        prefActiveEnd = findPreference("step_cfg_active_end")
        prefAutoRestart = findPreference("step_cfg_auto_restart_midnight")
        prefScreenMerge = findPreference("step_cfg_screen_off_merge")
        prefMergeWrite = findPreference("step_cfg_merge_write")
        prefKeepLog = findPreference("step_cfg_keep_log")

        bindListeners()
        loadConfig()
    }

    private fun bindListeners() {
        prefPaceMode?.setOnPreferenceChangeListener { _, newValue ->
            if (isLoading) return@setOnPreferenceChangeListener true
            val mode = newValue?.toString() ?: "手动"
            saveSingle("配速模式", mode) { ok ->
                if (ok) {
                    currentConfig["配速模式"] = mode
                    renderValues()
                    updateVisibility()
                }
            }
            false
        }

        prefRandomEnable?.setOnPreferenceChangeListener { _, newValue ->
            if (isLoading) return@setOnPreferenceChangeListener true
            val checked = newValue as? Boolean ?: true
            val v = if (checked) "开启" else "关闭"
            saveSingle("随机步数", v) { ok ->
                if (ok) {
                    currentConfig["随机步数"] = v
                    prefRandomEnable?.isChecked = checked
                    updateVisibility()
                }
            }
            false
        }

        bindNumberPref(prefRandomMin, "A随机步数", "随机步数下限 (A)", 1, 10000, "10")
        bindNumberPref(prefRandomMax, "B随机步数", "随机步数上限 (B)", 1, 10000, "118")
        bindNumberPref(prefFixedSteps, "固定步数", "固定步数", 1, 10000, "1")
        bindNumberPref(prefFollowMult, "真实步数倍数", "真实步数倍数（1 ~ 100）", 1, 100, "2")
        bindNumberPref(prefFollowTarget, "倍数模式目标步数", "倍数模式目标步数", 100, 1_000_000, "50000")
        bindNumberPref(prefStopTarget, "步数到达多少停止运行", "每日停止目标步数", 100, 1_000_000, "38888")
        bindNumberPref(prefItemInterval, "每条间隔", "每条间隔（秒）", 5, 3600, "60")
        bindNumberPref(prefWriteInterval, "写入间隔", "写入间隔（秒，5 ~ 21600）", 5, 21600, "60")

        bindTimePref(prefActiveStart, "活跃开始时间", "活跃开始时间（HH:MM）", "07:30")
        bindTimePref(prefActiveEnd, "活跃结束时间", "活跃结束时间（HH:MM）", "22:30")

        bindSwitchPref(prefAutoRestart, "24点过后是否自动重新运行", "是", "否")
        bindSwitchPref(prefScreenMerge, "息屏合并补写", "开启", "关闭")
        bindSwitchPref(prefMergeWrite, "合并写入", "开启", "关闭")
        bindSwitchPref(prefKeepLog, "是否保留日志", "保留", "不保留")
    }

    private fun bindSwitchPref(
        pref: SwitchPreference?,
        confKey: String,
        onValue: String,
        offValue: String
    ) {
        pref?.setOnPreferenceChangeListener { _, newValue ->
            if (isLoading) return@setOnPreferenceChangeListener true
            val checked = newValue as? Boolean ?: false
            val v = if (checked) onValue else offValue
            saveSingle(confKey, v) { ok ->
                if (ok) {
                    currentConfig[confKey] = v
                    pref.isChecked = checked
                }
            }
            false
        }
    }

    private fun bindNumberPref(
        pref: Preference?,
        confKey: String,
        dialogTitle: String,
        min: Int,
        max: Int,
        defaultVal: String
    ) {
        pref?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener true
            val cur = currentConfig[confKey].orEmpty().ifBlank { defaultVal }
            val input = EditText(ctx).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(cur)
                setSelection(text.length)
            }
            AlertDialog.Builder(ctx)
                .setTitle(dialogTitle)
                .setView(wrapDialogInput(input))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val num = input.text?.toString()?.trim()?.toIntOrNull()
                    if (num == null || num !in min..max) {
                        showToast("请输入 $min ~ $max 之间的整数")
                        return@setPositiveButton
                    }
                    val v = num.toString()
                    saveSingle(confKey, v) { ok ->
                        if (ok) {
                            currentConfig[confKey] = v
                            renderValues()
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
    }

    private fun bindTimePref(
        pref: Preference?,
        confKey: String,
        dialogTitle: String,
        defaultVal: String
    ) {
        pref?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener true
            val cur = currentConfig[confKey].orEmpty().ifBlank { defaultVal }
            val input = EditText(ctx).apply {
                inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
                hint = "例如 07:30"
                setText(cur)
                setSelection(text.length)
            }
            AlertDialog.Builder(ctx)
                .setTitle(dialogTitle)
                .setView(wrapDialogInput(input))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val raw = input.text?.toString()?.trim().orEmpty()
                    if (!TIME_REGEX.matches(raw)) {
                        showToast("时间格式无效，请使用 HH:MM（如 07:30）")
                        return@setPositiveButton
                    }
                    saveSingle(confKey, raw) { ok ->
                        if (ok) {
                            currentConfig[confKey] = raw
                            renderValues()
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
    }

    private fun loadConfig() {
        isLoading = true
        StepRepository.getConfigAsync { cfg, err ->
            if (!isAdded) return@getConfigAsync
            isLoading = false
            if (cfg != null) {
                currentConfig.clear()
                currentConfig.putAll(cfg)
                renderValues()
                updateVisibility()
            } else {
                showToast(err ?: "读取配置失败")
            }
        }
    }

    private fun saveSingle(key: String, value: String, onDone: (Boolean) -> Unit) {
        StepRepository.saveConfigAsync(mapOf(key to value)) { res ->
            if (!isAdded) return@saveConfigAsync
            if (res.ok) {
                onDone(true)
            } else {
                showToast(res.message.ifBlank { "保存失败" })
                onDone(false)
            }
        }
    }

    private fun renderValues() {
        isLoading = true
        val pace = normalizePace(currentConfig["配速模式"])
        prefPaceMode?.value = pace
        prefPaceMode?.summary = when (pace) {
            "倍数跟随" -> "倍数跟随（真实步数 × 倍数）"
            "自动" -> "自动配速"
            else -> "手动（固定 / 随机区间）"
        }

        val randOn = isOn(currentConfig["随机步数"], defaultOn = true)
        prefRandomEnable?.isChecked = randOn
        prefRandomMin?.summary = "${currentConfig["A随机步数"].orEmpty().ifBlank { "10" }} 步"
        prefRandomMax?.summary = "${currentConfig["B随机步数"].orEmpty().ifBlank { "118" }} 步"
        prefFixedSteps?.summary = "${currentConfig["固定步数"].orEmpty().ifBlank { "1" }} 步"

        prefFollowMult?.summary = "${currentConfig["真实步数倍数"].orEmpty().ifBlank { "2" }} 倍"
        prefFollowTarget?.summary = "${currentConfig["倍数模式目标步数"].orEmpty().ifBlank { "50000" }} 步"

        prefStopTarget?.summary = "${currentConfig["步数到达多少停止运行"].orEmpty().ifBlank { "38888" }} 步"
        prefItemInterval?.summary = "${currentConfig["每条间隔"].orEmpty().ifBlank { "60" }} 秒"
        prefWriteInterval?.summary = "${currentConfig["写入间隔"].orEmpty().ifBlank { "60" }} 秒"

        prefActiveStart?.summary = currentConfig["活跃开始时间"].orEmpty().ifBlank { "07:30" }
        prefActiveEnd?.summary = currentConfig["活跃结束时间"].orEmpty().ifBlank { "22:30" }

        prefAutoRestart?.isChecked = isOn(currentConfig["24点过后是否自动重新运行"], defaultOn = true)
        prefScreenMerge?.isChecked = isOn(currentConfig["息屏合并补写"], defaultOn = true)
        prefMergeWrite?.isChecked = isOn(currentConfig["合并写入"], defaultOn = true)
        prefKeepLog?.isChecked = currentConfig["是否保留日志"] != "不保留"
        isLoading = false
    }

    private fun updateVisibility() {
        val pace = normalizePace(currentConfig["配速模式"])
        val randOn = isOn(currentConfig["随机步数"], defaultOn = true)

        val isManual = pace == "手动"
        val isFollow = pace == "倍数跟随"

        prefRandomEnable?.isVisible = isManual
        prefRandomMin?.isVisible = isManual && randOn
        prefRandomMax?.isVisible = isManual && randOn
        prefFixedSteps?.isVisible = isManual && !randOn

        prefFollowMult?.isVisible = isFollow
        prefFollowTarget?.isVisible = isFollow
        prefStopTarget?.isVisible = !isFollow
    }

    private fun normalizePace(raw: String?): String = when (raw?.trim()) {
        "倍数", "倍数跟随", "倍数模式", "follow", "multiple" -> "倍数跟随"
        "自动", "auto", "智能" -> "自动"
        else -> "手动"
    }

    private fun isOn(raw: String?, defaultOn: Boolean): Boolean {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty()) return defaultOn
        return when (v.lowercase()) {
            "开启", "是", "开", "on", "1", "保留" -> true
            "关闭", "否", "关", "off", "0", "不保留" -> false
            else -> defaultOn
        }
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

    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private val TIME_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
    }
}
