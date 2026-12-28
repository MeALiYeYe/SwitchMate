package com.contextguard

import com.contextguard.core.SystemServerHook
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.callbacks.XC_LoadPackage

class HookEntry : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        // 只需勾选「系统框架 (android)」作用域；Hook 运行在 system_server 进程内
        if (lpparam.packageName == "android") {
            SystemServerHook.onLoadPackage(lpparam.classLoader)
        }
    }
}
