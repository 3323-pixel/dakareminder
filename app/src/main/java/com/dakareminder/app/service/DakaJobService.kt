package com.dakareminder.app.service

import com.dakareminder.app.util.ReminderRuntime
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
import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.data.TimePeriodCache
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.util.AppConstants
import com.dakareminder.app.util.SignCacheManager
import com.dakareminder.app.util.SignChecker
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ExactAlarmScheduler
import com.dakareminder.app.util.ReminderCoordinator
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
        fun scheduleJob(context: Context, intervalMinutes: Int = JOB_INTERVAL_MINUTES) {
            if (!ReminderRuntime.isEnabled(context)) return
            val jobScheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            jobScheduler.cancel(JOB_ID)

            val componentName = ComponentName(context, DakaJobService::class.java)

            val builder = JobInfo.Builder(JOB_ID, componentName)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .setPersisted(true)
                .setRequiresDeviceIdle(false)
                .setRequiresCharging(false)
                .setBackoffCriteria(
                    30 * 1000L, // 30秒后重试
                    JobInfo.BACKOFF_POLICY_LINEAR
                )

            val safeMinutes = if (intervalMinutes < AppConstants.SYSTEM_PERIODIC_MIN_MINUTES) {
                AppConstants.SYSTEM_PERIODIC_MIN_MINUTES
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
        if (!ReminderRuntime.isEnabled(this)) return false
        println("=== [DakaJobService] 任务开始执行 ===")

        // 确保前台服务与短信/通知监听自愈重绑
        ensureKeepAliveServiceRunning()
        com.dakareminder.app.data.SpotCheckManager.ensureBackgroundWatchersAlive(this)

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
        return ReminderRuntime.isEnabled(this) // 主动关闭后不重新调度
    }

    private suspend fun doWork(): Boolean {
        try {
            DiagnosticsStore.init(applicationContext)
            TimePeriodCache.refresh(applicationContext)
            SettingsCache.refresh(applicationContext)
            val settingsRepository = SettingsRepository(applicationContext)
            val intervalMinutes = settingsRepository.checkIntervalMinutes.first().let { minutes ->
                if (minutes < AppConstants.MIN_CHECK_INTERVAL_MINUTES) AppConstants.MIN_CHECK_INTERVAL_MINUTES else minutes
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
        runCatching {
            com.dakareminder.app.data.SpotCheckManager.checkActiveTaskInBackground(applicationContext)
        }
        val currentDate = java.time.LocalDate.now().toString()
        val currentTime = java.time.LocalTime.now()

        val manualSignManager = ManualSignManager(applicationContext)
        val records = manualSignManager.getTodayRecords()
        val completedCount = records.count { it.completed }
        val dataStore = applicationContext.jobDataStore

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

        val isPeriodCompleted = records.firstOrNull { it.periodStableId == currentPeriod.stableId }?.completed ?: false
        println("[DakaJobService] 手动模式 - 时段 ${currentPeriod.name} 是否完成: $isPeriodCompleted")

        // 更新缓存（便于排查）
        dataStore.edit { preferences ->
            preferences[LAST_SIGN_COUNT_KEY] = completedCount
            preferences[LAST_CHECK_PERIOD_KEY] = currentPeriod.signIndex
            preferences[LAST_CHECK_DATE_KEY] = currentDate
        }

        if (!isPeriodCompleted) {
            val decision = ReminderCoordinator.evaluate(applicationContext, "Job", currentPeriod.signIndex, intervalMinutes)
            if (!decision.shouldNotify) {
                DiagnosticsStore.recordJobCheck(decision.reason)
                val lastReminded = com.dakareminder.app.util.ReminderStateRepository
                    .getPeriodState(applicationContext, currentPeriod.signIndex).lastRemindedAt
                ExactAlarmScheduler.scheduleNextFollowUpAlarm(
                    applicationContext,
                    currentPeriod.signIndex,
                    lastReminded
                )
                return true
            }
            println("[DakaJobService] 手动模式 - 需要提醒！")
            val (alarmTitle, msg) = com.dakareminder.app.util.CheckInRuleEngine.buildAlarmTitleAndMessage(
                targetPeriod = currentPeriod,
                allPeriods = SignChecker.getAllPeriods(applicationContext),
                ruleCfg = SettingsCache.getCheckInRuleConfig()
            )
            DiagnosticsStore.recordJobCheck(if (alarmTitle == "极限时间预警") "手动模式：极限截止冲刺提醒" else "手动模式：未完成 -> 提醒")
            AlarmService.startAlarm(applicationContext, title = alarmTitle, message = msg, periodIndex = currentPeriod.signIndex)
            ReminderCoordinator.markTriggered(applicationContext, currentPeriod.signIndex, "Job")
            ExactAlarmScheduler.scheduleNextFollowUpAlarm(applicationContext, currentPeriod.signIndex)
            println("[DakaJobService] 手动模式 - 已记录提醒时段: ${currentDate}_${currentPeriod.signIndex}")
        } else {
            println("[DakaJobService] 手动模式 - 当前时段已完成，不需要提醒")
            DiagnosticsStore.recordJobCheck("手动模式：已完成 -> 不提醒")
        }

        return true
    }

    private fun ensureKeepAliveServiceRunning() {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(applicationContext)) return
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
