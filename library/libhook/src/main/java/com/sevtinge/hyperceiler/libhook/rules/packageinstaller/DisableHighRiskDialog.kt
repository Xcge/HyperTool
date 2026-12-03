/*
 * HyperTool: 去掉小米安装器「风险提示：当前网络环境不佳，无法进行联网检测…」高风险拦截对话框
 *
 * 【与 DisableNetworkRiskTip 的区别】
 * - DisableNetworkRiskTip 去掉的是安装页里的 FullSafeInstallHintViewObject 提示「卡片」（s2.b.u/t）。
 * - 本 hook 去掉的是点「继续安装」后弹出的独立「确认对话框」（带 继续/取消安装 按钮）。
 *   文案 = high_risk_dialog_network_error_msg (K2/k.q2)，标题 = high_risk_dialog_hint_title (K2/k.p2)。
 *
 * 反编译 com.miui.packageinstaller 5.5.5.0（dexdump 逐方法核验）：
 * - t2.r.a2(Lq2/l;)V = 准备页主按钮装配：
 *     if (!h2.b.m() && !u.b(Virus, ApkInfo)) { 给 getSecondButton() 绑定 new t2.q }
 *     else { f2() 走正常安装 }  → 说明 t2.q/b2 只在「风险/断网」场景才绑定，正常安装不触发。
 * - t2.q.onClick(View) → t2.r.q1 → t2.r.b2(Lt2/r;View)V（静态，2 参）：
 *     内部 new r2.C(dialog).e(继续 t2.e, 取消 t2.f) 弹框。
 * - 弹框是 DisableCloudFetch 返回原生 NoNetworkError 后，安装器走「无网络→无法联网检测」
 *   兜底逻辑的结果（禁网的副作用）。
 *
 * 【为什么不能只 setVisible 菜单】
 * 弹框「继续」按钮 t2.e → p1 → c2 仅做 MenuItem(B).setVisible(true)，
 * 再由用户点右上角「单次安装授权」(id=K2/f.Y3) → onOptionsItemSelected → t0().J1() 真正安装。
 * 但本模块 DisableInstallerUiNoise 已 menu.clear() 掉了整个菜单（含授权项），
 * 所以只 setVisible 无效 —— 会造成「点继续安装无反应」。
 *
 * 【最终策略】hook b2：before 里直接拿宿主 Activity 并调用 J1()（其首句 Z1() 才是真正安装），
 *   然后 param.result = null 终止原方法 → 不弹框、不依赖菜单，一次点击直接完成安装。
 *   - t2.r.t0()（继承 q2/c）返回 NewInstallerPrepareActivity
 *   - NewInstallerPrepareActivity.J1() → Z1() 启动安装（等同用户点「单次安装授权」）
 *   正常安装路径（f2）不经过 b2，不受影响。
 */
package com.sevtinge.hyperceiler.libhook.rules.packageinstaller

import com.sevtinge.hyperceiler.common.log.XposedLog
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.lingqiqi5211.ezhooktool.core.findAllMethods
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHooks

object DisableHighRiskDialog : BaseHook() {
    override fun init() {
        try {
            findClass("t2.r").findAllMethods {
                name("b2")
                paramCount(2)
            }.createHooks {
                before { param ->
                    try {
                        val fragment = param.args.getOrNull(0) ?: return@before
                        val fClazz = fragment.javaClass
                        // t0(): 继承 q2/c，返回 NewInstallerPrepareActivity
                        val t0 = findMethodRecursive(fClazz, "t0") ?: return@before
                        t0.isAccessible = true
                        val activity = t0.invoke(fragment) ?: return@before
                        // J1(): 单次安装授权的真实入口（首句 Z1() 启动安装）
                        val j1 = activity.javaClass.getDeclaredMethod("J1")
                        j1.isAccessible = true
                        j1.invoke(activity)
                        // 终止原方法：不构造/不弹出 r2.C 确认框
                        param.result = null
                    } catch (t: Throwable) {
                        // 失败时不拦截，让原方法照常弹框，保证安装流程不被卡死
                        XposedLog.e("DisableHighRiskDialog", "direct install failed, fallback to dialog", t)
                    }
                }
            }
        } catch (t: Throwable) {
            XposedLog.e("DisableHighRiskDialog", "hook b2 failed", t)
        }
    }

    private fun findMethodRecursive(clazz: Class<*>, name: String): java.lang.reflect.Method? {
        var c: Class<*>? = clazz
        while (c != null) {
            try {
                return c.getDeclaredMethod(name)
            } catch (e: NoSuchMethodException) {
                c = c.superclass
            }
        }
        return null
    }
}
