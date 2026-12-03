/*
 * HyperTool: 去掉小米安装器「风险提示：当前网络环境不佳，无法进行联网检测…」弹窗
 *
 * 反编译 com.miui.packageinstaller 5.5.5.0 逐方法核验（dexdump）：
 * - 文案「当前网络环境不佳，无法进行联网检测，安装环境存在风险…」= LK2/k.P2
 *   (= string/install_hint_network_error_msg)
 * - 该提示卡是 FullSafeInstallHintViewObject，由 s2.b.u(CloudParams, ApkInfo):J2/b
 *   依次尝试 w()/z()/o()/q()/y()/A() 生成（q() 内引用 LK2/k.P2）；
 *   s2.b.t(CloudParams):FullSafeInstallHintViewObject 是另一处同类提示卡。
 * - 调用处 s2.b.r(...) 里 u()/t() 返回值都有 if-eqz null 检查，hook 返回 null 安全。
 * hook u() 和 t() 返回 null => 不生成任何安全守护/网络风险提示卡 => 弹窗消失。
 */
package com.sevtinge.hyperceiler.libhook.rules.packageinstaller

import com.sevtinge.hyperceiler.common.log.XposedLog
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.lingqiqi5211.ezhooktool.core.findMethodOrNull
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHook

object DisableNetworkRiskTip : BaseHook() {
    override fun init() {
        try {
            findClass("s2.b")
                .findMethodOrNull { name("u") }
                ?.createHook { returnConstant(null) }
        } catch (t: Throwable) {
            XposedLog.e("DisableNetworkRiskTip", "u() hook failed", t)
        }
        try {
            findClass("s2.b")
                .findMethodOrNull { name("t") }
                ?.createHook { returnConstant(null) }
        } catch (t: Throwable) {
            XposedLog.e("DisableNetworkRiskTip", "t() hook failed", t)
        }
    }
}
