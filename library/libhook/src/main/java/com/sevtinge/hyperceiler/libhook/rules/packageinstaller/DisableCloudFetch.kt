/*
 * HyperTool: 阻断小米安装器的云控网络请求（让安装器彻底不联网）
 *
 * 反编译 com.miui.packageinstaller 5.5.5.0 逐方法核验（dexdump）：
 * - com.miui.packageInstaller.e.c(Context, CallingPackage, int, ApkInfo, HashMap, Continuation):Object
 *   是 Kotlin suspend 的云控抓取入口，内部调 Lm2/b.d/e/h 发 retrofit 请求到小米服务器。
 *   e.d() 内部也是调 c()，所以只需拦 c() 一个网络入口。
 * - 【关键】e.c() 原生异常处理里，网络失败返回 CloudResult.NoNetworkError.INSTANCE
 *   （字节码 045c "No network" -> 0463 return NoNetworkError），服务器错误码 570 才返回
 *   Success(e.a())（500_error 兜底配置，字段不全）。
 *   之前错误地伪造 Success(e.a())，等于骗安装器"联网成功但配置残缺"，
 *   导致安装器拿残缺 CloudParams 判断兼容性 → 装任何应用都报"版本不兼容"。
 * - 正确做法：直接返回 NoNetworkError，和安装器真没网时的原生路径完全一致，
 *   字段/后续流程都是安装器自己设计好的，不会误判。
 */
package com.sevtinge.hyperceiler.libhook.rules.packageinstaller

import com.sevtinge.hyperceiler.common.log.XposedLog
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.lingqiqi5211.ezhooktool.core.findAllMethods
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHooks

object DisableCloudFetch : BaseHook() {
    override fun init() {
        try {
            // 安装器原生"无网络"结果对象（单例 INSTANCE 字段）
            val noNetworkClass = findClass("com.miui.packageInstaller.model.CloudResult\$NoNetworkError")
            val instanceField = noNetworkClass.getDeclaredField("INSTANCE")
            instanceField.isAccessible = true
            val noNetworkInstance = instanceField.get(null)

            findClass("com.miui.packageInstaller.e").findAllMethods {
                name("c")
                paramCount(6)
            }.createHooks {
                before { param ->
                    try {
                        param.result = noNetworkInstance
                    } catch (t: Throwable) {
                        XposedLog.e("DisableCloudFetch", "fallback failed", t)
                    }
                }
            }
        } catch (t: Throwable) {
            XposedLog.e("DisableCloudFetch", "hook failed", t)
        }
    }
}
