package com.switchmate.model

import org.json.JSONArray
import org.json.JSONObject

/** 单个应用的策略：true 表示进入该应用时打开对应系统开关。 */
data class AppPolicy(
    val packageName: String,
    val location: Boolean = false,
    val autoBrightness: Boolean = false,
    val autoRotate: Boolean = false,
    val enabled: Boolean = false,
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
            enabled = o.optBoolean("enabled", false),
        )
    }
}

/** 全局配置。 */
data class Policies(
    val masterEnabled: Boolean = true,
    val startOnBoot: Boolean = true,
    val restoreOnExit: Boolean = true,
    val forceOffOnExit: Boolean = false,
    val respectManualChange: Boolean = true,
    val pollIntervalMs: Long = 700,
    val locationMode: String = "AUTO", // AUTO / CMD / SETTINGS
    val apps: Map<String, AppPolicy> = emptyMap(),
) {
    fun toJsonString(): String = JSONObject().apply {
        put("version", 1)
        put("masterEnabled", masterEnabled)
        put("startOnBoot", startOnBoot)
        put("restoreOnExit", restoreOnExit)
        put("forceOffOnExit", forceOffOnExit)
        put("respectManualChange", respectManualChange)
        put("pollIntervalMs", pollIntervalMs)
        put("locationMode", locationMode)
        put("apps", JSONArray().apply { apps.values.forEach { put(it.toJson()) } })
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
                        val p = AppPolicy.fromJson(arr.getJSONObject(i))
                        if (p.packageName.isNotBlank()) map[p.packageName] = p
                    }
                }
                Policies(
                    masterEnabled = o.optBoolean("masterEnabled", true),
                    startOnBoot = o.optBoolean("startOnBoot", true),
                    restoreOnExit = o.optBoolean("restoreOnExit", true),
                    forceOffOnExit = o.optBoolean("forceOffOnExit", false),
                    respectManualChange = o.optBoolean("respectManualChange", true),
                    pollIntervalMs = o.optLong("pollIntervalMs", 700).coerceIn(350, 5000),
                    locationMode = o.optString("locationMode", "AUTO"),
                    apps = map,
                )
            }.getOrDefault(Policies())
        }
    }
}

data class SwitchState(
    val location: Boolean = false,
    val autoBrightness: Boolean = false,
    val autoRotate: Boolean = false,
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

/** 服务重启/手机重启时用于恢复残留开关的快照。 */
data class ActiveSnapshot(
    val packageName: String,
    val original: SwitchState,
    val expected: SwitchState,
) {
    fun toJson(): String = JSONObject().apply {
        put("packageName", packageName)
        put("original", original.toJson())
        put("expected", expected.toJson())
    }.toString()

    companion object {
        fun fromJsonString(raw: String?): ActiveSnapshot? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val o = JSONObject(raw)
                ActiveSnapshot(
                    packageName = o.optString("packageName"),
                    original = SwitchState.fromJson(o.getJSONObject("original")),
                    expected = SwitchState.fromJson(o.getJSONObject("expected")),
                )
            }.getOrNull()
        }
    }
}

data class LogEntry(val time: String, val text: String)
