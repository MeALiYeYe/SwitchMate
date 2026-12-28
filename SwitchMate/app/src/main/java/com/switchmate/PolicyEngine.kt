package com.switchmate

import android.content.Context
import com.switchmate.model.ActiveSnapshot
import com.switchmate.model.AppPolicy
import com.switchmate.model.Policies
import com.switchmate.model.SwitchState

/** 前台应用策略状态机：所有方法由 GuardService 工作线程串行调用（synchronized 兜底）。 */
object PolicyEngine {

    @Volatile var currentForeground: String? = null
    @Volatile var currentSwitches: SwitchState = SwitchState()
    @Volatile var activePackage: String? = null
    @Volatile var lastEvent: String = "等待服务启动"
    @Volatile var running: Boolean = false

    private var context: Context? = null
    private var policies: Policies = Policies()
    private var snapshot: ActiveSnapshot? = null

    @Synchronized
    fun start(ctx: Context) {
        context = ctx.applicationContext
        policies = PolicyStore.loadPolicies(ctx)
        running = true
        restoreResidue("服务启动")
        currentSwitches = SwitchDriver.read(policies.locationMode)
        lastEvent = "监控已启动"
        PolicyStore.addLog(ctx, "监控已启动，检测方式: ${ForegroundDetector.activeMode}")
    }

    @Synchronized
    fun stop() {
        running = false
        restoreInternal("服务停止")
        lastEvent = "监控已停止"
        context?.let { PolicyStore.addLog(it, "监控已停止") }
    }

    @Synchronized
    fun updatePolicies(next: Policies) {
        val ctx = context ?: return
        policies = next
        PolicyStore.savePolicies(ctx, next)
        currentForeground?.let { onForeground(it, forceReapply = true) }
    }

    @Synchronized
    fun tick() {
        val pkg = ForegroundDetector.detect() ?: return
        onForeground(pkg, forceReapply = false)
    }

    @Synchronized
    fun onForeground(pkg: String, forceReapply: Boolean = false) {
        val ctx = context ?: return
        currentForeground = pkg
        val target: AppPolicy? = policies.apps[pkg]
        val shouldActivate = policies.masterEnabled &&
            target != null && target.enabled && target.hasAnySwitch

        if (!shouldActivate) {
            restoreInternal("离开 ${activePackage ?: "无"} → $pkg")
            currentSwitches = SwitchDriver.read(policies.locationMode)
            return
        }

        if (!forceReapply && activePackage == pkg && snapshot != null) {
            currentSwitches = SwitchDriver.read(policies.locationMode)
            return
        }

        if (activePackage != null) restoreInternal("切换应用 → $pkg")

        val before = SwitchDriver.read(policies.locationMode)
        val desired = SwitchState(
            location = before.location || target!!.location,
            autoBrightness = before.autoBrightness || target.autoBrightness,
            autoRotate = before.autoRotate || target.autoRotate,
        )
        SwitchDriver.writeIfNeeded(desired, policies.locationMode)
        val newSnapshot = ActiveSnapshot(pkg, before, desired)
        snapshot = newSnapshot
        PolicyStore.saveSnapshot(ctx, newSnapshot)
        activePackage = pkg
        currentSwitches = SwitchDriver.read(policies.locationMode)
        lastEvent = "已为 $pkg 启用策略"
        PolicyStore.addLog(ctx, "$lastEvent | 原=$before → 目标=$desired")
    }

    @Synchronized
    fun restoreInternal(reason: String) {
        val ctx = context ?: return
        val snap = snapshot ?: return
        val current = SwitchDriver.read(policies.locationMode)
        val restoreTo = when {
            !policies.restoreOnExit -> current
            policies.forceOffOnExit -> {
                val t = policies.apps[snap.packageName]
                val offForced = SwitchState(
                    location = if (t?.location == true) false else current.location,
                    autoBrightness = if (t?.autoBrightness == true) false else current.autoBrightness,
                    autoRotate = if (t?.autoRotate == true) false else current.autoRotate,
                )
                SwitchState(
                    location = keepIfManual(current.location, snap.expected.location, offForced.location),
                    autoBrightness = keepIfManual(current.autoBrightness, snap.expected.autoBrightness, offForced.autoBrightness),
                    autoRotate = keepIfManual(current.autoRotate, snap.expected.autoRotate, offForced.autoRotate),
                )
            }
            else -> SwitchState(
                location = keepIfManual(current.location, snap.expected.location, snap.original.location),
                autoBrightness = keepIfManual(current.autoBrightness, snap.expected.autoBrightness, snap.original.autoBrightness),
                autoRotate = keepIfManual(current.autoRotate, snap.expected.autoRotate, snap.original.autoRotate),
            )
        }
        if (restoreTo != current) SwitchDriver.writeIfNeeded(restoreTo, policies.locationMode)
        snapshot = null
        activePackage = null
        PolicyStore.saveSnapshot(ctx, null)
        currentSwitches = SwitchDriver.read(policies.locationMode)
        lastEvent = "$reason，已恢复开关"
        PolicyStore.addLog(ctx, "$lastEvent | 当前=$currentSwitches")
    }

    private fun keepIfManual(current: Boolean, expected: Boolean, target: Boolean): Boolean {
        if (!policies.respectManualChange) return target
        return if (current != expected) current else target
    }

    private fun restoreResidue(reason: String) {
        val ctx = context ?: return
        val snap = PolicyStore.loadSnapshot(ctx) ?: return
        val current = SwitchDriver.read(policies.locationMode)
        val restoreTo = SwitchState(
            location = keepIfManual(current.location, snap.expected.location, snap.original.location),
            autoBrightness = keepIfManual(current.autoBrightness, snap.expected.autoBrightness, snap.original.autoBrightness),
            autoRotate = keepIfManual(current.autoRotate, snap.expected.autoRotate, snap.original.autoRotate),
        )
        if (restoreTo != current) SwitchDriver.writeIfNeeded(restoreTo, policies.locationMode)
        PolicyStore.saveSnapshot(ctx, null)
        PolicyStore.addLog(ctx, "$reason：已恢复上次残留状态 (${snap.packageName})")
    }
}
