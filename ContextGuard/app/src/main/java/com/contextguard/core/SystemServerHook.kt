package com.contextguard.core

import android.content.ComponentName
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.util.Log
import com.contextguard.model.Policies
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean

/** 注入 system_server，注册全局前台应用监听并维护开关状态。 */
object SystemServerHook {

    private const val TAG = "ContextGuard"
    private const val PREFS_NAME = "contextguard_prefs"
    private const val KEY_POLICIES = "policies_json"
    private val registered = AtomicBoolean(false)
    private val policyFile = File("/data/system/contextguard/policies.json")
    private var machine: StateMachine? = null

    fun onLoadPackage(classLoader: ClassLoader) {
        runCatching {
            val initial = loadPersistedPolicies()
            val stateMachine = StateMachine(classLoader)
            machine = stateMachine

            runCatching {
                ConfigBus.registerServer(classLoader, initial) { json ->
                    persistPolicies(json)
                    stateMachine.updatePolicies(Policies.fromJsonString(json))
                }
            }.onFailure {
                Log.w(TAG, "Binder 服务注册失败，改用兜底配置通道: ${it.message}")
            }

            stateMachine.updatePolicies(Policies.fromJsonString(initial))
            startDaemonLoop(classLoader)
            hookSystemReady(classLoader)
            Log.i(TAG, "已注入 system_server")
        }.onFailure {
            Log.e(TAG, "注入失败", it)
        }
    }

    private fun hookSystemReady(classLoader: ClassLoader) {
        // 不同 Android 版本签名可能不同，失败不影响后台重试线程
        runCatching {
            XposedHelpers.findAndHookMethod(
                "com.android.server.wm.ActivityTaskManagerService",
                classLoader,
                "systemReady",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        tryRegisterListener(classLoader)
                    }
                },
            )
        }.onFailure {
            Log.w(TAG, "hook systemReady 跳过: ${it.message}")
        }
    }

    /** 注册前台监听（失败重试）+ 心跳 + XSharedPreferences 兜底同步。 */
    private fun startDaemonLoop(classLoader: ClassLoader) {
        val thread = HandlerThread("ContextGuardDaemon").apply { start() }
        val handler = Handler(thread.looper)
        val task = object : Runnable {
            override fun run() {
                if (!registered.get()) {
                    runCatching { tryRegisterListener(classLoader) }
                        .onFailure { Log.w(TAG, "注册 TaskStackListener 失败: ${it.message}") }
                }
                runCatching {
                    SwitchController.systemContext()?.let { ctx ->
                        Settings.System.putInt(ctx.contentResolver, ConfigBus.HEARTBEAT_KEY, 1)
                    }
                }
                runCatching { syncFromXSharedPrefs() }
                handler.postDelayed(this, 2000)
            }
        }
        handler.post(task)
    }

    private fun syncFromXSharedPrefs() {
        val prefs = XSharedPreferences("com.contextguard", PREFS_NAME)
        if (!prefs.file.canRead()) return
        prefs.reload()
        val json = prefs.getString(KEY_POLICIES, null) ?: return
        if (json == ConfigBus.currentPoliciesJson()) return
        ConfigBus.notifyFallbackPolicies(json)
        persistPolicies(json)
        machine?.updatePolicies(Policies.fromJsonString(json))
        Log.i(TAG, "通过兜底通道同步了配置")
    }

    private fun tryRegisterListener(classLoader: ClassLoader): Boolean {
        if (registered.get()) return true
        val atmClass = XposedHelpers.findClass("android.app.ActivityTaskManager", classLoader)
        val service = XposedHelpers.callStaticMethod(atmClass, "getService") ?: return false
        val listenerClass = XposedHelpers.findClass("android.app.ITaskStackListener", classLoader)

        val listener = Proxy.newProxyInstance(
            listenerClass.classLoader,
            arrayOf(listenerClass),
        ) { _, method, args ->
            when (method.name) {
                "onActivityResumed" -> {
                    // Android 10+ 签名为 (ComponentName, int)，旧版为 (ComponentName)
                    val cn = args?.firstOrNull { it is ComponentName } as? ComponentName
                    cn?.packageName?.let { machine?.onForegroundPackage(it) }
                }

                "onTaskMovedToFront" -> {
                    val arg = args?.firstOrNull()
                    if (arg != null && arg !is Int) {
                        extractComponentName(arg)?.packageName?.let { machine?.onForegroundPackage(it) }
                    }
                }

                "onTaskStackChanged" -> {
                    // 只作占位，具体包名以 onActivityResumed 为准，避免误判
                }
            }
            null
        }

        // registerTaskStackListener 定义在 IActivityTaskManager（service 本身）上
        XposedHelpers.callMethod(service, "registerTaskStackListener", listener)
        registered.set(true)
        XposedBridge.log("$TAG: ITaskStackListener 注册成功")
        Log.i(TAG, "前台应用监听已注册")
        return true
    }

    private fun extractComponentName(taskInfo: Any): ComponentName? {
        var clazz: Class<*>? = taskInfo.javaClass
        while (clazz != null) {
            for (name in listOf("topActivity", "baseActivity", "realActivity")) {
                runCatching {
                    val f = clazz.getDeclaredField(name)
                    f.isAccessible = true
                    return f.get(taskInfo) as? ComponentName
                }
            }
            clazz = clazz.superclass
        }
        return null
    }

    private fun loadPersistedPolicies(): String = runCatching {
        if (policyFile.exists()) policyFile.readText() else Policies().toJsonString()
    }.getOrDefault(Policies().toJsonString())

    private fun persistPolicies(json: String) {
        runCatching {
            policyFile.parentFile?.mkdirs()
            policyFile.writeText(json)
        }.onFailure { Log.w(TAG, "持久化配置失败: ${it.message}") }
    }
}
