package com.dakareminder.app.service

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
import com.dakareminder.app.data.TimePeriodCache
import com.dakareminder.app.util.SignChecker
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.AppConstants
import com.dakareminder.app.util.ReminderCoordinator
import kotlinx.coroutines.flow.first

val Context.workerDataStore: DataStore<Preferences> by preferencesDataStore(name = "worker_cache")

class DakaWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    companion object {
        private val LAST_SIGN_COUNT_KEY = intPreferencesKey("last_sign_count")
    }

    override suspend fun doWork(): Result {
        // 确保前台服务正在运行
        ensureKeepAliveServiceRunning()

        try {
            DiagnosticsStore.init(context)
            TimePeriodCache.refresh(context)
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
            val decision = ReminderCoordinator.evaluate(
                context = context,
                source = "Worker",
                periodIndex = currentPeriod.signIndex,
                intervalMinutes = AppConstants.CHECK_INTERVAL_MINUTES
            )
            if (!decision.shouldNotify) {
                DiagnosticsStore.recordWorkerCheck(decision.reason)
                return Result.success()
            }
            println("[DakaWorker] 需要提醒！")
            DiagnosticsStore.recordWorkerCheck("未完成 -> 提醒")

            // 计算已完成的时段数量
            val completedCount = records.count { it.completed }
            val notificationHelper = NotificationHelper(context)
            notificationHelper.showReminder(completedCount)
            ReminderCoordinator.markTriggered(context, currentPeriod.signIndex, "Worker")
        } else {
            println("[DakaWorker] 当前时段已完成，不需要提醒")
            DiagnosticsStore.recordWorkerCheck("已完成 -> 不提醒")
        }

        return Result.success()
    }

    private fun ensureKeepAliveServiceRunning() {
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
