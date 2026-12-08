package com.dakareminder.app.service

import com.dakareminder.app.util.ReminderRuntime
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.dakareminder.app.R
import com.dakareminder.app.data.SpotCheckManager
import com.dakareminder.app.receiver.GuardReceiver
import com.dakareminder.app.receiver.RestartReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class KeepAliveService : Service() {

    companion object {
        private const val CHANNEL_ID = "keep_alive_channel"
        private const val NOTIFICATION_ID = 2001
        const val ACTION_START = "com.example.daka.START_KEEP_ALIVE"
        const val ACTION_STOP = "com.example.daka.STOP_KEEP_ALIVE"
    }

    private var handler: Handler? = null
    private var checkRunnable: Runnable? = null
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) {
            stopSelf()
            return
        }
        println("=== [KeepAliveService] 主进程保活服务启动 ===")
        createNotificationChannel()
        startForegroundCompat(createNotification())
        SmsInboxObserver.ensureRegistered(this)

        // 启动守护进程
        startGuardService()

        // 定期检查守护进程是否存活 + 兜底巡检短信收件箱
        handler = Handler(Looper.getMainLooper())
        checkRunnable = object : Runnable {
            override fun run() {
                checkGuardService()
                SmsInboxObserver.ensureRegistered(this@KeepAliveService)
                ioScope.launch {
                    runCatching { SpotCheckManager.scanRecentInboxSms(this@KeepAliveService, "常驻收件箱巡检") }
                }
                // 每 30 秒检查一次
                handler?.postDelayed(this, 30000)
            }
        }
        handler?.post(checkRunnable!!)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ReminderRuntime.stop(this)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_START -> {
                println("[KeepAliveService] 收到启动命令")
            }
        }
        // START_STICKY: 服务被杀死后会自动重启
        return START_STICKY
    }

    override fun onBind(intent: Intent?) = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "打卡提醒保活",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "保持后台运行，确保打卡提醒正常工作"
                setShowBadge(false)
            }

            val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        val intent = Intent(this, com.dakareminder.app.ui.ReminderTapActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("打卡提醒")
            .setContentText("后台运行中，确保及时提醒打卡")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /**
     * 启动守护进程服务
     */
    private fun startGuardService() {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) return
        try {
            val guardIntent = Intent(this, GuardService::class.java).apply {
                action = GuardService.ACTION_START
            }
            startForegroundService(guardIntent)
            println("[KeepAliveService] 守护进程已启动")
        } catch (e: Exception) {
            println("[KeepAliveService] 启动守护进程失败: ${e.message}")
        }
    }

    /**
     * 检查守护进程是否存活
     */
    private fun checkGuardService() {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) return
        try {
            val activityManager = getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val runningProcesses = activityManager.runningAppProcesses ?: emptyList()

            var guardProcessAlive = false
            for (processInfo in runningProcesses) {
                if (processInfo.processName == "$packageName:guard") {
                    guardProcessAlive = true
                    break
                }
            }

            if (!guardProcessAlive) {
                println("[KeepAliveService] 守护进程已死亡，重启中...")
                startGuardService()
            } else {
                println("[KeepAliveService] 守护进程存活中")
            }
        } catch (e: Exception) {
            println("[KeepAliveService] 检查守护进程异常: ${e.message}")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        println("[KeepAliveService] 主进程服务被销毁")
        checkRunnable?.let { handler?.removeCallbacks(it) }
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) return

        // 服务被销毁时发送广播重启
        val restartIntent = Intent(this, RestartReceiver::class.java).apply {
            action = "com.example.daka.RESTART_SERVICE"
        }
        sendBroadcast(restartIntent)

        // 同时尝试重启守护进程
        val guardIntent = Intent(this, GuardReceiver::class.java).apply {
            action = "com.example.daka.RESTART_GUARD"
        }
        sendBroadcast(guardIntent)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) return
        println("[KeepAliveService] 任务被移除，重新启动守护进程")
        // 任务被移除时，确保守护进程还在运行
        startGuardService()
    }
}
