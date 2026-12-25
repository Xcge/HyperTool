/*
 * HyperTool: 去掉小米安装器右上角「举报/设置」图标 + 取消安装后的商店推广卡
 *
 * 加固改进：
 * 1. 使用 DexKit 动态定位准备页 Fragment（含 CancelInstallViewObject 字段）与列表插入方法
 *    （(BaseViewObject) -> int 且内部调用 List.size() 尾部追加），彻底去除硬编码混淆名 t2.r / G2.b / W。
 * 2. 菜单过滤不再暴力 menu.clear()：保留 android.R.id.home 与「单次安装授权」(id/single_auth 或 Fragment 的 MenuItem 字段)，
 *    仅移除/隐藏举报、设置等噪音图标，与 DisableHighRiskDialog 彻底解耦。
 */
package com.sevtinge.hyperceiler.libhook.rules.packageinstaller

import android.content.Context
import android.view.Menu
import android.view.MenuItem
import com.sevtinge.hyperceiler.common.log.XposedLog
import com.sevtinge.hyperceiler.libhook.base.BaseHook
import io.github.lingqiqi5211.ezhooktool.core.findMethodOrNull
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createAfterHook
import io.github.lingqiqi5211.ezhooktool.xposed.dsl.createHook
import org.luckypray.dexkit.result.MethodDataList
import java.lang.reflect.Method

object DisableInstallerUiNoise : BaseHook() {

    private const val CANCEL_CARD_CLASS =
        "com.miui.packageInstaller.ui.listcomponets.CancelInstallViewObject"
    private const val PROGRESS_ACTIVITY_CLASS =
        "com.miui.packageInstaller.InstallProgressParentActivity"

    override fun useDexKit() = true

    private var prepareMenuMethods: List<Method> = emptyList()
    private var cancelCardAddMethods: List<Method> = emptyList()

    override fun initDexKit(): Boolean {
        prepareMenuMethods = optionalMemberList("HyperTool_UiNoise_PrepareMenu_v2") { bridge ->
            bridge.findMethod {
                matcher {
                    name = "onCreateOptionsMenu"
                    paramCount = 1
                    paramTypes("android.view.Menu")
                    returnType = "boolean"
                    declaredClass {
                        fields {
                            addForType(CANCEL_CARD_CLASS)
                        }
                    }
                }
            }
        }

        cancelCardAddMethods = optionalMemberList("HyperTool_UiNoise_CancelAdd_v3") { bridge ->
            val baseItemClass = bridge.findClass {
                matcher { className = CANCEL_CARD_CLASS }
            }.singleOrNull()?.superClass?.name

            if (baseItemClass.isNullOrEmpty()) {
                MethodDataList()
            } else {
                bridge.findMethod {
                    matcher {
                        paramCount = 1
                        paramTypes(baseItemClass)
                        returnType = "int"
                        addInvoke {
                            name = "size"
                            paramCount = 0
                            returnType = "int"
                        }
                    }
                }.apply {
                    removeIf { it.name == "<init>" || it.name == "<clinit>" }
                }
            }
        }
        return true
    }

    override fun init() {
        // 1a. 准备/取消页右上角图标（定向保留 home 与 single_auth，避免破坏单次安装授权）
        prepareMenuMethods.forEach { method ->
            try {
                method.createAfterHook { param ->
                    try {
                        val menu = param.args.getOrNull(0) as? Menu ?: return@createAfterHook
                        filterNoiseMenuItems(menu, param.thisObject)
                    } catch (t: Throwable) {
                        XposedLog.e("DisableInstallerUiNoise", "准备页 menu filter failed", t)
                    }
                }
            } catch (t: Throwable) {
                XposedLog.e("DisableInstallerUiNoise", "准备页 optionsMenu hook failed", t)
            }
        }

        // 1b. 安装进度页右上角图标
        try {
            findClass(PROGRESS_ACTIVITY_CLASS)
                .findMethodOrNull {
                    name("onCreateOptionsMenu")
                    paramCount(1)
                }
                ?.createAfterHook { param ->
                    try {
                        val menu = param.args.getOrNull(0) as? Menu ?: return@createAfterHook
                        filterNoiseMenuItems(menu, param.thisObject)
                    } catch (t: Throwable) {
                        XposedLog.e("DisableInstallerUiNoise", "进度页 menu filter failed", t)
                    }
                }
        } catch (t: Throwable) {
            XposedLog.e("DisableInstallerUiNoise", "进度页 optionsMenu hook failed", t)
        }

        // 2. 去掉「已取消安装」推广卡：拦截加入 RecyclerView 的动作
        if (cancelCardAddMethods.isEmpty()) {
            XposedLog.w("DisableInstallerUiNoise", "cancel card add method not matched by DexKit")
        } else {
            cancelCardAddMethods.forEach { addMethod ->
                try {
                    addMethod.createHook {
                        before { param ->
                            val arg0 = param.args.getOrNull(0)
                            if (arg0 != null && arg0.javaClass.name == CANCEL_CARD_CLASS) {
                                param.result = -1 // 不加入列表
                            }
                        }
                    }
                } catch (t: Throwable) {
                    XposedLog.e("DisableInstallerUiNoise", "cancel card hook failed", t)
                }
            }
        }
    }

    /**
     * 定向隐藏/移除右上角举报、设置等噪音菜单项，同时保留：
     * - android.R.id.home（返回键）
     * - 单次安装授权菜单项（资源名 single_auth 或宿主 Fragment 持有的 MenuItem 字段引用）
     */
    private fun filterNoiseMenuItems(menu: Menu, host: Any?) {
        val preservedItem = findPreservedMenuItem(host)
        val context = resolveContext(host)
        val toRemove = ArrayList<Int>()
        for (i in 0 until menu.size()) {
            val item = menu.getItem(i) ?: continue
            val itemId = item.itemId
            if (itemId == android.R.id.home) continue
            if (preservedItem != null && item === preservedItem) continue
            if (isSingleAuthItem(context, itemId)) continue
            item.isVisible = false
            item.isEnabled = false
            toRemove.add(itemId)
        }
        for (id in toRemove) {
            try {
                menu.removeItem(id)
            } catch (_: Throwable) {
                // 某些自定义 Menu 实现不支持 removeItem 时，前面的 isVisible=false 已生效
            }
        }
    }

    private fun findPreservedMenuItem(host: Any?): MenuItem? {
        if (host == null) return null
        return try {
            for (f in host.javaClass.declaredFields) {
                if (MenuItem::class.java.isAssignableFrom(f.type)) {
                    f.isAccessible = true
                    val v = f.get(host) as? MenuItem
                    if (v != null && v.itemId != android.R.id.home) {
                        return v
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveContext(host: Any?): Context? {
        if (host == null) return null
        if (host is Context) return host
        return try {
            var c: Class<*>? = host.javaClass
            while (c != null) {
                try {
                    val m = c.getDeclaredMethod("getContext")
                    m.isAccessible = true
                    return m.invoke(host) as? Context
                } catch (_: NoSuchMethodException) {
                    c = c.superclass
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun isSingleAuthItem(context: Context?, itemId: Int): Boolean {
        if (context == null || itemId == 0) return false
        return try {
            val entryName = context.resources.getResourceEntryName(itemId)
            entryName == "single_auth"
        } catch (_: Throwable) {
            false
        }
    }
}
