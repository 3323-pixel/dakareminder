package com.example.dakav2.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.dakav2.data.ManualSignManager
import com.example.dakav2.data.SettingsRepository
import com.example.dakav2.util.AppConstants
import com.example.dakav2.util.SignCacheManager
import com.example.dakav2.util.SignChecker
import com.example.dakav2.util.DiagnosticsStore
import com.example.dakav2.util.ReminderGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

val Context.jobDataStore: DataStore<Preferences> by preferencesDataStore(name = "job_cache")

class DakaJobService : JobService() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())
    private var currentJob: Job? = null

    companion object {
        private const val JOB_ID = 1001
        private const val JOB_INTERVAL_MINUTES = AppConstants.CHECK_INTERVAL_MINUTES
        private const val USE_ONE_OFF_SCHEDULING = false
        private val LAST_CHECK_PERIOD_KEY = intPreferencesKey("last_check_period")
        private val LAST_SIGN_COUNT_KEY = intPreferencesKey("last_sign_count")
        private val LAST_CHECK_DATE_KEY = stringPreferencesKey("last_check_date")
        private val LAST_NOTIFIED_PERIOD_KEY = stringPreferencesKey("last_notified_period")  // 格式: "date_periodIndex"
        private val LAST_NOTIFIED_TIME_KEY = longPreferencesKey("last_notified_time")

        fun scheduleJob(context: Context, intervalMinutes: Int = JOB_INTERVAL_MINUTES) {
            val jobScheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            jobScheduler.cancel(JOB_ID)

            val componentName = ComponentName(context, DakaJobService::class.java)

            val builder = JobInfo.Builder(JOB_ID, componentName)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setRequiresDeviceIdle(false)
                .setRequiresCharging(false)
                .setBackoffCriteria(
                    30 * 1000L, // 30秒后重试
                    JobInfo.BACKOFF_POLICY_LINEAR
                )

            val safeMinutes = if (intervalMinutes < AppConstants.CHECK_INTERVAL_MINUTES) {
                AppConstants.CHECK_INTERVAL_MINUTES
            } else {
                intervalMinutes
            }
            val intervalMillis = safeMinutes * 60 * 1000L
            val jobInfo = if (USE_ONE_OFF_SCHEDULING && JOB_INTERVAL_MINUTES < 15) {
                builder
                    .setMinimumLatency(intervalMillis)
                    .setOverrideDeadline(intervalMillis)
                    .build()
            } else {
                builder
                    .setPeriodic(intervalMillis) // 最小间隔是15分钟
                    .build()
            }

            val result = jobScheduler.schedule(jobInfo)
            println("[DakaJobService] 调度任务结果: $result (1=成功), interval=${safeMinutes}min, oneOff=$USE_ONE_OFF_SCHEDULING")
        }

        fun cancelJob(context: Context) {
            val jobScheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            jobScheduler.cancel(JOB_ID)
            println("[DakaJobService] 取消任务")
        }
    }

    override fun onStartJob(params: JobParameters?): Boolean {
        println("=== [DakaJobService] 任务开始执行 ===")

        // 确保前台服务正在运行
        ensureKeepAliveServiceRunning()

        currentJob = serviceScope.launch {
            try {
                val result = doWork()

                if (result) {
                    println("[DakaJobService] 任务执行成功")
                    jobFinished(params, false) // false = 不需要重试
                } else {
                    println("[DakaJobService] 任务执行失败，需要重试")
                    jobFinished(params, true) // true = 需要重试
                }
            } catch (e: Exception) {
                println("[DakaJobService] 任务异常: ${e.message}")
                e.printStackTrace()
                jobFinished(params, true) // 异常时重试
            }
        }

        return true // true = 有异步任务在执行
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        println("[DakaJobService] 任务被系统停止")
        currentJob?.cancel()
        return true // true = 需要重新调度
    }

    private suspend fun doWork(): Boolean {
        try {
            DiagnosticsStore.init(applicationContext)
            val settingsRepository = SettingsRepository(applicationContext)
            val intervalMinutes = settingsRepository.checkIntervalMinutes.first().let { minutes ->
                if (minutes < AppConstants.CHECK_INTERVAL_MINUTES) AppConstants.CHECK_INTERVAL_MINUTES else minutes
            }

            // 始终使用手动模式
            DiagnosticsStore.recordJobCheck("手动模式：进入手动检查")
            return checkManualMode(intervalMinutes)
        } catch (e: Exception) {
            println("[DakaJobService] 异常: ${e.message}")
            e.printStackTrace()
            return false
        }
    }

    private suspend fun checkManualMode(intervalMinutes: Int): Boolean {
        val dataStore = applicationContext.jobDataStore
        val manualPrefs = dataStore.data.first()
        val lastNotifiedPeriod = manualPrefs[LAST_NOTIFIED_PERIOD_KEY] ?: ""
        val lastNotifiedTime = manualPrefs[LAST_NOTIFIED_TIME_KEY] ?: 0L
        val currentDate = java.time.LocalDate.now().toString()
        val currentTime = java.time.LocalTime.now()

        val manualSignManager = ManualSignManager(applicationContext)
        val records = manualSignManager.getTodayRecords()
        val completedCount = records.count { it.completed }

        // 更新缓存供提醒页面显示
        SignCacheManager.init(applicationContext)
        SignCacheManager.isNewDay()
        SignCacheManager.saveSignCount(completedCount)
        records.forEach { record ->
            if (record.completed) {
                SignCacheManager.savePeriodCompleted(record.periodIndex)
            }
        }

        val currentPeriod = SignChecker.getCurrentPeriod(currentTime, applicationContext)
        if (currentPeriod == null) {
            println("[DakaJobService] 手动模式 - 当前不在打卡时间段内，跳过检查")
            DiagnosticsStore.recordJobCheck("手动模式：不在时段 -> 跳过")
            return true
        }

        val currentPeriodKey = "${currentDate}_${currentPeriod.signIndex}"
        // 关闭弹窗后 2 分钟内强制锁定 + 同分钟内禁止二次弹窗
        val nowMillisLock = System.currentTimeMillis()
        val lockMillis = 2 * 60 * 1000L
        val nowMinuteKey = nowMillisLock / 60000L
        SignCacheManager.init(applicationContext)
        val lastDismiss = SignCacheManager.getLastDismissTime()
        val lastDismissMinute = SignCacheManager.getLastDismissMinuteKey()
        if (lastDismissMinute > 0 && lastDismissMinute == nowMinuteKey) {
            val remain = 60 - (java.time.Instant.ofEpochMilli(nowMillisLock).atZone(java.time.ZoneId.systemDefault()).second)
            DiagnosticsStore.recordLockRemaining("同分钟锁定: 剩余${remain}秒")
            println("[DakaJobService] 手动模式 - 同分钟内已关闭弹窗，跳过提醒")
            DiagnosticsStore.recordJobCheck("手动模式：同分钟内锁定 -> 跳过")
            return true
        }
        if (lastDismiss > 0 && (nowMillisLock - lastDismiss) < lockMillis) {
            val remain = ((lockMillis - (nowMillisLock - lastDismiss)) / 1000).coerceAtLeast(0)
            DiagnosticsStore.recordLockRemaining("2分钟锁定: 剩余${remain}秒")
            println("[DakaJobService] 手动模式 - 关闭弹窗后2分钟内，跳过提醒")
            DiagnosticsStore.recordJobCheck("手动模式：关闭弹窗后2分钟内 -> 跳过")
            return true
        }
        val nowMillis = System.currentTimeMillis()
        val intervalMillis = intervalMinutes * 60 * 1000L
        if (lastNotifiedPeriod == currentPeriodKey && (nowMillis - lastNotifiedTime) < intervalMillis) {
            println("[DakaJobService] 手动模式 - 时段 ${currentPeriod.name} ${intervalMinutes}分钟内已提醒过，跳过提醒")
            DiagnosticsStore.recordJobCheck("手动模式：${intervalMinutes}分钟内已提醒过 -> 跳过")
            return true
        }

        val isPeriodCompleted = records.firstOrNull { it.periodIndex == currentPeriod.signIndex }?.completed ?: false
        println("[DakaJobService] 手动模式 - 时段 ${currentPeriod.name} 是否完成: $isPeriodCompleted")

        // 更新缓存（便于排查）
        dataStore.edit { preferences ->
            preferences[LAST_SIGN_COUNT_KEY] = completedCount
            preferences[LAST_CHECK_PERIOD_KEY] = currentPeriod.signIndex
            preferences[LAST_CHECK_DATE_KEY] = currentDate
        }

        if (!isPeriodCompleted) {
            val (blocked, reason) = ReminderGate.shouldBlock(applicationContext, "Job")
            if (blocked) {
                DiagnosticsStore.recordJobCheck(reason ?: "Job锁定")
                return true
            }
            println("[DakaJobService] 手动模式 - 需要提醒！")
            DiagnosticsStore.recordJobCheck("手动模式：未完成 -> 提醒")
            val notificationHelper = NotificationHelper(applicationContext)
            notificationHelper.showReminder(completedCount)
            ReminderGate.markTriggered(applicationContext)
            dataStore.edit { preferences ->
                preferences[LAST_NOTIFIED_PERIOD_KEY] = currentPeriodKey
                preferences[LAST_NOTIFIED_TIME_KEY] = System.currentTimeMillis()
            }
            println("[DakaJobService] 手动模式 - 已记录提醒时段: $currentPeriodKey")
        } else {
            println("[DakaJobService] 手动模式 - 当前时段已完成，不需要提醒")
            DiagnosticsStore.recordJobCheck("手动模式：已完成 -> 不提醒")
        }

        return true
    }

    private fun ensureKeepAliveServiceRunning() {
        try {
            val serviceIntent = Intent(applicationContext, KeepAliveService::class.java).apply {
                action = KeepAliveService.ACTION_START
            }
            applicationContext.startForegroundService(serviceIntent)
        } catch (e: Exception) {
            // 服务可能已在运行，忽略错误
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        currentJob?.cancel()
    }
}
