package com.contextguard.model

import org.json.JSONArray
import org.json.JSONObject

/** 单个应用的开关策略：true 表示进入该应用时强制打开对应系统开关。 */
data class AppPolicy(
    val packageName: String,
    val location: Boolean = false,
    val autoBrightness: Boolean = false,
    val autoRotate: Boolean = false,
    val enabled: Boolean = true,
) {
    val hasAnySwitch: Boolean
        get() = location || autoBrightness || autoRotate

    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("location", location)
        put("autoBrightness", autoBrightness)
        put("autoRotate", autoRotate)
        put("enabled", enabled)
    }

    companion object {
        fun fromJson(o: JSONObject): AppPolicy = AppPolicy(
            packageName = o.optString("packageName", ""),
            location = o.optBoolean("location", false),
            autoBrightness = o.optBoolean("autoBrightness", false),
            autoRotate = o.optBoolean("autoRotate", false),
            enabled = o.optBoolean("enabled", true),
        )
    }
}

/** 全局配置，UI 与 system_server 之间通过 Binder 传递 JSON。 */
data class Policies(
    val masterEnabled: Boolean = true,
    val restoreOnExit: Boolean = true,
    val forceOffOnExit: Boolean = false,
    val respectManualChange: Boolean = true,
    val logEnabled: Boolean = false,
    val apps: Map<String, AppPolicy> = emptyMap(),
) {
    fun toJsonString(): String = JSONObject().apply {
        put("version", 1)
        put("masterEnabled", masterEnabled)
        put("restoreOnExit", restoreOnExit)
        put("forceOffOnExit", forceOffOnExit)
        put("respectManualChange", respectManualChange)
        put("logEnabled", logEnabled)
        put("apps", JSONArray().apply {
            apps.values.forEach { put(it.toJson()) }
        })
    }.toString()

    companion object {
        fun fromJsonString(raw: String?): Policies {
            if (raw.isNullOrBlank()) return Policies()
            return runCatching {
                val o = JSONObject(raw)
                val map = LinkedHashMap<String, AppPolicy>()
                val arr = o.optJSONArray("apps")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val policy = AppPolicy.fromJson(arr.getJSONObject(i))
                        if (policy.packageName.isNotBlank()) {
                            map[policy.packageName] = policy
                        }
                    }
                }
                Policies(
                    masterEnabled = o.optBoolean("masterEnabled", true),
                    restoreOnExit = o.optBoolean("restoreOnExit", true),
                    forceOffOnExit = o.optBoolean("forceOffOnExit", false),
                    respectManualChange = o.optBoolean("respectManualChange", true),
                    logEnabled = o.optBoolean("logEnabled", false),
                    apps = map,
                )
            }.getOrDefault(Policies())
        }
    }
}

/** 三个系统开关的瞬时值。 */
data class SwitchState(
    val location: Boolean,
    val autoBrightness: Boolean,
    val autoRotate: Boolean,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("location", location)
        put("autoBrightness", autoBrightness)
        put("autoRotate", autoRotate)
    }

    companion object {
        fun fromJson(o: JSONObject): SwitchState = SwitchState(
            location = o.optBoolean("location", false),
            autoBrightness = o.optBoolean("autoBrightness", false),
            autoRotate = o.optBoolean("autoRotate", false),
        )
    }
}

/** 供配置界面展示的运行状态。 */
data class RuntimeStatus(
    val activePackage: String? = null,
    val current: SwitchState? = null,
    val lastEvent: String = "",
) {
    fun toJsonString(): String = JSONObject().apply {
        put("activePackage", activePackage ?: JSONObject.NULL)
        put("current", current?.toJson() ?: JSONObject.NULL)
        put("lastEvent", lastEvent)
    }.toString()

    companion object {
        fun fromJsonString(raw: String?): RuntimeStatus {
            if (raw.isNullOrBlank()) return RuntimeStatus()
            return runCatching {
                val o = JSONObject(raw)
                val cur = o.optJSONObject("current")
                RuntimeStatus(
                    activePackage = o.optString("activePackage").takeIf { it.isNotBlank() && it != "null" },
                    current = cur?.let { SwitchState.fromJson(it) },
                    lastEvent = o.optString("lastEvent"),
                )
            }.getOrDefault(RuntimeStatus())
        }
    }
}
