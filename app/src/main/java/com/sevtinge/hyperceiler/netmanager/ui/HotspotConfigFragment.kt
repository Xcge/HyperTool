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
            val timePrefix = if (snap.lastBootTime.isNotBlank()) "${snap.lastBootTime}\n" else ""
            prefBootLastLog?.summary = "$timePrefix${snap.lastBootResult}"
        }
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
