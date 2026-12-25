/*
 * HyperTool: 去掉小米安装器「风险提示：当前网络环境不佳，无法进行联网检测…」高风险拦截对话框
 *
 * 使用 DexKit 动态定位，彻底告别单版本硬编码混淆名（t2.r / b2 / t0 / J1）：
 * 1. 先按枚举常量字符串 "OFFLINE_UNREGISTERED" 找到对话类型枚举类（避免枚举字段名被 R8 混淆）；
 * 2. 在含 CancelInstallViewObject 字段的准备页 Fragment 中定位 static (Fragment, View) -> void，
 *    引用 "install_btn"/"button" 且读取该枚举类字段的方法；
 * 3. 单次安装授权入口：NewInstallerPrepareActivity 无参 void 方法，引用 "single_authorize_btn"/"verify_method"；
 * 4. 宿主 Activity 通过标准 Fragment.getActivity()（或返回 NewInstallerPrepareActivity 的无参方法）安全获取。
 */
package com.sevtinge.hyperceiler.libhook.rules.packageinstaller

import android.view.View
import com.sevtinge.hyperceiler.common.log.XposedLog
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHook
import org.luckypray.dexkit.query.enums.UsingType
import org.luckypray.dexkit.query.matchers.FieldMatcher
import org.luckypray.dexkit.query.matchers.base.AccessFlagsMatcher
import java.lang.reflect.Method
import java.lang.reflect.Modifier

object DisableHighRiskDialog : BaseHook() {

    private const val PREPARE_ACTIVITY_CLASS = "com.miui.packageInstaller.NewInstallerPrepareActivity"
    private const val CANCEL_CARD_CLASS =
        "com.miui.packageInstaller.ui.listcomponets.CancelInstallViewObject"

    override fun useDexKit() = true

    private var dialogTriggerMethods: List<Method> = emptyList()
    private var directInstallMethod: Method? = null

    override fun initDexKit(): Boolean {
        dialogTriggerMethods = optionalMemberList("HyperTool_HighRiskDialog_Trigger_v3") { bridge ->
            val offlineEnumClass = bridge.findClass {
                matcher {
                    usingStrings("OFFLINE_UNREGISTERED")
                }
            }.singleOrNull()?.name

            bridge.findMethod {
                matcher {
                    declaredClass {
                        fields {
                            addForType(CANCEL_CARD_CLASS)
                        }
                    }
                    modifiers(AccessFlagsMatcher.create(Modifier.STATIC))
                    paramCount(2)
                    paramTypes(null, View::class.java)
                    returnType(Void::class.javaPrimitiveType as Class<*>)
                    usingStrings("install_btn", "button")
                    if (!offlineEnumClass.isNullOrEmpty()) {
                        addUsingField(
                            FieldMatcher.create().apply { type = offlineEnumClass },
                            UsingType.Read
                        )
                    }
                }
            }.apply {
                removeIf { it.name == "<init>" || it.name == "<clinit>" }
            }
        }

        directInstallMethod = optionalMember("HyperTool_HighRiskDialog_DirectInstall_v2") { bridge ->
            bridge.findMethod {
                matcher {
                    declaredClass = PREPARE_ACTIVITY_CLASS
                    paramCount = 0
                    returnType = "void"
                    usingStrings("single_authorize_btn", "verify_method")
                }
            }.singleOrNull()
        }
        return true
    }

    override fun init() {
        val installMethod = directInstallMethod
        if (dialogTriggerMethods.isEmpty() || installMethod == null) {
            XposedLog.w(
                "DisableHighRiskDialog",
                "DexKit unresolved: triggers=${dialogTriggerMethods.size}, installMethod=${installMethod != null}"
            )
            return
        }

        val prepareActivityClass = try {
            findClass(PREPARE_ACTIVITY_CLASS)
        } catch (t: Throwable) {
            XposedLog.e("DisableHighRiskDialog", "prepare activity class missing", t)
            return
        }

        installMethod.isAccessible = true

        dialogTriggerMethods.forEach { trigger ->
            try {
                trigger.createHook {
                    before { param ->
                        try {
                            val fragment = param.args.getOrNull(0) ?: return@before
                            val activity = resolvePrepareActivity(fragment, prepareActivityClass) ?: return@before
                            installMethod.invoke(activity)
                            // 终止原方法：不弹出高风险确认框，直接触发单次安装
                            param.result = null
                        } catch (t: Throwable) {
                            // 失败时不拦截，让原方法照常弹框，保证安装流程不被卡死
                            XposedLog.e("DisableHighRiskDialog", "direct install failed, fallback to dialog", t)
                        }
                    }
                }
            } catch (t: Throwable) {
                XposedLog.e("DisableHighRiskDialog", "hook trigger failed: ${trigger.name}", t)
            }
        }
    }

    private fun resolvePrepareActivity(fragment: Any, prepareActivityClass: Class<*>): Any? {
        // 1. 优先通过标准 androidx.fragment.app.Fragment.getActivity() 获取宿主 Activity
        val getActivityMethod = findNoArgMethodRecursive(fragment.javaClass, "getActivity")
        if (getActivityMethod != null) {
            getActivityMethod.isAccessible = true
            val act = getActivityMethod.invoke(fragment)
            if (act != null && prepareActivityClass.isInstance(act)) {
                return act
            }
        }
        // 2. 兜底：查找继承链上返回 NewInstallerPrepareActivity 的无参方法
        var c: Class<*>? = fragment.javaClass
        while (c != null && c != Any::class.java) {
            for (m in c.declaredMethods) {
                if (m.parameterCount == 0 && prepareActivityClass.isAssignableFrom(m.returnType)) {
                    m.isAccessible = true
                    val act = m.invoke(fragment)
                    if (act != null && prepareActivityClass.isInstance(act)) {
                        return act
                    }
                }
            }
            c = c.superclass
        }
        return null
    }

    private fun findNoArgMethodRecursive(clazz: Class<*>, name: String): Method? {
        var c: Class<*>? = clazz
        while (c != null) {
            try {
                return c.getDeclaredMethod(name)
            } catch (_: NoSuchMethodException) {
                c = c.superclass
            }
        }
        return null
    }
}
