package com.switchmate

import com.switchmate.model.SwitchState

/** 通过 root shell 读写定位、自动亮度、自动旋转三个系统开关。 */
object SwitchDriver {

    private const val BRIGHTNESS = "screen_brightness_mode"
    private const val ROTATION = "accelerometer_rotation"

    var lastError: String? = null
        private set

    fun read(locationMode: String = "AUTO"): SwitchState {
        val cmd = when (locationMode) {
            "SETTINGS" -> "settings get system $BRIGHTNESS; settings get system $ROTATION; settings get secure location_mode"
            else -> "settings get system $BRIGHTNESS; settings get system $ROTATION; cmd location is-location-enabled"
        }
        val result = RootShell.run(cmd)
        val lines = result.stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size < 3) {
            lastError = "读取开关失败: ${result.combined}"
        } else {
            lastError = null
        }
        val locLine = lines.getOrNull(2)?.lowercase()
        val location = when (locLine) {
            "true", "false", "1", "0", "3" -> parseBool(locLine)
            else -> if (locationMode == "AUTO") readLocationBySettings() else false
        }
        return SwitchState(
            autoBrightness = parseBool(lines.getOrNull(0)),
            autoRotate = parseBool(lines.getOrNull(1)),
            location = location,
        )
    }

    /** 只下发与实际状态不同的项，返回写入前的状态。 */
    fun writeIfNeeded(desired: SwitchState, locationMode: String): SwitchState {
        val before = read(locationMode)
        val cmds = mutableListOf<String>()
        if (before.location != desired.location) {
            cmds += setLocationCommand(desired.location, locationMode)
        }
        if (before.autoBrightness != desired.autoBrightness) {
            cmds += "settings put system $BRIGHTNESS ${if (desired.autoBrightness) 1 else 0}"
        }
        if (before.autoRotate != desired.autoRotate) {
            cmds += "settings put system $ROTATION ${if (desired.autoRotate) 1 else 0}"
        }
        if (cmds.isNotEmpty()) {
            val r = RootShell.run(cmds.joinToString("; "))
            if (!r.ok) lastError = "写入开关失败: ${r.combined}"
        }
        return before
    }

    /** 加入省电/后台白名单，降低 ColorOS 冻结服务的概率。 */
    fun applyBatteryWhitelist(packageName: String): RootShell.CommandResult {
        val cmd = listOf(
            "cmd deviceidle whitelist +$packageName",
            "cmd appops set $packageName RUN_IN_BACKGROUND allow",
            "cmd appops set $packageName RUN_ANY_IN_BACKGROUND allow",
            "cmd appops set $packageName WAKE_LOCK allow",
        ).joinToString("; ")
        return RootShell.run(cmd)
    }

    private fun setLocationCommand(enabled: Boolean, mode: String): String {
        val cmdValue = if (enabled) "true" else "false"
        val secValue = if (enabled) 3 else 0
        return when (mode) {
            "SETTINGS" -> "settings put secure location_mode $secValue"
            "CMD" -> "cmd location set-location-enabled $cmdValue"
            else -> "cmd location set-location-enabled $cmdValue; " +
                "settings put secure location_mode $secValue"
        }
    }

    /** AUTO 模式同时同步兼容字段，兼容 ColorOS 上可能只读 location_mode 的模块。 */
    private fun readLocationBySettings(): Boolean {
        val r = RootShell.run("settings get secure location_mode", 3000)
        return parseBool(r.stdout.lines().firstOrNull()?.trim())
    }

    private fun parseBool(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val v = value.lowercase()
        return v == "true" || v == "1" || v == "3"
    }
}
