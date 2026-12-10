package com.dakareminder.app.service

import com.dakareminder.app.util.ReminderRuntime
import android.content.Context
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.data.TimePeriodCache
import com.dakareminder.app.util.SignChecker
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ReminderCoordinator
import com.dakareminder.app.util.ReminderStateRepository
import com.dakareminder.app.util.ExactAlarmScheduler

val Context.workerDataStore: DataStore<Preferences> by preferencesDataStore(name = "worker_cache")

class DakaWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    companion object {
        private val LAST_SIGN_COUNT_KEY = intPreferencesKey("last_sign_count")
    }

    override suspend fun doWork(): Result {
        if (!ReminderRuntime.isEnabled(applicationContext)) return Result.success()
        // 确保前台服务与短信/通知监听自愈重绑
        ensureKeepAliveServiceRunning()
        com.dakareminder.app.data.SpotCheckManager.ensureBackgroundWatchersAlive(applicationContext)

        try {
            DiagnosticsStore.init(context)
            TimePeriodCache.refresh(context)
            SettingsCache.refresh(context)
            DiagnosticsStore.recordWorkerCheck("进入本地打卡记录检查")
            return checkLocalRecords()
        } catch (e: Exception) {
            println("[DakaWorker] 异常: ${e.message}")
            e.printStackTrace()
            DiagnosticsStore.recordWorkerCheck("异常：${e.message}")
            return Result.retry()
        }
    }

    /**
     * 检查本地打卡记录，未完成则提醒
     */
    private suspend fun checkLocalRecords(): Result {
        com.dakareminder.app.data.SpotCheckManager.checkActiveTaskInBackground(context)
        val manualSignManager = ManualSignManager(context)
        val records = manualSignManager.getTodayRecords()
        val currentTime = java.time.LocalTime.now()

        // 找到当前时段
        val currentPeriod = SignChecker.getCurrentPeriod(currentTime, context)

        if (currentPeriod == null) {
            println("[DakaWorker] 当前不在打卡时段内")
            DiagnosticsStore.recordWorkerCheck("不在时段 -> 跳过")
            return Result.success()
        }

        // 检查当前时段是否已完成
        val isPeriodCompleted = records.firstOrNull { it.periodStableId == currentPeriod.stableId }?.completed ?: false

        println("[DakaWorker] 当前时段: ${currentPeriod.name}, 是否完成: $isPeriodCompleted")

        if (!isPeriodCompleted) {
            val intervalMinutes = SettingsCache.getCheckIntervalMinutes()
            val decision = ReminderCoordinator.evaluate(
                context = context,
                source = "Worker",
                periodIndex = currentPeriod.signIndex,
                intervalMinutes = intervalMinutes
            )
            if (!decision.shouldNotify) {
                DiagnosticsStore.recordWorkerCheck(decision.reason)
                val lastReminded = ReminderStateRepository.getPeriodState(context, currentPeriod.signIndex).lastRemindedAt
                ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, currentPeriod.signIndex, lastReminded)
                return Result.success()
            }
            println("[DakaWorker] 需要提醒！")
            val (alarmTitle, msg) = com.dakareminder.app.util.CheckInRuleEngine.buildAlarmTitleAndMessage(
                targetPeriod = currentPeriod,
                allPeriods = SignChecker.getAllPeriods(context),
                ruleCfg = SettingsCache.getCheckInRuleConfig()
            )
            DiagnosticsStore.recordWorkerCheck(if (alarmTitle == "极限时间预警") "极限截止冲刺提醒" else "未完成 -> 提醒")

            AlarmService.startAlarm(context, title = alarmTitle, message = msg, periodIndex = currentPeriod.signIndex)
            ReminderCoordinator.markTriggered(context, currentPeriod.signIndex, "Worker")
            ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, currentPeriod.signIndex)
        } else {
            println("[DakaWorker] 当前时段已完成，不需要提醒")
            DiagnosticsStore.recordWorkerCheck("已完成 -> 不提醒")
        }

        return Result.success()
    }

    private fun ensureKeepAliveServiceRunning() {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(applicationContext)) return
        try {
            val serviceIntent = Intent(context, KeepAliveService::class.java).apply {
                action = KeepAliveService.ACTION_START
            }
            context.startForegroundService(serviceIntent)
        } catch (e: Exception) {
            // 服务可能已在运行，忽略错误
        }
    }
}
