package com.sevtinge.hyperceiler.netmanager.data

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/**
 * 热点设备本地配置存储（SharedPreferences）：
 * - MAC -> 自定义备注名
 * - MAC -> 上下行限速规则（单位：KB/s，0 表示不限速）
 */
object ClientAliasStore {

    private const val PREF_NAME = "hypertool_net_client_store"
    private const val KEY_ALIASES_JSON = "client_aliases_json"
    private const val KEY_LIMITS_JSON = "client_limits_json"

    data class RateLimitRule(
        val downKbps: Int = 0, // KB/s，0 表示不限速
        val upKbps: Int = 0,   // KB/s，0 表示不限速
        val enabled: Boolean = false
    ) {
        val isActive: Boolean
            get() = enabled && (downKbps > 0 || upKbps > 0)
    }

    fun normalizeMac(mac: String): String = mac.trim().lowercase(Locale.ROOT)

    fun getAlias(context: Context, mac: String): String {
        val key = normalizeMac(mac)
        if (key.isEmpty()) return ""
        return getAllAliases(context)[key].orEmpty()
    }

    fun setAlias(context: Context, mac: String, alias: String) {
        val key = normalizeMac(mac)
        if (key.isEmpty()) return
        val map = getAllAliases(context).toMutableMap()
        val trimmed = alias.trim()
        if (trimmed.isEmpty()) {
            map.remove(key)
        } else {
            map[key] = trimmed
        }
        val json = JSONObject()
        map.forEach { (k, v) -> json.put(k, v) }
        prefs(context).edit().putString(KEY_ALIASES_JSON, json.toString()).apply()
    }

    fun getAllAliases(context: Context): Map<String, String> {
        val raw = prefs(context).getString(KEY_ALIASES_JSON, null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            val json = JSONObject(raw)
            val result = LinkedHashMap<String, String>()
            val it = json.keys()
            while (it.hasNext()) {
                val k = normalizeMac(it.next())
                val v = json.optString(k, "").trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    result[k] = v
                }
            }
            result
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun getLimit(context: Context, mac: String): RateLimitRule {
        val key = normalizeMac(mac)
        if (key.isEmpty()) return RateLimitRule()
        return getAllLimits(context)[key] ?: RateLimitRule()
    }

    fun setLimit(context: Context, mac: String, rule: RateLimitRule) {
        val key = normalizeMac(mac)
        if (key.isEmpty()) return
        val map = getAllLimits(context).toMutableMap()
        val cleanDown = rule.downKbps.coerceAtLeast(0)
        val cleanUp = rule.upKbps.coerceAtLeast(0)
        if (!rule.enabled || (cleanDown == 0 && cleanUp == 0)) {
            map.remove(key)
        } else {
            map[key] = RateLimitRule(downKbps = cleanDown, upKbps = cleanUp, enabled = true)
        }
        val root = JSONObject()
        map.forEach { (k, v) ->
            val obj = JSONObject().apply {
                put("downKbps", v.downKbps)
                put("upKbps", v.upKbps)
                put("enabled", v.enabled)
            }
            root.put(k, obj)
        }
        prefs(context).edit().putString(KEY_LIMITS_JSON, root.toString()).apply()
    }

    fun getAllLimits(context: Context): Map<String, RateLimitRule> {
        val raw = prefs(context).getString(KEY_LIMITS_JSON, null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            val root = JSONObject(raw)
            val result = LinkedHashMap<String, RateLimitRule>()
            val it = root.keys()
            while (it.hasNext()) {
                val rawKey = it.next()
                val k = normalizeMac(rawKey)
                val obj = root.optJSONObject(rawKey) ?: continue
                val down = obj.optInt("downKbps", 0).coerceAtLeast(0)
                val up = obj.optInt("upKbps", 0).coerceAtLeast(0)
                val enabled = obj.optBoolean("enabled", false)
                if (k.isNotEmpty() && enabled && (down > 0 || up > 0)) {
                    result[k] = RateLimitRule(downKbps = down, upKbps = up, enabled = true)
                }
            }
            result
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun clearAllLimits(context: Context) {
        prefs(context).edit().remove(KEY_LIMITS_JSON).apply()
    }

    fun formatCompactRate(kbPerSec: Int): String {
        if (kbPerSec <= 0) return "不限"
        return if (kbPerSec >= 1024) {
            val mb = kbPerSec / 1024.0
            if (kbPerSec % 1024 == 0) {
                "${kbPerSec / 1024}M"
            } else {
                String.format(Locale.US, "%.1fM", mb)
            }
        } else {
            "${kbPerSec}K"
        }
    }

    fun formatCapsuleText(rule: RateLimitRule): String {
        if (!rule.isActive) return ""
        val parts = mutableListOf<String>()
        if (rule.downKbps > 0) parts.add("↓${formatCompactRate(rule.downKbps)}")
        if (rule.upKbps > 0) parts.add("↑${formatCompactRate(rule.upKbps)}")
        return parts.joinToString(" ")
    }

    fun shortMacSuffix(mac: String): String {
        val norm = normalizeMac(mac).uppercase(Locale.ROOT)
        val parts = norm.split(":")
        return if (parts.size == 6) "${parts[3]}:${parts[4]}:${parts[5]}" else norm
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
}
