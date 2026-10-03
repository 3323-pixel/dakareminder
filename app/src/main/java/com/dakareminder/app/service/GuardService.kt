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
import androidx.core.app.NotificationCompat
import com.dakareminder.app.R
import com.dakareminder.app.receiver.GuardReceiver

/**
 * 守护服务 - 运行在独立进程 :guard
 * 与主进程互相监控，实现双进程守护
 */
class GuardService : Service() {

    companion object {
        private const val CHANNEL_ID = "guard_channel"
        private const val NOTIFICATION_ID = 4001  // 避免与 AlarmService (3001) 冲突
        const val ACTION_START = "com.example.daka.START_GUARD"
        const val ACTION_CHECK = "com.example.daka.CHECK_GUARD"
    }

    private var checkHandler: android.os.Handler? = null
    private var checkRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) {
            stopSelf()
            return
        }
        println("=== [GuardService:guard] 守护服务启动 ===")
        createNotificationChannel()
        startForegroundCompat(createNotification())

        // 定期检查主进程是否存活
        checkHandler = android.os.Handler(android.os.Looper.getMainLooper())
        checkRunnable = object : Runnable {
            override fun run() {
                checkAndRestartMainProcess()
                // 每 30 秒检查一次
                checkHandler?.postDelayed(this, 30000)
            }
        }
        checkHandler?.post(checkRunnable!!)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_START -> {
                println("[GuardService:guard] 收到启动命令")
            }
            ACTION_CHECK -> {
                println("[GuardService:guard] 收到检查命令，发送心跳")
                // 发送心跳给主进程
                sendHeartbeatToMain()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?) = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "守护进程",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "守护主进程运行"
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
            .setContentTitle("打卡提醒守护")
            .setContentText("守护进程运行中")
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
     * 检查主进程是否存活，如果不存在则重启
     */
    private fun checkAndRestartMainProcess() {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) return
        try {
            val activityManager = getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val runningProcesses = activityManager.runningAppProcesses

            var mainProcessAlive = false
            for (processInfo in runningProcesses) {
                if (processInfo.processName == packageName) {
                    mainProcessAlive = true
                    break
                }
            }

            if (!mainProcessAlive) {
                println("[GuardService:guard] 主进程已死亡，尝试重启...")
                restartMainProcess()
            } else {
                println("[GuardService:guard] 主进程存活中")
            }
        } catch (e: Exception) {
            println("[GuardService:guard] 检查主进程异常: ${e.message}")
        }
    }

    /**
     * 重启主进程的前台服务
     */
    private fun restartMainProcess() {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) return
        try {
            val serviceIntent = Intent(this, KeepAliveService::class.java).apply {
                action = KeepAliveService.ACTION_START
            }
            startForegroundService(serviceIntent)
            println("[GuardService:guard] 已发送重启主进程服务的命令")
        } catch (e: Exception) {
            println("[GuardService:guard] 重启主进程失败: ${e.message}")
        }
    }

    /**
     * 发送心跳给主进程
     */
    private fun sendHeartbeatToMain() {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) return
        try {
            val intent = Intent(this, GuardReceiver::class.java).apply {
                action = "com.example.daka.GUARD_HEARTBEAT"
            }
            sendBroadcast(intent)
            println("[GuardService:guard] 已发送心跳给主进程")
        } catch (e: Exception) {
            println("[GuardService:guard] 发送心跳失败: ${e.message}")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        println("[GuardService:guard] 守护服务被销毁")
        checkRunnable?.let { checkHandler?.removeCallbacks(it) }
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) return

        // 守护服务被杀死时，发送显式广播重启自己
        val intent = Intent(this, GuardReceiver::class.java).apply {
            action = "com.example.daka.RESTART_GUARD"
        }
        sendBroadcast(intent)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(this)) return
        println("[GuardService:guard] 任务被移除")
        // 重新启动自己
        val intent = Intent(applicationContext, GuardService::class.java).apply {
            action = ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}
