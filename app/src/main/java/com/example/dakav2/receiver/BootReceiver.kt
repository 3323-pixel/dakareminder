package com.example.dakav2.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.dakav2.auth.DakaAccountHelper
import com.example.dakav2.data.SettingsCache
import com.example.dakav2.data.SettingsRepository
import com.example.dakav2.data.TemporaryReminderStore
import com.example.dakav2.data.TimePeriodCache
import com.example.dakav2.service.DakaJobService
import com.example.dakav2.service.DakaWorkerScheduler
import com.example.dakav2.service.KeepAliveService
import com.example.dakav2.util.DiagnosticsStore
import com.example.dakav2.util.ExactAlarmScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED) {

            println("[BootReceiver] 收到系统重调度广播: action=$action")

            // 开机后启动前台服务
            val serviceIntent = Intent(context, KeepAliveService::class.java).apply {
                this.action = KeepAliveService.ACTION_START
            }
            context.startForegroundService(serviceIntent)
            println("[BootReceiver] 前台服务已启动")

            // 启动账号同步
            DakaAccountHelper.addAccount(context)
            println("[BootReceiver] 账号同步已设置")

            // Bug #7 fix: use goAsync + coroutine instead of runBlocking to avoid ANR
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    TimePeriodCache.refresh(context)
                    SettingsCache.refresh(context)

                    if (ExactAlarmScheduler.canScheduleExactAlarms(context)) {
                        ExactAlarmScheduler.scheduleAllAlarms(context)
                        ExactAlarmScheduler.scheduleFollowUpForCurrentPeriodIfNeeded(context)
                        println("[BootReceiver] 精确闹钟已调度/恢复")
                    } else {
                        println("[BootReceiver] 没有精确闹钟权限")
                    }

                    val intervalMinutes = SettingsRepository(context).checkIntervalMinutes.first()
                    DakaJobService.scheduleJob(context, intervalMinutes)
                    DakaWorkerScheduler.schedulePeriodicWork(context, intervalMinutes)
                    println("[BootReceiver] JobScheduler 任务已调度")

                    DiagnosticsStore.init(context)
                    TemporaryReminderStore(context).rescheduleAll()
                    DiagnosticsStore.recordTempReminderSchedule("开机后已重调度临时提醒")
                } catch (e: Exception) {
                    println("[BootReceiver] 异步初始化异常: ${e.message}")
                    // Fallback: schedule with default interval
                    DakaJobService.scheduleJob(context)
                    DakaWorkerScheduler.schedulePeriodicWork(context, com.example.dakav2.util.AppConstants.CHECK_INTERVAL_MINUTES)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}
