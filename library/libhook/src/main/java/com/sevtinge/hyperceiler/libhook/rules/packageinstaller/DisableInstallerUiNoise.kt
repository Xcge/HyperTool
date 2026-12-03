/*
 * HyperTool: 去掉小米安装器右上角「举报/设置」图标 + 取消安装后的商店推广卡
 *
 * 经反编译 com.miui.packageinstaller 5.5.5.0 逐方法核验（dexdump）：
 * 1. 右上角图标（老板截图"已取消安装"页 = t2.r Fragment）：
 *    t2.r.onCreateOptionsMenu(Landroid/view/Menu;)Z  inflate LK2/i.a
 *    (= menu/installer_prepare_right_title_bar，盾牌+齿轮)。after 里 menu.clear() 清掉。
 *    安装进度页另有一处 InstallProgressParentActivity.onCreateOptionsMenu，同样处理。
 * 2. 取消安装后的「已取消安装 / 去应用商店发现更多心动应用与游戏」卡：
 *    t2.r.E1() 里 new CancelInstallViewObject(...) 后调用 LG2/b;.W:(LJ2/b;)I 加入列表。
 *    hook G2.b.W，若参数是 CancelInstallViewObject 则 result=-1 跳过添加。
 *    （上一版错误地 hook 了 InstallProgressActivity.Q2 —— 那是"安装完成推荐"，不是取消卡）
 */
package com.sevtinge.hyperceiler.libhook.rules.packageinstaller

import android.view.Menu
import com.sevtinge.hyperceiler.common.log.XposedLog
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.lingqiqi5211.ezhooktool.core.findAllMethods
import io.github.lingqiqi5211.ezhooktool.core.findMethodOrNull
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createAfterHook
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHook
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHooks

object DisableInstallerUiNoise : BaseHook() {
    override fun init() {
        // 1a. 退出/取消页右上角图标（t2.r）
        hookOptionsMenu("t2.r", "退出页")
        // 1b. 安装进度页右上角图标
        hookOptionsMenu("com.miui.packageInstaller.InstallProgressParentActivity", "进度页")

        // 2. 去掉「已取消安装」推广卡：拦截加入 RecyclerView 的动作
        try {
            findClass("G2.b").findAllMethods { name("W") }.createHooks {
                before { param ->
                    val arg0 = param.args.getOrNull(0)
                    if (arg0 != null && arg0.javaClass.name ==
                        "com.miui.packageInstaller.ui.listcomponets.CancelInstallViewObject"
                    ) {
                        param.result = -1 // 不加入列表
                    }
                }
            }
        } catch (t: Throwable) {
            XposedLog.e("DisableInstallerUiNoise", "cancel card hook failed", t)
        }
    }

    private fun hookOptionsMenu(className: String, tag: String) {
        try {
            findClass(className)
                .findMethodOrNull { name("onCreateOptionsMenu") }
                ?.createAfterHook { param ->
                    try {
                        (param.args.getOrNull(0) as? Menu)?.clear()
                    } catch (t: Throwable) {
                        XposedLog.e("DisableInstallerUiNoise", "$tag menu clear failed", t)
                    }
                }
        } catch (t: Throwable) {
            XposedLog.e("DisableInstallerUiNoise", "$tag optionsMenu hook failed", t)
        }
    }
}
