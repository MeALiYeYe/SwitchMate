package com.contextguard.core

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import com.contextguard.model.SwitchState
import de.robv.android.xposed.XposedHelpers

/**
 * 在 system_server 进程内直接读写三个系统开关。
 * 因为 Hook 代码运行在系统进程，天然拥有系统身份，不需要 root shell，
 * 也不受 Android 10+ 对后台应用修改 Settings 的限制。
 *
 * 注意：Android 17 (API 37) 已把 Settings.*.getIntForUser / putIntForUser 从公开 SDK 移除，
 * 故这里统一使用面向当前用户的公开 API（system_server 当前用户即目标用户），
 * 并通过 LocationManagerService 的 Binder 服务读写定位总开关。
 */
object SwitchController {

    private const val USER_CURRENT = -1 // UserHandle.USER_CURRENT（@hide）
    private const val LOCATION_MODE = "location_mode"

    private var systemContext: Context? = null
    private var resolver: ContentResolver? = null
    private var lastError: String? = null

    fun init(classLoader: ClassLoader): Boolean = runCatching {
        val thread = XposedHelpers.callStaticMethod(
            XposedHelpers.findClass("android.app.ActivityThread", classLoader),
            "currentActivityThread",
        )
        val ctx = XposedHelpers.callMethod(thread, "getSystemContext") as Context
        systemContext = ctx
        resolver = ctx.contentResolver
        true
    }.onFailure {
        lastError = "获取系统 Context 失败: ${it.message}"
    }.getOrDefault(false)

    fun getLastError(): String? = lastError

    fun systemContext(): Context? = systemContext

    fun read(): SwitchState = SwitchState(
        location = readLocation(),
        autoBrightness = readInt(Settings.System.SCREEN_BRIGHTNESS_MODE) == 1,
        autoRotate = readInt(Settings.System.ACCELEROMETER_ROTATION) == 1,
    )

    /** 只把与 [desired] 不一致的开关改掉，返回写入前的状态。 */
    fun writeIfNeeded(desired: SwitchState): SwitchState {
        val before = read()
        if (before.location != desired.location) setLocation(desired.location)
        if (before.autoBrightness != desired.autoBrightness) {
            setInt(Settings.System.SCREEN_BRIGHTNESS_MODE, if (desired.autoBrightness) 1 else 0)
        }
        if (before.autoRotate != desired.autoRotate) {
            setInt(Settings.System.ACCELEROMETER_ROTATION, if (desired.autoRotate) 1 else 0)
        }
        return before
    }

    fun setLocation(enabled: Boolean) {
        lastError = null
        val service = runCatching {
            val sm = XposedHelpers.findClass("android.os.ServiceManager", systemContext?.classLoader)
            XposedHelpers.callStaticMethod(sm, "getService", "location")
        }.getOrNull()

        if (service != null) {
            // Android 12+ : setLocationEnabledForUser(boolean enabled, int userId)
            val withUser = runCatching {
                service.javaClass
                    .getMethod(
                        "setLocationEnabledForUser",
                        Boolean::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                    )
                    .invoke(service, enabled, USER_CURRENT)
                true
            }.getOrDefault(false)

            if (withUser) return

            // Android 11 及部分 ROM: setLocationEnabled(boolean)
            val legacy = runCatching {
                service.javaClass
                    .getMethod("setLocationEnabled", Boolean::class.javaPrimitiveType)
                    .invoke(service, enabled)
                true
            }.getOrDefault(false)
            if (legacy) return
        }

        // 兜底：写兼容字段（部分 ColorOS 分支仍监听该字段）
        val cr = resolver ?: return
        runCatching {
            Settings.Secure.putInt(cr, LOCATION_MODE, if (enabled) 3 else 0)
        }.onFailure {
            lastError = "设置定位开关失败: ${it.message}"
        }
    }

    fun readLocation(): Boolean {
        val service = runCatching {
            val sm = XposedHelpers.findClass("android.os.ServiceManager", systemContext?.classLoader)
            XposedHelpers.callStaticMethod(sm, "getService", "location")
        }.getOrNull()

        if (service != null) {
            val result = runCatching {
                service.javaClass
                    .getMethod("isLocationEnabledForUser", Int::class.javaPrimitiveType)
                    .invoke(service, USER_CURRENT) as Boolean
            }.recoverCatching {
                service.javaClass.getMethod("isLocationEnabled").invoke(service) as Boolean
            }
            // LMS 是定位开关的权威状态；Android 12+ 的 location_mode 可能残留旧值
            if (result.isSuccess) return result.getOrThrow()
        }
        val cr = resolver ?: return false
        return runCatching {
            Settings.Secure.getInt(cr, LOCATION_MODE, 0) != 0
        }.getOrDefault(false)
    }

    private fun readInt(key: String): Int {
        val cr = resolver ?: return 0
        return runCatching {
            Settings.System.getInt(cr, key, 0)
        }.onFailure { lastError = "读取 $key 失败: ${it.message}" }.getOrDefault(0)
    }

    private fun setInt(key: String, value: Int) {
        val cr = resolver ?: return
        runCatching {
            Settings.System.putInt(cr, key, value)
        }.onFailure { lastError = "设置 $key 失败: ${it.message}" }
    }
}
