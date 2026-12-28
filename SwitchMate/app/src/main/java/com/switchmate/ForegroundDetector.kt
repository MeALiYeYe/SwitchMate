package com.switchmate

/** 通过 dumpsys 解析当前前台包名，自动适配不同 ColorOS / Android 版本输出格式。 */
object ForegroundDetector {

    enum class Mode(val command: String) {
        RESUMED("dumpsys activity activities | grep -m1 'mResumedActivity'"),
        FOCUS("dumpsys window | grep -m1 'mCurrentFocus'"),
        TOP("dumpsys activity top | grep -m1 'ACTIVITY '"),
    }

    private val primaryRegex = Regex("""u\d+\s+([a-zA-Z0-9_.$]+)/""")
    private val fallbackRegex = Regex("""(?<![a-zA-Z0-9_.])([a-z][a-z0-9_]*\.[a-zA-Z0-9_.]+)/[.a-zA-Z0-9_$]+""")

    @Volatile
    var activeMode: Mode = Mode.RESUMED
        private set

    @Volatile
    var lastError: String? = null
        private set

    fun detect(): String? {
        val order = listOf(activeMode) + Mode.entries.filter { it != activeMode }
        for (mode in order) {
            val result = RootShell.run(mode.command, 4000)
            val pkg = parse(result.stdout)
            if (pkg != null) {
                activeMode = mode
                lastError = null
                return pkg
            }
        }
        lastError = "无法解析前台应用: ${order.first().command}"
        return null
    }

    fun parse(output: String): String? {
        for (line in output.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val match = primaryRegex.find(trimmed) ?: fallbackRegex.find(trimmed) ?: continue
            val pkg = match.groupValues[1]
            if (pkg.contains('.') && !pkg.startsWith("u") && pkg !in INVALID) return pkg
        }
        return null
    }

    private val INVALID = setOf("null", "android.os", "java.lang")
}
