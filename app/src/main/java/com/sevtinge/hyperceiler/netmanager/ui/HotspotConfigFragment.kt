package com.sevtinge.hyperceiler.netmanager.ui

import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.SwitchPreference
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.dashboard.SettingsPreferenceFragment
import com.sevtinge.hyperceiler.netmanager.core.NetHookBridge
import fan.appcompat.app.AlertDialog
import fan.preference.DropDownPreference

/**
 * 开机自动启动热点策略配置页：
 * - 写入 PrefsBridge，供 system_server 在下次开机时读取；
 * - 展示最近一次开机自启触发日志。
 */
class HotspotConfigFragment : SettingsPreferenceFragment() {

    private var prefBootEnable: SwitchPreference? = null
    private var prefBootMode: DropDownPreference? = null
    private var prefBootDelay: Preference? = null
    private var prefSkipWifi: SwitchPreference? = null
    private var prefSkipNoMobile: SwitchPreference? = null
    private var prefSkipLowBattery: SwitchPreference? = null
    private var prefBootLastLog: Preference? = null

    private var isLoading = false

    override fun getPreferenceScreenResId(): Int = R.xml.prefs_hotspot_config

    override fun initPrefs() {
        setTitle(R.string.net_mgr_entry_hotspot_cfg_title)

        prefBootEnable = findPreference("net_pref_boot_enable")
        prefBootMode = findPreference("net_pref_boot_mode")
        prefBootDelay = findPreference("net_pref_boot_delay")
        prefSkipWifi = findPreference("net_pref_skip_wifi")
        prefSkipNoMobile = findPreference("net_pref_skip_no_mobile")
        prefSkipLowBattery = findPreference("net_pref_skip_low_battery")
        prefBootLastLog = findPreference("net_pref_boot_last_log")

        renderBootPrefs()
        bindBootListeners()
        loadHookSnapshot()
    }

    private fun renderBootPrefs() {
        isLoading = true
        prefBootEnable?.isChecked = NetHookBridge.isBootHotspotEnabled()
        val mode = NetHookBridge.getBootHotspotMode()
        prefBootMode?.value = mode
        prefBootMode?.summary = if (mode == "immediate") "开机即开（BOOT_COMPLETED）" else "首次解锁后开（USER_UNLOCKED）"
        prefBootDelay?.summary = "${NetHookBridge.getBootHotspotDelaySec()} 秒（建议 ≥ 15 秒，避让 Surfing 启动）"
        prefSkipWifi?.isChecked = NetHookBridge.isSkipWifi()
        prefSkipNoMobile?.isChecked = NetHookBridge.isSkipNoMobile()
        prefSkipLowBattery?.isChecked = NetHookBridge.isSkipLowBattery()
        isLoading = false
    }

    private fun bindBootListeners() {
        prefBootEnable?.setOnPreferenceChangeListener { _, newValue ->
            if (isLoading) return@setOnPreferenceChangeListener true
            NetHookBridge.setBootHotspotEnabled(newValue as? Boolean ?: false)
            true
        }

        prefBootMode?.setOnPreferenceChangeListener { _, newValue ->
            if (isLoading) return@setOnPreferenceChangeListener true
            val mode = newValue?.toString() ?: "after_unlock"
            NetHookBridge.setBootHotspotMode(mode)
            prefBootMode?.summary = if (mode == "immediate") "开机即开（BOOT_COMPLETED）" else "首次解锁后开（USER_UNLOCKED）"
            true
        }

        prefBootDelay?.setOnPreferenceClickListener {
            val cur = NetHookBridge.getBootHotspotDelaySec().toString()
            showInputDialog(
                title = "启动延迟（0 ~ 120 秒）",
                initial = cur,
                inputType = InputType.TYPE_CLASS_NUMBER
            ) { text ->
                val sec = text.toIntOrNull()
                if (sec == null || sec !in 0..120) {
                    showToast("请输入 0 ~ 120 之间的整数")
                    return@showInputDialog
                }
                NetHookBridge.setBootHotspotDelaySec(sec)
                prefBootDelay?.summary = "$sec 秒（建议 ≥ 15 秒，避让 Surfing 启动）"
            }
            true
        }

        prefSkipWifi?.setOnPreferenceChangeListener { _, newValue ->
            if (!isLoading) NetHookBridge.setSkipWifi(newValue as? Boolean ?: true)
            true
        }

        prefSkipNoMobile?.setOnPreferenceChangeListener { _, newValue ->
            if (!isLoading) NetHookBridge.setSkipNoMobile(newValue as? Boolean ?: true)
            true
        }

        prefSkipLowBattery?.setOnPreferenceChangeListener { _, newValue ->
            if (!isLoading) NetHookBridge.setSkipLowBattery(newValue as? Boolean ?: true)
            true
        }
    }

    private fun loadHookSnapshot() {
        val ctx = context ?: return
        NetHookBridge.querySnapshotAsync(ctx) { snap ->
            if (!isAdded) return@querySnapshotAsync
            if (!snap.hookActive) {
                prefBootLastLog?.summary = "系统框架 Hook 未激活（请勾选作用域并重启手机）"
                return@querySnapshotAsync
            }
            val timePrefix = if (snap.lastBootTime.isNotBlank()) "${snap.lastBootTime}\n" else ""
            prefBootLastLog?.summary = "$timePrefix${snap.lastBootResult}"
        }
    }

    private fun showInputDialog(
        title: String,
        initial: String,
        inputType: Int,
        onConfirm: (String) -> Unit
    ) {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            this.inputType = inputType
            setText(initial)
            setSelection(text.length)
        }
        val dp16 = (16 * ctx.resources.displayMetrics.density).toInt()
        val dp8 = (8 * ctx.resources.displayMetrics.density).toInt()
        val container = FrameLayout(ctx).apply {
            setPadding(dp16, dp8, dp16, dp8)
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                onConfirm(input.text?.toString().orEmpty())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }
}
