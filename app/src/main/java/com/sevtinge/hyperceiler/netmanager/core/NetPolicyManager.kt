package com.sevtinge.hyperceiler.netmanager.core

import android.content.Context

/**
 * 轻量系统网络策略管理器：
 * - 防运营商热点共享检测（TTL 固定）：挂在 mangle POSTROUTING 尾部专属链 HYPERTOOL_NET_TTL，
 *   仅匹配移动数据出口（rmnet_data+ / ccmni+），开启前探测内核 xt_HL 支持情况；
 * - 消除 Wi-Fi 感叹号：读写 settings global captive_portal_mode，支持备份并还原开启前原值。
 */
object NetPolicyManager {

    const val CHAIN_TTL = "HYPERTOOL_NET_TTL"
    const val DEFAULT_TTL_VALUE = 64

    private const val PREF_NAME = "hypertool_net_policy_store"
    private const val KEY_TTL_VALUE = "ttl_target_value"
    private const val KEY_CAPTIVE_BACKUP = "captive_portal_mode_backup"

    data class PolicyStatus(
        val ttlEnabled: Boolean = false,
        val ttlValue: Int = DEFAULT_TTL_VALUE,
        val ttlRulesRaw: String = "",
        val captiveDisabled: Boolean = false,
        val captiveCurrentValue: String = "1"
    )

    data class PolicyActionResult(
        val ok: Boolean,
        val message: String,
        val supported: Boolean = true,
        val status: PolicyStatus
    )

    fun getSavedTtlValue(context: Context): Int {
        val v = prefs(context).getInt(KEY_TTL_VALUE, DEFAULT_TTL_VALUE)
        return if (v == 65) 65 else 64
    }

    fun saveTtlValue(context: Context, value: Int): Int {
        val clean = if (value == 65) 65 else 64
        prefs(context).edit().putInt(KEY_TTL_VALUE, clean).apply()
        return clean
    }

