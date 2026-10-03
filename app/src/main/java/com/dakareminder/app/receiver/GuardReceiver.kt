package com.dakareminder.app.receiver

import com.dakareminder.app.util.ReminderRuntime
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dakareminder.app.service.GuardService

/**
 * 守护广播接收器 - 运行在主进程
 * 监听守护进程的信号，互相守护
 */
class GuardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(context)) return
        when (intent.action) {
            "com.example.daka.RESTART_GUARD" -> {
                println("[GuardReceiver] 收到重启守护进程命令")
                // 重启守护进程
                val guardIntent = Intent(context, GuardService::class.java).apply {
                    action = GuardService.ACTION_START
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    runCatching { context.startForegroundService(guardIntent) }
                        .onFailure { android.util.Log.w("GuardReceiver", "系统限制守护服务重启", it) }
                } else {
                    context.startService(guardIntent)
                }
            }
            "com.example.daka.GUARD_HEARTBEAT" -> {
                println("[GuardReceiver] 收到守护进程心跳")
                // 收到守护进程心跳，说明它还活着
                // 可以在这里更新心跳时间戳
            }
            "com.example.daka.CHECK_GUARD" -> {
                println("[GuardReceiver] 收到检查守护进程命令")
                // 检查守护进程是否存活，如果不在则重启
                checkGuardProcess(context)
            }
        }
    }

    private fun checkGuardProcess(context: Context) {
        try {
            val activityManager = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val runningProcesses = activityManager.runningAppProcesses

            var guardProcessAlive = false
            for (processInfo in runningProcesses) {
                if (processInfo.processName == "${context.packageName}:guard") {
                    guardProcessAlive = true
                    break
                }
            }

            if (!guardProcessAlive) {
                println("[GuardReceiver] 守护进程已死亡，重启中...")
                val guardIntent = Intent(context, GuardService::class.java).apply {
                    action = GuardService.ACTION_START
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    context.startForegroundService(guardIntent)
                } else {
                    context.startService(guardIntent)
                }
            } else {
                println("[GuardReceiver] 守护进程存活中")
            }
        } catch (e: Exception) {
            println("[GuardReceiver] 检查守护进程异常: ${e.message}")
        }
    }
}
