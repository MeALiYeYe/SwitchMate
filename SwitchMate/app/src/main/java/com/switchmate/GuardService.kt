package com.switchmate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat

/** 常驻前台服务：以 root shell 定时检测前台应用并执行开关策略。 */
class GuardService : Service() {

    private val workerThread = HandlerThread("SwitchMateWorker").apply { start() }
    private val worker = Handler(workerThread.looper)
    private var screenOn = true
    private var screenReceiver: BroadcastReceiver? = null

    private val loop = object : Runnable {
        override fun run() {
            if (screenOn && PolicyEngine.running) {
                runCatching { PolicyEngine.tick() }.onFailure {
                    PolicyStore.addLog(this@GuardService, "检测异常: ${it.message}")
                }
            }
            worker.postDelayed(this, PolicyStore.loadPolicies(this@GuardService).pollIntervalMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())

        screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                screenOn = when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> false
                    Intent.ACTION_SCREEN_ON -> {
                        worker.removeCallbacks(loop)
                        worker.post(loop)
                        true
                    }
                    else -> screenOn
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        registerReceiver(screenReceiver, filter)

        PolicyEngine.start(this)
        worker.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        worker.removeCallbacks(loop)
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        PolicyEngine.stop()
        workerThread.quitSafely()
        instance = null
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "后台监控",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "按应用自动切换系统开关"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("场景开关运行中")
            .setContentText("点击配置每个应用的定位 / 亮度 / 旋转策略")
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "switchmate_service"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var instance: GuardService? = null
            private set

        fun isRunning(): Boolean = instance != null

        fun start(context: Context) {
            val intent = Intent(context, GuardService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GuardService::class.java))
        }
    }
}
