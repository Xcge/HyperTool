package com.sevtinge.hyperceiler.netmanager.core

import android.content.Context
import android.content.pm.PackageManager
import com.sevtinge.hyperceiler.netmanager.data.AppFirewallStore
import java.util.Locale

/**
 * 轻量应用联网控制（UID 防火墙）：
 * - 全部规则隔离在 filter 表 OUTPUT 头部唯一跳转的专属链 HYPERTOOL_NET_APP_FW；
 * - 绝不触碰 mangle / nat / mark 与 Surfing 代理链路；
 * - 内置硬编码防误锁白名单（root/system、HyperTool 自身与代理核心应用）。
 */
object AppFirewallManager {

    const val CHAIN_APP_FW = "HYPERTOOL_NET_APP_FW"
    private const val SELF_PACKAGE = "com.xc.hypertool"

    private val PROTECTED_EXACT_PACKAGES = setOf(
        SELF_PACKAGE,
        "android",
        "com.android.systemui",
        "com.android.phone",
        "com.android.providers.telephony",
        "com.miui.securitycenter"
    )

    private val PROTECTED_KEYWORDS = listOf(
        "surfing",
        "clash",
        "mihomo",
        "singbox",
        "sing_box",
        "v2ray",
        "nekobox",
        "flclash"
    )

    data class FirewallStatus(
        val activeChain: Boolean = false,
        val restrictedCount: Int = 0,
        val rulesRaw: String = ""
    )

    data class ActionResult(
        val ok: Boolean,
        val message: String,
        val restrictedCount: Int
    )

    /**
     * 硬编码保护白名单校验：
     * - uid <= 1000（root/system）不可阻断；
     * - HyperTool 自身、关键系统通信包及代理核心包不可阻断。
     */
    fun isProtectedTarget(uid: Int, packageName: String): Boolean {
        if (uid <= 1000) return true
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        if (pkg.isEmpty()) return true
        if (PROTECTED_EXACT_PACKAGES.contains(pkg)) return true
        if (PROTECTED_KEYWORDS.any { pkg.contains(it) }) return true
        return false
    }

