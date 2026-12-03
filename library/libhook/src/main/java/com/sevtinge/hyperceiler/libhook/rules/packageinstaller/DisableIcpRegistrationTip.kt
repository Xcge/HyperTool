/*
 * HyperTool: 去掉小米安装器的 ICP 备案提示弹窗
 * 经反编译 com.miui.packageinstaller 5.5.5.0 确认：
 *   com.miui.packageInstaller.model.CloudParams 里三个 ()Z 方法控制备案弹窗：
 *     isNewUnregistered()        -> registrationStatus==2/3 && useRegistrationPop && !useSystemAppRules
 *     isUnrecorded()             -> registrationStatus==2/3 && registrationTip!=null && useRegistrationPop
 *     isProhibitInstalling()     -> installNotAllow || registrationRestrictStatus==1
 * 三者均 hook 返回 false 即可彻底关闭「未查询到此应用的 ICP 备案信息」弹窗与安装限制。
 */
package com.sevtinge.hyperceiler.libhook.rules.packageinstaller

import com.sevtinge.hyperceiler.common.log.XposedLog
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.lingqiqi5211.ezhooktool.core.findAllMethods
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHook

object DisableIcpRegistrationTip : BaseHook() {
    override fun init() {
        try {
            findClass("com.miui.packageInstaller.model.CloudParams").findAllMethods {
                name("isNewUnregistered")
            }.forEach { it.createHook { returnConstant(false) } }

            findClass("com.miui.packageInstaller.model.CloudParams").findAllMethods {
                name("isUnrecorded")
            }.forEach { it.createHook { returnConstant(false) } }

            findClass("com.miui.packageInstaller.model.CloudParams").findAllMethods {
                name("isProhibitInstalling")
            }.forEach { it.createHook { returnConstant(false) } }
        } catch (t: Throwable) {
            XposedLog.e("DisableIcpRegistrationTip", "hook failed", t)
        }
    }
}
