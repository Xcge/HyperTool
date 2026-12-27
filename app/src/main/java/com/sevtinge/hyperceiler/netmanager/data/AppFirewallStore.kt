package com.sevtinge.hyperceiler.netmanager.data

import android.content.Context
import org.json.JSONObject

/**
 * 应用联网控制规则持久化存储（SharedPreferences）：
 * packageName -> (uid, blockWifi, blockMobile)
 */
object AppFirewallStore {

    private const val PREF_NAME = "hypertool_net_app_fw_store"
    private const val KEY_RULES_JSON = "app_fw_rules_json"

    data class AppRule(
        val packageName: String,
        val uid: Int,
        val blockWifi: Boolean = false,
        val blockMobile: Boolean = false
    ) {
        val isRestricted: Boolean
            get() = blockWifi || blockMobile
    }

    fun getAllRules(context: Context): Map<String, AppRule> {
        val raw = prefs(context).getString(KEY_RULES_JSON, null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            val root = JSONObject(raw)
            val result = LinkedHashMap<String, AppRule>()
            val it = root.keys()
            while (it.hasNext()) {
                val pkg = it.next().trim()
                val obj = root.optJSONObject(pkg) ?: continue
                val uid = obj.optInt("uid", -1)
                val blockWifi = obj.optBoolean("blockWifi", false)
                val blockMobile = obj.optBoolean("blockMobile", false)
                if (pkg.isNotEmpty() && uid > 0 && (blockWifi || blockMobile)) {
                    result[pkg] = AppRule(
                        packageName = pkg,
                        uid = uid,
                        blockWifi = blockWifi,
                        blockMobile = blockMobile
                    )
                }
            }
            result
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun getRule(context: Context, packageName: String): AppRule? {
        val key = packageName.trim()
        if (key.isEmpty()) return null
        return getAllRules(context)[key]
    }

    fun setRule(context: Context, rule: AppRule) {
        val key = rule.packageName.trim()
        if (key.isEmpty()) return
        val map = getAllRules(context).toMutableMap()
        if (!rule.isRestricted || rule.uid <= 0) {
            map.remove(key)
        } else {
            map[key] = rule.copy(packageName = key)
        }
        saveAll(context, map)
    }

    fun removeRule(context: Context, packageName: String) {
        val key = packageName.trim()
        if (key.isEmpty()) return
        val map = getAllRules(context).toMutableMap()
        if (map.remove(key) != null) {
            saveAll(context, map)
        }
    }

    fun clearAllRules(context: Context) {
        prefs(context).edit().remove(KEY_RULES_JSON).apply()
    }

    fun countRestricted(context: Context): Int = getAllRules(context).size

    private fun saveAll(context: Context, map: Map<String, AppRule>) {
        val root = JSONObject()
        map.forEach { (pkg, r) ->
            if (r.isRestricted && r.uid > 0) {
                val obj = JSONObject().apply {
                    put("uid", r.uid)
                    put("blockWifi", r.blockWifi)
                    put("blockMobile", r.blockMobile)
                }
                root.put(pkg, obj)
            }
        }
        prefs(context).edit().putString(KEY_RULES_JSON, root.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
}
