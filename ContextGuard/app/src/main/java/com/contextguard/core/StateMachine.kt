package com.contextguard.core

import android.os.Handler
import android.os.HandlerThread
import com.contextguard.model.AppPolicy
import com.contextguard.model.Policies
import com.contextguard.model.RuntimeStatus
import com.contextguard.model.SwitchState
import org.json.JSONObject
import java.io.File

/**
 * 前台应用状态机（串行执行，避免并发 Binder 回调导致状态错乱）。
 * onActivityResumed 对冷启动与热启动都会触发，因此天然覆盖两种打开方式。
 */
class StateMachine(classLoader: ClassLoader) {

    private val handler: Handler
    private val snapshotFile = File("/data/system/contextguard/active.json")

    private var policies: Policies = Policies()
    private var activePackage: String? = null
    private var originalState: SwitchState? = null
    private var expectedApplied: SwitchState? = null
    private var lastEvent: String = "等待监听"

    init {
        SwitchController.init(classLoader)
        val thread = HandlerThread("ContextGuard").apply { start() }
        handler = Handler(thread.looper)
        // 恢复上次可能残留的激活状态（例如系统重启或模块更新）
        handler.post { restoreCrashResidue() }
    }

    fun updatePolicies(newPolicies: Policies) {
        handler.post {
            policies = newPolicies
            log("配置已更新：${newPolicies.apps.size} 个应用规则")
            val pkg = activePackage
            if (pkg != null) {
                // 当前前台应用的策略可能被改了，重新评估一次
                handleForegroundInternal(pkg, forceReapply = true)
            } else {
                publishStatus()
            }
        }
    }

    fun onForegroundPackage(pkg: String) {
        if (pkg.isBlank()) return
        handler.post { handleForegroundInternal(pkg, forceReapply = false) }
    }

    fun shutdown() {
        handler.post {
            restoreInternal("模块卸载")
            ConfigBus.publishStatus(
                RuntimeStatus(current = SwitchController.read(), lastEvent = "已卸载").toJsonString()
            )
        }
    }

    private fun handleForegroundInternal(pkg: String, forceReapply: Boolean) {
        // 忽略模块自身，避免打开配置界面时误触发
        if (pkg == "com.contextguard") {
            publishStatus()
            return
        }

        val p = policies
        val target: AppPolicy? = p.apps[pkg]
        val shouldActivate = p.masterEnabled && target != null && target.enabled && target.hasAnySwitch

        if (!shouldActivate) {
            restoreInternal("离开 ${activePackage ?: "无"} → $pkg")
            return
        }

        if (!forceReapply && activePackage == pkg && originalState != null) {
            // 同一应用内切换 Activity，不重复改写
            log("保持 $pkg 的策略")
            publishStatus()
            return
        }

        if (activePackage != null) {
            restoreInternal("切换应用 → $pkg")
        }

        val before = SwitchController.read()
        val desired = SwitchState(
            location = before.location || target!!.location,
            autoBrightness = before.autoBrightness || target.autoBrightness,
            autoRotate = before.autoRotate || target.autoRotate,
        )
        SwitchController.writeIfNeeded(desired)
        originalState = before
        expectedApplied = desired
        activePackage = pkg
        lastEvent = "已为 $pkg 启用策略"
        saveSnapshot(pkg, before, desired)
        log("$lastEvent | 原状态=$before → 目标=$desired")
        publishStatus()
    }

    private fun restoreInternal(reason: String) {
        val pkg = activePackage ?: return
        val orig = originalState ?: return
        val expected = expectedApplied ?: orig
        val current = SwitchController.read()

        val restoreTo = if (!policies.restoreOnExit) {
            current
        } else if (policies.forceOffOnExit) {
            val t = policies.apps[pkg]
            val offForced = SwitchState(
                location = if (t?.location == true) false else current.location,
                autoBrightness = if (t?.autoBrightness == true) false else current.autoBrightness,
                autoRotate = if (t?.autoRotate == true) false else current.autoRotate,
            )
            // 强制关闭模式下仍尊重用户在应用内手动改动的开关
            SwitchState(
                location = keepIfManual(current.location, expected.location, offForced.location),
                autoBrightness = keepIfManual(current.autoBrightness, expected.autoBrightness, offForced.autoBrightness),
                autoRotate = keepIfManual(current.autoRotate, expected.autoRotate, offForced.autoRotate),
            )
        } else {
            SwitchState(
                location = keepIfManual(current.location, expected.location, orig.location),
                autoBrightness = keepIfManual(current.autoBrightness, expected.autoBrightness, orig.autoBrightness),
                autoRotate = keepIfManual(current.autoRotate, expected.autoRotate, orig.autoRotate),
            )
        }

        if (restoreTo != current) {
            SwitchController.writeIfNeeded(restoreTo)
        }
        activePackage = null
        originalState = null
        expectedApplied = null
        clearSnapshot()
        lastEvent = "$reason，已恢复开关"
        log("$lastEvent | 当前=${SwitchController.read()}")
        publishStatus()
    }

    private fun keepIfManual(current: Boolean, expected: Boolean, target: Boolean): Boolean {
        if (!policies.respectManualChange) return target
        // 当前值与模块设置的值不同，说明用户在应用内手动改过，不覆盖
        return if (current != expected) current else target
    }

    private fun restoreCrashResidue() {
        runCatching {
            if (!snapshotFile.exists()) return@runCatching
            val o = JSONObject(snapshotFile.readText())
            val orig = SwitchState.fromJson(o.getJSONObject("original"))
            val expected = SwitchState.fromJson(o.getJSONObject("expected"))
            val current = SwitchController.read()
            val restoreTo = SwitchState(
                location = keepIfManual(current.location, expected.location, orig.location),
                autoBrightness = keepIfManual(current.autoBrightness, expected.autoBrightness, orig.autoBrightness),
                autoRotate = keepIfManual(current.autoRotate, expected.autoRotate, orig.autoRotate),
            )
            if (restoreTo != current) SwitchController.writeIfNeeded(restoreTo)
            clearSnapshot()
            lastEvent = "已恢复上次残留的策略状态"
            log("$lastEvent (${o.optString("packageName")})")
        }.onFailure {
            clearSnapshot()
            log("恢复残留状态失败: ${it.message}")
        }
        publishStatus()
    }

    private fun saveSnapshot(pkg: String, original: SwitchState, expected: SwitchState) {
        runCatching {
            snapshotFile.parentFile?.mkdirs()
            snapshotFile.writeText(
                JSONObject().apply {
                    put("packageName", pkg)
                    put("original", original.toJson())
                    put("expected", expected.toJson())
                }.toString()
            )
        }
    }

    private fun clearSnapshot() {
        runCatching { if (snapshotFile.exists()) snapshotFile.delete() }
    }

    private fun publishStatus() {
        ConfigBus.publishStatus(
            RuntimeStatus(
                activePackage = activePackage,
                current = SwitchController.read(),
                lastEvent = lastEvent + (SwitchController.getLastError()?.let { " | $it" } ?: ""),
            ).toJsonString()
        )
    }

    private fun log(msg: String) {
        if (policies.logEnabled) {
            android.util.Log.i("ContextGuard", msg)
        }
    }
}