    fun applyAppRuleAsync(
        context: Context,
        packageName: String,
        uid: Int,
        blockWifi: Boolean,
        blockMobile: Boolean,
        callback: (ActionResult) -> Unit
    ) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = { applyAppRuleSync(appCtx, packageName, uid, blockWifi, blockMobile) },
            onComplete = callback
        )
    }

    fun syncAllRulesAsync(context: Context, callback: (ActionResult) -> Unit) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = { rebuildChainFromStoreSync(appCtx) },
            onComplete = callback
        )
    }

    fun clearAllAsync(context: Context, callback: (ActionResult) -> Unit) {
        val appCtx = context.applicationContext
        NetRootShell.runSerialAsync(
            task = {
                clearAllSync(appCtx)
                ActionResult(true, "已恢复全部应用联网权限", 0)
            },
            onComplete = callback
        )
    }

    fun clearAllSync(context: Context) {
        AppFirewallStore.clearAllRules(context)
        clearFirewallChainSync()
    }

    fun queryStatusSync(context: Context): FirewallStatus {
        val savedCount = AppFirewallStore.countRestricted(context)
        val cmd = """
            echo "===OUT_JUMP==="
            iptables -t filter -S OUTPUT 2>/dev/null | grep -F "$CHAIN_APP_FW" || true
            echo "===FW_CHAIN==="
            iptables -t filter -S $CHAIN_APP_FW 2>/dev/null || true
        """.trimIndent()
        val res = NetRootShell.execSync(cmd)
        val outJump = extractSection(res.stdout, "OUT_JUMP").trim()
        val fwChain = extractSection(res.stdout, "FW_CHAIN").trim()
        val active = outJump.isNotEmpty() && fwChain.contains("-A $CHAIN_APP_FW")
        return FirewallStatus(
            activeChain = active,
            restrictedCount = savedCount,
            rulesRaw = fwChain
        )
    }

    private fun applyAppRuleSync(
        context: Context,
        packageName: String,
        uid: Int,
        blockWifi: Boolean,
        blockMobile: Boolean
    ): ActionResult {
        if ((blockWifi || blockMobile) && isProtectedTarget(uid, packageName)) {
            return ActionResult(
                ok = false,
                message = "该应用属于系统或代理保护白名单，禁止断网",
                restrictedCount = AppFirewallStore.countRestricted(context)
            )
        }
        val prev = AppFirewallStore.getRule(context, packageName)
        AppFirewallStore.setRule(
            context,
            AppFirewallStore.AppRule(
                packageName = packageName,
                uid = uid,
                blockWifi = blockWifi,
                blockMobile = blockMobile
            )
        )
        val res = rebuildChainFromStoreSync(context)
        if (!res.ok) {
            // 下发失败时回滚本地存储
            if (prev != null) {
                AppFirewallStore.setRule(context, prev)
            } else {
                AppFirewallStore.removeRule(context, packageName)
            }
            return res.copy(restrictedCount = AppFirewallStore.countRestricted(context))
        }
        return res
    }

    private fun rebuildChainFromStoreSync(context: Context): ActionResult {
        val rawRules = AppFirewallStore.getAllRules(context)
        val pm = context.packageManager
        val activeRules = mutableListOf<AppFirewallStore.AppRule>()

        for ((pkg, rule) in rawRules) {
            val resolvedUid = resolveUidOrFallback(pm, pkg, rule.uid)
            if (resolvedUid <= 0) continue
            if (isProtectedTarget(resolvedUid, pkg)) continue
            if (rule.isRestricted) {
                activeRules.add(rule.copy(uid = resolvedUid))
            }
        }

        clearFirewallChainSync()
        if (activeRules.isEmpty()) {
            return ActionResult(true, "已放行全部应用", 0)
        }

        val v4Script = buildApplyScript("iptables", activeRules)
        val v4Res = NetRootShell.execSync(v4Script)
        if (!v4Res.isSuccess) {
            clearFirewallChainSync()
            return ActionResult(
                ok = false,
                message = "下发应用防火墙规则失败：${v4Res.stderr.ifBlank { "exit=${v4Res.exitCode}" }}",
                restrictedCount = activeRules.size
            )
        }

        // IPv6 尽力同步（部分精简内核若无 ip6tables owner 模块不影响 IPv4 成功）
        val v6Script = buildApplyScript("ip6tables", activeRules)
        NetRootShell.execSync(v6Script)

        return ActionResult(true, "已生效 ${activeRules.size} 个应用限制", activeRules.size)
    }

    private fun buildApplyScript(bin: String, rules: List<AppFirewallStore.AppRule>): String {
        val sb = StringBuilder()
        sb.append("$bin -t filter -N $CHAIN_APP_FW 2>/dev/null || true; ")
        sb.append("$bin -t filter -F $CHAIN_APP_FW")
        for (r in rules) {
            val uid = r.uid
            when {
                r.blockWifi && r.blockMobile -> {
                    // 双禁直接按 UID 阻断非 lo 出口（TUN 模式下同样 100% 生效）
                    sb.append(" && $bin -t filter -A $CHAIN_APP_FW -m owner --uid-owner $uid ! -o lo -j REJECT")
                }
                r.blockWifi -> {
                    sb.append(" && $bin -t filter -A $CHAIN_APP_FW -m owner --uid-owner $uid -o wlan+ -j REJECT")
                }
                r.blockMobile -> {
                    sb.append(" && $bin -t filter -A $CHAIN_APP_FW -m owner --uid-owner $uid -o rmnet_data+ -j REJECT")
                    sb.append(" && $bin -t filter -A $CHAIN_APP_FW -m owner --uid-owner $uid -o ccmni+ -j REJECT")
                }
            }
        }
        sb.append(" && $bin -t filter -I OUTPUT 1 -j $CHAIN_APP_FW")
        return sb.toString()
    }

    private fun clearFirewallChainSync() {
        val cmd = """
            for BIN in iptables ip6tables; do
                while ${'$'}BIN -t filter -D OUTPUT -j $CHAIN_APP_FW 2>/dev/null; do :; done
                ${'$'}BIN -t filter -F $CHAIN_APP_FW 2>/dev/null || true
                ${'$'}BIN -t filter -X $CHAIN_APP_FW 2>/dev/null || true
            done
        """.trimIndent()
        NetRootShell.execSync(cmd)
    }

    private fun resolveUidOrFallback(pm: PackageManager, packageName: String, fallbackUid: Int): Int {
        return try {
            pm.getApplicationInfo(packageName, 0).uid
        } catch (_: Throwable) {
            fallbackUid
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
}
