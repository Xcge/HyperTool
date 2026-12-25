/*
 * HyperTool: 阻断小米安装器的云控网络请求（让安装器彻底不联网）
 *
 * 使用 DexKit 按完整参数签名 + 稳定字符串动态定位 Kotlin suspend 云控入口，
 * 避免 R8 混淆 Continuation 类名（如 Lx3/d;）或版本更新改名导致失效：
 * - 签名：(Context, *, int, ApkInfo, HashMap, *) -> Object
 * - 特征字符串："device_type", "packageName", "installationMode", "apk_bit"
 * - 返回安装器原生 CloudResult.NoNetworkError.INSTANCE，走原生无网兜底路径。
 */
package com.sevtinge.hyperceiler.libhook.rules.packageinstaller

import android.content.Context
import com.sevtinge.hyperceiler.common.log.XposedLog
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHook
import java.lang.reflect.Method

object DisableCloudFetch : BaseHook() {

    override fun useDexKit() = true

    private var cloudFetchMethods: List<Method> = emptyList()

    override fun initDexKit(): Boolean {
        cloudFetchMethods = optionalMemberList("HyperTool_DisableCloudFetch_v3") { bridge ->
            bridge.findMethod {
                matcher {
                    paramCount(6)
                    paramTypes(
                        Context::class.java,
                        null,
                        Int::class.javaPrimitiveType,
                        findClass("com.miui.packageInstaller.model.ApkInfo"),
                        HashMap::class.java,
                        null
                    )
                    returnType(Any::class.java)
                    usingStrings("device_type", "packageName", "installationMode", "apk_bit")
                }
            }.apply {
                removeIf { it.name == "<init>" || it.name == "<clinit>" }
            }
        }
        return true
    }

    override fun init() {
        if (cloudFetchMethods.isEmpty()) {
            XposedLog.w("DisableCloudFetch", "no cloud fetch method matched by DexKit")
            return
        }
        try {
            val noNetworkClass = findClass("com.miui.packageInstaller.model.CloudResult\$NoNetworkError")
            val instanceField = noNetworkClass.getDeclaredField("INSTANCE")
            instanceField.isAccessible = true
            val noNetworkInstance = instanceField.get(null)
            if (noNetworkInstance == null) {
                XposedLog.e("DisableCloudFetch", "NoNetworkError.INSTANCE is null")
                return
            }

            cloudFetchMethods.forEach { method ->
                method.createHook {
                    before { param ->
                        try {
                            param.result = noNetworkInstance
                        } catch (t: Throwable) {
                            XposedLog.e("DisableCloudFetch", "fallback failed", t)
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            XposedLog.e("DisableCloudFetch", "hook failed", t)
        }
    }
}
