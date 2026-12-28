package com.contextguard.core

import android.content.Context
import android.location.LocationManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import com.contextguard.model.Policies
import com.contextguard.model.RuntimeStatus
import com.contextguard.model.SwitchState
import de.robv.android.xposed.XposedHelpers

/**
 * system_server 与模块配置界面之间的轻量 Binder 通道。
 * 若 ROM 限制了 Binder 服务注册，还有 XSharedPreferences + 系统心跳键作为兜底。
 */
object ConfigBus {

    const val HEARTBEAT_KEY = "contextguard_hook_alive"
    private const val SERVICE_NAME = "contextguard_config"
    private const val CODE_PUSH_POLICIES = 1
    private const val CODE_GET_POLICIES = 2
    private const val CODE_GET_STATUS = 3
    private const val CODE_PING = 4

    private var policiesJson: String = Policies().toJsonString()
    private var statusJson: String = RuntimeStatus().toJsonString()
    private var onPoliciesChanged: ((String) -> Unit)? = null

    /** 当前 system_server 内已生效的策略 JSON（供兜底轮询比对）。 */
    fun currentPoliciesJson(): String = policiesJson

    /** 仅在 system_server 调用。 */
    fun registerServer(classLoader: ClassLoader, initialPolicies: String, onChange: (String) -> Unit) {
        policiesJson = initialPolicies
        onPoliciesChanged = onChange

        val binder = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                when (code) {
                    CODE_PUSH_POLICIES -> {
                        val json = data.readString() ?: return false
                        policiesJson = json
                        onPoliciesChanged?.invoke(json)
                        reply?.writeInt(1)
                        return true
                    }

                    CODE_GET_POLICIES -> {
                        reply?.writeString(policiesJson)
                        return true
                    }

                    CODE_GET_STATUS -> {
                        reply?.writeString(statusJson)
                        return true
                    }

                    CODE_PING -> {
                        reply?.writeInt(1)
                        return true
                    }
                }
                return super.onTransact(code, data, reply, flags)
            }
        }

        val sm = XposedHelpers.findClass("android.os.ServiceManager", classLoader)
        XposedHelpers.callStaticMethod(sm, "addService", SERVICE_NAME, binder)
    }

    /** 仅在 system_server 调用。 */
    fun publishStatus(json: String) {
        statusJson = json
    }

    /** 仅在 system_server 调用：策略经兜底通道更新时同步缓存。 */
    fun notifyFallbackPolicies(json: String) {
        policiesJson = json
    }

    /** --------------------- 以下为 UI 进程客户端 --------------------- */

    private fun remote(): IBinder? = runCatching {
        val sm = Class.forName("android.os.ServiceManager")
        sm.getDeclaredMethod("getService", String::class.java).invoke(null, SERVICE_NAME) as? IBinder
    }.getOrNull()

    fun isModuleActive(context: Context): Boolean =
        transact(CODE_PING) { _, _ -> } != null || isHeartbeatOn(context)

    fun isHeartbeatOn(context: Context): Boolean = runCatching {
        Settings.System.getInt(context.contentResolver, HEARTBEAT_KEY, 0) == 1
    }.getOrDefault(false)

    /** Binder 不通时，直接读取系统当前三个开关值用于界面展示。 */
    fun readCurrentSwitches(context: Context): SwitchState = SwitchState(
        location = runCatching {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            runCatching {
                LocationManager::class.java.getMethod("isEnabled").invoke(lm) as Boolean
            }.getOrElse {
                Settings.Secure.getInt(context.contentResolver, "location_mode", 0) != 0
            }
        }.getOrDefault(false),
        autoBrightness = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1
        }.getOrDefault(false),
        autoRotate = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        }.getOrDefault(false),
    )

    fun pushPolicies(json: String): Boolean =
        transact(CODE_PUSH_POLICIES) { data, _ -> data.writeString(json) } != null

    fun pullPolicies(): String? =
        transact(CODE_GET_POLICIES) { _, _ -> }?.use { it.readString() }

    fun pullStatus(): String? =
        transact(CODE_GET_STATUS) { _, _ -> }?.use { it.readString() }

    private inline fun transact(
        code: Int,
        crossinline write: (Parcel, Parcel?) -> Unit,
    ): Parcel? {
        val service = remote() ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return runCatching {
            write(data, reply)
            val ok = service.transact(code, data, reply, 0)
            if (!ok) null else {
                reply.setDataPosition(0)
                reply
            }
        }.getOrNull().also {
            data.recycle()
            if (it == null) reply.recycle()
        }
    }

    private inline fun <T> Parcel.use(block: (Parcel) -> T): T = try {
        block(this)
    } finally {
        recycle()
    }
}
