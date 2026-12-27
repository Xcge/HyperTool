package com.sevtinge.hyperceiler.netmanager.ui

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
import com.sevtinge.hyperceiler.netmanager.core.NetHookBridge
import fan.appcompat.app.AlertDialog
import fan.preference.DropDownPreference

/**
 * 热点与开机自启配置页：
 * - 固定热点网段与网关 IP（TetheringRequest.Builder.setStaticIpv4Addresses）；
 * - 开机自动启动热点策略与最近触发记录。
 */
class HotspotConfigFragment : SettingsPreferenceFragment() {

    private var prefStaticSubnetEnable: SwitchPreference? = null
    private var prefStaticSubnetCidr: Preference? = null
    private var prefBootEnable: SwitchPreference? = null
    private var prefBootMode: DropDownPreference? = null
    private var prefBootDelay: Preference? = null
    private var prefSkipWifi: SwitchPreference? = null
    private var prefSkipNoMobile: SwitchPreference? = null
    private var prefSkipLowBattery: SwitchPreference? = null
    private var prefBootLastLog: Preference? = null

    private var isLoading = false

    override fun getPreferenceScreenResId(): Int = R.xml.prefs_hotspot_config

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(Menu.NONE, 2090, Menu.NONE, "功能帮助")
                        .setIcon(com.sevtinge.hyperceiler.core.R.drawable.ic_help_outline)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    if (menuItem.itemId == 2090) {
                        context?.let { FeatureHelpCatalog.openHelpCenter(it, "网络管理") }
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
        setTitle(R.string.net_mgr_entry_hotspot_cfg_title)

        prefStaticSubnetEnable = findPreference("net_pref_static_subnet_enable")
        prefStaticSubnetCidr = findPreference("net_pref_static_subnet_cidr")
        prefBootEnable = findPreference("net_pref_boot_enable")
        prefBootMode = findPreference("net_pref_boot_mode")
        prefBootDelay = findPreference("net_pref_boot_delay")
        prefSkipWifi = findPreference("net_pref_skip_wifi")
        prefSkipNoMobile = findPreference("net_pref_skip_no_mobile")
        prefSkipLowBattery = findPreference("net_pref_skip_low_battery")
        prefBootLastLog = findPreference("net_pref_boot_last_log")

        renderPrefs()
        bindListeners()
        loadHookSnapshot()
    }

    private fun renderPrefs() {
        isLoading = true
        val staticOn = NetHookBridge.isStaticSubnetEnabled()
        prefStaticSubnetEnable?.isChecked = staticOn
        prefStaticSubnetCidr?.summary = NetHookBridge.getStaticSubnetCidr()
        prefStaticSubnetCidr?.isEnabled = staticOn

        prefBootEnable?.isChecked = NetHookBridge.isBootHotspotEnabled()
        val mode = NetHookBridge.getBootHotspotMode()
        prefBootMode?.value = mode
        prefBootMode?.summary = if (mode == "immediate") "开机即开" else "首次解锁后开"
        prefBootDelay?.summary = "${NetHookBridge.getBootHotspotDelaySec()} 秒"
        prefSkipWifi?.isChecked = NetHookBridge.isSkipWifi()
        prefSkipNoMobile?.isChecked = NetHookBridge.isSkipNoMobile()
        prefSkipLowBattery?.isChecked = NetHookBridge.isSkipLowBattery()
        isLoading = false
    }

    private fun bindListeners() {
        prefStaticSubnetEnable?.setOnPreferenceChangeListener { _, newValue ->
            if (isLoading) return@setOnPreferenceChangeListener true
            val enabled = newValue as? Boolean ?: false
            NetHookBridge.setStaticSubnetEnabled(enabled)
            prefStaticSubnetCidr?.isEnabled = enabled
            if (enabled) {
                showToast("已开启，下次启动热点生效")
            }
            true
        }

        prefStaticSubnetCidr?.setOnPreferenceClickListener {
            showInputDialog(
                title = "网关地址",
                hint = "如 192.168.43.1/24 或 10.10.0.1/24",
                initial = NetHookBridge.getStaticSubnetCidr(),
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            ) { text ->
                val normalized = NetHookBridge.normalizeAndValidateStaticSubnet(text)
                if (normalized == null) {
                    showToast("仅支持私网 /24 网关（如 192.168.43.1/24）")
                    return@showInputDialog
                }
                NetHookBridge.setStaticSubnetCidr(normalized)
                prefStaticSubnetCidr?.summary = normalized
                showToast("已保存，重启热点生效")
            }
            true
        }

        prefBootEnable?.setOnPreferenceChangeListener { _, newValue ->
            if (isLoading) return@setOnPreferenceChangeListener true
            NetHookBridge.setBootHotspotEnabled(newValue as? Boolean ?: false)
            true
        }

        prefBootMode?.setOnPreferenceChangeListener { _, newValue ->
            if (isLoading) return@setOnPreferenceChangeListener true
            val mode = newValue?.toString() ?: "after_unlock"
            NetHookBridge.setBootHotspotMode(mode)
            prefBootMode?.summary = if (mode == "immediate") "开机即开" else "首次解锁后开"
            true
        }

        prefBootDelay?.setOnPreferenceClickListener {
            val cur = NetHookBridge.getBootHotspotDelaySec().toString()
            showInputDialog(
                title = "启动延迟（0 ~ 120 秒）",
                hint = "建议 15 秒",
                initial = cur,
                inputType = InputType.TYPE_CLASS_NUMBER
            ) { text ->
                val sec = text.toIntOrNull()
                if (sec == null || sec !in 0..120) {
                    showToast("请输入 0 ~ 120 之间的整数")
                    return@showInputDialog
                }
                NetHookBridge.setBootHotspotDelaySec(sec)
                prefBootDelay?.summary = "$sec 秒"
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
                prefBootLastLog?.summary = "Hook 未激活"
                return@querySnapshotAsync
            }
            prefBootLastLog?.summary = formatBootTriggerRecord(snap.lastBootTime, snap.lastBootResult)
        }
    }

    /**
     * 精简触发记录：仅保留触发时间与触发方式（去除英文事件名、耗时与重试次数等调试细节）。
     */
    private fun formatBootTriggerRecord(lastBootTime: String, rawResult: String): String {
        val time = lastBootTime.trim()
        val result = rawResult.trim()
        if (result.isEmpty() || result == "尚未触发") {
            return "尚未触发"
        }
        val triggerWay = when {
            result.contains("USER_UNLOCKED", ignoreCase = true) -> "首次解锁后启动"
            result.contains("BOOT_COMPLETED", ignoreCase = true) -> "开机即启"
            result.contains("解锁前") -> "开机预启"
            result.contains("重载") -> "解锁后重载"
            result.startsWith("已跳过") -> {
                val reason = result.substringAfter("（", "").substringBefore("）", "")
                if (reason.isNotEmpty()) "已跳过（$reason）" else "已跳过"
            }
            result.contains("已处于开启") -> "已开启（跳过）"
            result.contains("开关已关闭") -> "已关闭（取消）"
            result.contains("失败") || result.contains("异常") -> "启动失败"
            else -> "已触发"
        }
        return if (time.isNotEmpty()) "$time · $triggerWay" else triggerWay
    }

    private fun showInputDialog(
        title: String,
        hint: String,
        initial: String,
        inputType: Int,
        onConfirm: (String) -> Unit
    ) {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            this.inputType = inputType
            this.hint = hint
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