    fun queryPolicyStatusAsync(context: Context, callback: (PolicyStatus) -> Unit) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = { queryPolicyStatusSync(appCtx) },
            onComplete = callback
        )
    }

    fun setTtlFixAsync(
        context: Context,
        enable: Boolean,
        ttlValue: Int = getSavedTtlValue(context),
        callback: (PolicyActionResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        val targetTtl = saveTtlValue(appCtx, ttlValue)
        NetRootShell.runSerialAsync(
            task = { setTtlFixSync(appCtx, enable, targetTtl) },
            onComplete = callback
        )
    }

    fun setCaptivePortalDisabledAsync(
        context: Context,
        disable: Boolean,
        callback: (PolicyActionResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = { setCaptivePortalDisabledSync(appCtx, disable) },
            onComplete = callback
        )
    }

    fun queryPolicyStatusSync(context: Context): PolicyStatus {
        val savedTtl = getSavedTtlValue(context)
        val cmd = """
            echo "===POST_JUMP==="
            iptables -t mangle -S POSTROUTING 2>/dev/null | grep -F "$CHAIN_TTL" || true
            echo "===TTL_CHAIN==="
            iptables -t mangle -S $CHAIN_TTL 2>/dev/null || true
            echo "===CAPTIVE==="
            settings get global captive_portal_mode 2>/dev/null || echo "1"
        """.trimIndent()
        val res = NetRootShell.execSync(cmd)
        val postJump = extractSection(res.stdout, "POST_JUMP").trim()
        val ttlChain = extractSection(res.stdout, "TTL_CHAIN").trim()
        val captiveRaw = extractSection(res.stdout, "CAPTIVE").trim().ifBlank { "1" }

        val ttlEnabled = postJump.isNotEmpty() && ttlChain.contains("--ttl-set")
        val parsedTtl = Regex("--ttl-set\\s+(\\d+)").find(ttlChain)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val effectiveTtl = if (parsedTtl == 65 || parsedTtl == 64) parsedTtl else savedTtl
        val captiveDisabled = captiveRaw == "0"

        return PolicyStatus(
            ttlEnabled = ttlEnabled,
            ttlValue = effectiveTtl,
            ttlRulesRaw = ttlChain,
            captiveDisabled = captiveDisabled,
            captiveCurrentValue = captiveRaw
        )
    }

    fun clearTtlChainSync() {
        val cmd = """
            while iptables -t mangle -D POSTROUTING -j $CHAIN_TTL 2>/dev/null; do :; done
            iptables -t mangle -F $CHAIN_TTL 2>/dev/null || true
            iptables -t mangle -X $CHAIN_TTL 2>/dev/null || true
        """.trimIndent()
        NetRootShell.execSync(cmd)
    }

    fun restoreCaptivePortalSync(context: Context): Boolean {
        val backup = prefs(context).getString(KEY_CAPTIVE_BACKUP, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != "null" && it != "0" }
            ?: "1"
        val res = NetRootShell.execSync("settings put global captive_portal_mode ${NetRootShell.shellQuote(backup)}")
        if (res.isSuccess) {
            prefs(context).edit().remove(KEY_CAPTIVE_BACKUP).apply()
        }
        return res.isSuccess
    }

    private fun setTtlFixSync(context: Context, enable: Boolean, ttlValue: Int): PolicyActionResult {
        clearTtlChainSync()
        if (!enable) {
            return PolicyActionResult(
                ok = true,
                message = "已关闭防热点共享检测",
                supported = true,
                status = queryPolicyStatusSync(context)
            )
        }

        // 先探测内核 xt_HL（TTL 目标）支持情况，并在 mangle POSTROUTING 尾部挂载以避开 Surfing
        val applyCmd = """
            iptables -t mangle -N $CHAIN_TTL 2>/dev/null || true
            iptables -t mangle -F $CHAIN_TTL &&
            iptables -t mangle -A $CHAIN_TTL -o rmnet_data+ -j TTL --ttl-set $ttlValue &&
            iptables -t mangle -A $CHAIN_TTL -o ccmni+ -j TTL --ttl-set $ttlValue &&
            iptables -t mangle -A POSTROUTING -j $CHAIN_TTL
        """.trimIndent()
        val res = NetRootShell.execSync(applyCmd)
        if (!res.isSuccess) {
            clearTtlChainSync()
            val errLower = res.stderr.lowercase()
            val unsupported = errLower.contains("no chain/target/match") ||
                errLower.contains("unknown") ||
                errLower.contains("couldn't load target") ||
                errLower.contains("not supported") ||
                res.stderr.isBlank()
            val msg = if (unsupported) {
                "当前内核不支持 TTL 修改（未启用 xt_HL）"
            } else {
                "启用 TTL 固定失败：${res.stderr}"
            }
            return PolicyActionResult(
                ok = false,
                message = msg,
                supported = !unsupported,
                status = queryPolicyStatusSync(context)
            )
        }
        return PolicyActionResult(
            ok = true,
            message = "已开启防热点共享检测（TTL=$ttlValue）",
            supported = true,
            status = queryPolicyStatusSync(context)
        )
    }

    private fun setCaptivePortalDisabledSync(context: Context, disable: Boolean): PolicyActionResult {
        if (disable) {
            val curRes = NetRootShell.execSync("settings get global captive_portal_mode 2>/dev/null")
            val curVal = curRes.stdout.trim()
            if (!prefs(context).contains(KEY_CAPTIVE_BACKUP) && curVal.isNotEmpty() && curVal != "null" && curVal != "0") {
                prefs(context).edit().putString(KEY_CAPTIVE_BACKUP, curVal).apply()
            }
            val putRes = NetRootShell.execSync("settings put global captive_portal_mode 0")
            val status = queryPolicyStatusSync(context)
            return if (putRes.isSuccess) {
                PolicyActionResult(true, "已关闭 Wi-Fi 连通性探测（消除感叹号）", true, status)
            } else {
                PolicyActionResult(false, "设置失败：${putRes.stderr}", true, status)
            }
        } else {
            val ok = restoreCaptivePortalSync(context)
            val status = queryPolicyStatusSync(context)
            return if (ok) {
                PolicyActionResult(true, "已恢复系统默认连通性探测", true, status)
            } else {
                PolicyActionResult(false, "恢复系统默认失败", true, status)
            }
        }
    }

    private fun extractSection(output: String, key: String): String {
        val marker = "===$key==="
        val lines = output.lines()
        val sb = StringBuilder()
        var inSection = false
        for (line in lines) {
            if (line.startsWith("===") && line.endsWith("===")) {
                if (inSection) break
                if (line == marker) inSection = true
            } else if (inSection) {
                sb.append(line).append('\n')
            }
        }
        return sb.toString()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
}
