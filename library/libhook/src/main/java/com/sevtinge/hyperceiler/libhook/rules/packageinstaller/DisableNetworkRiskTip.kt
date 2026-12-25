/*
 * HyperTool: 去掉小米安装器「风险提示：当前网络环境不佳，无法进行联网检测…」卡片（FullSafe 提示卡）
 *
 * 使用 DexKit 按稳定类型与字段特征动态定位，彻底消除硬编码混淆名（s2.b / u / t）：
 * 1. (CloudParams) -> FullSafeInstallHintViewObject（64位/通用提示卡构建）
 * 2. (CloudParams, ApkInfo) -> BaseViewObject，读取 CloudParams.useSystemAppRules 字段（主安全提示卡构建）
 */
package com.sevtinge.hyperceiler.libhook.rules.packageinstaller

import com.sevtinge.hyperceiler.common.log.XposedLog
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHook
import org.luckypray.dexkit.query.enums.UsingType
import org.luckypray.dexkit.query.matchers.FieldMatcher
import java.lang.reflect.Method

object DisableNetworkRiskTip : BaseHook() {

    private const val CLOUD_PARAMS_CLASS = "com.miui.packageInstaller.model.CloudParams"
    private const val APK_INFO_CLASS = "com.miui.packageInstaller.model.ApkInfo"
    private const val HINT_VIEW_OBJECT_CLASS =
        "com.miui.packageInstaller.ui.listcomponets.FullSafeInstallHintViewObject"

    override fun useDexKit() = true

    private var hintMethods: List<Method> = emptyList()

    override fun initDexKit(): Boolean {
        val bit64Methods = optionalMemberList<Method>("HyperTool_NetRiskTip_Bit64_v2") { bridge ->
            bridge.findMethod {
                matcher {
                    paramCount = 1
                    paramTypes(CLOUD_PARAMS_CLASS)
                    returnType = HINT_VIEW_OBJECT_CLASS
                }
            }.apply {
                removeIf { it.name == "<init>" || it.name == "<clinit>" }
            }
        }

        val mainHintMethods = optionalMemberList<Method>("HyperTool_NetRiskTip_Main_v2") { bridge ->
            bridge.findMethod {
                matcher {
                    paramCount = 2
                    paramTypes(CLOUD_PARAMS_CLASS, APK_INFO_CLASS)
                    addUsingField(
                        FieldMatcher.create().apply {
                            declaredClass = CLOUD_PARAMS_CLASS
                            name = "useSystemAppRules"
                        },
                        UsingType.Read
                    )
                }
            }.apply {
                removeIf { it.name == "<init>" || it.name == "<clinit>" }
            }
        }

        hintMethods = (bit64Methods + mainHintMethods).distinct()
        return true
    }

    override fun init() {
        if (hintMethods.isEmpty()) {
            XposedLog.w("DisableNetworkRiskTip", "no hint builder method matched by DexKit")
            return
        }
        hintMethods.forEach { method ->
            try {
                method.createHook { returnConstant(null) }
            } catch (t: Throwable) {
                XposedLog.e("DisableNetworkRiskTip", "hook failed: ${method.declaringClass.name}#${method.name}", t)
            }
        }
    }
}
