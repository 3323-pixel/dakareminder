package com.dakareminder.app.receiver

import com.dakareminder.app.util.ReminderRuntime
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.data.TimePeriodCache
import com.dakareminder.app.service.DakaJobService
import com.dakareminder.app.service.DakaWorkerScheduler
import com.dakareminder.app.service.KeepAliveService
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ExactAlarmScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ReminderRuntime.isEnabled(context)) return
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED) {

            println("[BootReceiver] 收到系统重调度广播: action=$action")

            if (ReminderRuntime.isBackgroundEnhancementEnabled(context)) {
                val serviceIntent = Intent(context, KeepAliveService::class.java).apply {
                    this.action = KeepAliveService.ACTION_START
                }
                try {
                    context.startForegroundService(serviceIntent)
                    println("[BootReceiver] 前台服务已启动")
                } catch (e: Exception) {
                    println("[BootReceiver] 启动保活服务失败，继续重调度闹钟: ${e.message}")
                }
            }

            // Bug #7 fix: use goAsync + coroutine instead of runBlocking to avoid ANR
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    TimePeriodCache.refresh(context)
                    SettingsCache.refresh(context)

                    if (ExactAlarmScheduler.canScheduleExactAlarms(context)) {
                        ExactAlarmScheduler.rescheduleAlarms(context)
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
                    com.dakareminder.app.data.SpotCheckManager.rescheduleActiveTaskIfNeeded(context)
                    com.dakareminder.app.service.SpotCheckNotificationListenerService.ensureReboundIfPermitted(context)
                    DiagnosticsStore.recordTempReminderSchedule("开机后已重调度临时提醒与突击核查")
                } catch (e: Exception) {
                    println("[BootReceiver] 异步初始化异常: ${e.message}")
                    // Fallback: schedule with default interval
                    DakaJobService.scheduleJob(context)
                    DakaWorkerScheduler.schedulePeriodicWork(context, com.dakareminder.app.util.AppConstants.CHECK_INTERVAL_MINUTES)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}
