package com.contextguard.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import java.util.concurrent.TimeUnit

/**
 * 已安装应用来源。
 *
 * ColorOS / HyperOS / OriginOS 等中国 ROM 实现 TAF TTAF 108-2022 标准，
 * 除 QUERY_ALL_PACKAGES 外还要求运行时权限 com.android.permission.GET_INSTALLED_APPS；
 * 未授予时 PackageManager.getInstalledApplications() 会过滤掉第三方应用。
 * 这里同时提供 root 读取全量包列表的兜底通道。
 */
object AppListSource {

    const val CN_INSTALLED_APPS_PERMISSION = "com.android.permission.GET_INSTALLED_APPS"

    data class AppEntry(
        val packageName: String,
        val label: String,
        val icon: Drawable?,
        val isSystem: Boolean,
    )

    fun isInstalledAppsGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, CN_INSTALLED_APPS_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED

    fun load(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val result = LinkedHashMap<String, AppEntry>()

        runCatching {
            pm.getInstalledApplications(PackageManager.GET_META_DATA).forEach { info ->
                if (info.packageName == context.packageName) return@forEach
                result[info.packageName] = AppEntry(
                    packageName = info.packageName,
                    label = info.loadLabel(pm)?.toString()?.ifBlank { info.packageName }
                        ?: info.packageName,
                    icon = runCatching { info.loadIcon(pm) }.getOrNull(),
                    isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                )
            }
        }

        val allRoot = parsePackages(su("pm list packages"))
        if (allRoot.isEmpty()) return result.values.sortedBy { it.label.lowercase() }

        val thirdPartyRoot = parsePackages(su("pm list packages -3"))
        val missing = allRoot - result.keys
        val labels = if (missing.isNotEmpty()) parseDumpLabels(su("dumpsys package")) else emptyMap()

        missing.forEach { pkg ->
            result[pkg] = AppEntry(
                packageName = pkg,
                label = labels[pkg] ?: pkg,
                icon = null,
                isSystem = thirdPartyRoot.isNotEmpty() && pkg !in thirdPartyRoot,
            )
        }
        return result.values.sortedBy { it.label.lowercase() }
    }

    private fun su(command: String, timeoutMs: Long = 12000): String = runCatching {
        val process = ProcessBuilder("su", "-c", command).start()
        val out = StringBuilder()
        val reader = Thread {
            process.inputStream.bufferedReader(Charsets.UTF_8).use { it.forEachLine { line -> out.appendLine(line) } }
        }
        reader.start()
        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            return@runCatching ""
        }
        reader.join(500)
        out.toString()
    }.getOrDefault("")

    private fun parsePackages(stdout: String): Set<String> =
        stdout.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { name ->
                name.contains('.') && name.all { c ->
                    c.isLetterOrDigit() || c == '.' || c == '_' || c == '$'
                }
            }
            .toSet()

    private fun parseDumpLabels(text: String): Map<String, String> {
        val map = HashMap<String, String>()
        var pkg: String? = null
        var zh: String? = null
        var def: String? = null
        fun flush() {
            val p = pkg ?: return
            val label = zh ?: def
            if (!label.isNullOrBlank()) map[p] = label.trim().trim('\'')
            pkg = null
            zh = null
            def = null
        }
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("Package [") -> {
                    flush()
                    pkg = line.substringAfter("Package [").substringBefore("]").trim()
                }
                line.startsWith("application-label-zh_CN:") -> zh = line.substringAfter(':').trim()
                line.startsWith("application-label:") -> def = line.substringAfter(':').trim()
            }
        }
        flush()
        return map
    }
}
