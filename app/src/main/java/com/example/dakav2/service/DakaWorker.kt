package com.example.dakav2.service

import android.content.Context
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.dakav2.api.DakaApi
import com.example.dakav2.data.ManualSignManager
import com.example.dakav2.data.SettingsRepository
import com.example.dakav2.util.CurlParser
import com.example.dakav2.util.SignChecker
import com.example.dakav2.util.DiagnosticsStore
import com.example.dakav2.util.AppConstants
import com.example.dakav2.util.SignCacheManager
import com.example.dakav2.util.ReminderGate
import kotlinx.coroutines.flow.first

val Context.workerDataStore: DataStore<Preferences> by preferencesDataStore(name = "worker_cache")

class DakaWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    companion object {
        private val LAST_SIGN_COUNT_KEY = intPreferencesKey("last_sign_count")
        private val LAST_NOTIFIED_PERIOD_KEY = stringPreferencesKey("last_notified_period")
        private val LAST_NOTIFIED_TIME_KEY = longPreferencesKey("last_notified_time")
    }

    override suspend fun doWork(): Result {
        // 确保前台服务正在运行
        ensureKeepAliveServiceRunning()

        try {
            DiagnosticsStore.init(context)
            // 检查是否为手动模式
            val settingsRepository = SettingsRepository(context)
            val isManualMode = settingsRepository.isManualMode.first()

            if (isManualMode) {
                println("[DakaWorker] 手动模式，使用本地打卡记录检查")
                DiagnosticsStore.recordWorkerCheck("手动模式：进入手动检查")
                return checkManualMode()
            } else {
                println("[DakaWorker] 自动模式，使用接口检查")
                DiagnosticsStore.recordWorkerCheck("自动模式：进入自动检查")
                return checkAutoMode()
            }
        } catch (e: Exception) {
            println("[DakaWorker] 异常: ${e.message}")
            e.printStackTrace()
            DiagnosticsStore.recordWorkerCheck("异常：${e.message}")
            return Result.retry()
        }
    }

    /**
     * 手动模式检查
     */
    private suspend fun checkManualMode(): Result {
        val manualSignManager = ManualSignManager(context)
        val records = manualSignManager.getTodayRecords()
        val currentTime = java.time.LocalTime.now()
        val currentDate = java.time.LocalDate.now().toString()
        val dataStore = context.jobDataStore
        val lastNotifiedPeriod = dataStore.data.first()[LAST_NOTIFIED_PERIOD_KEY] ?: ""
        val lastNotifiedTime = dataStore.data.first()[LAST_NOTIFIED_TIME_KEY] ?: 0L
        val intervalMillis = AppConstants.CHECK_INTERVAL_MINUTES * 60 * 1000L

        // 关闭弹窗后 2 分钟内强制锁定 + 同分钟内禁止二次弹窗
        val nowMillisLock = System.currentTimeMillis()
        val lockMillis = 2 * 60 * 1000L
        val nowMinuteKey = nowMillisLock / 60000L
        SignCacheManager.init(context)
        val lastDismiss = SignCacheManager.getLastDismissTime()
        val lastDismissMinute = SignCacheManager.getLastDismissMinuteKey()
        if (lastDismissMinute > 0 && lastDismissMinute == nowMinuteKey) {
            val remain = 60 - (java.time.Instant.ofEpochMilli(nowMillisLock).atZone(java.time.ZoneId.systemDefault()).second)
            DiagnosticsStore.recordLockRemaining("同分钟锁定: 剩余${remain}秒")
            println("[DakaWorker] 手动模式 - 同分钟内已关闭弹窗，跳过提醒")
            DiagnosticsStore.recordWorkerCheck("手动模式：同分钟内锁定 -> 跳过")
            return Result.success()
        }
        if (lastDismiss > 0 && (nowMillisLock - lastDismiss) < lockMillis) {
            val remain = ((lockMillis - (nowMillisLock - lastDismiss)) / 1000).coerceAtLeast(0)
            DiagnosticsStore.recordLockRemaining("2分钟锁定: 剩余${remain}秒")
            println("[DakaWorker] 手动模式 - 关闭弹窗后2分钟内，跳过提醒")
            DiagnosticsStore.recordWorkerCheck("手动模式：关闭弹窗后2分钟内 -> 跳过")
            return Result.success()
        }

        // 找到当前时段
        val currentPeriod = SignChecker.getCurrentPeriod(currentTime, context)

        if (currentPeriod == null) {
            println("[DakaWorker] 手动模式 - 当前不在打卡时段内")
            DiagnosticsStore.recordWorkerCheck("手动模式：不在时段 -> 跳过")
            return Result.success()
        }

        val currentPeriodKey = "${currentDate}_${currentPeriod.signIndex}"
        val nowMillis = System.currentTimeMillis()
        if (lastNotifiedPeriod == currentPeriodKey && (nowMillis - lastNotifiedTime) < intervalMillis) {
            println("[DakaWorker] 手动模式 - ${AppConstants.CHECK_INTERVAL_MINUTES}分钟内已提醒过，跳过")
            DiagnosticsStore.recordWorkerCheck("手动模式：${AppConstants.CHECK_INTERVAL_MINUTES}分钟内已提醒过 -> 跳过")
            return Result.success()
        }

        // 检查当前时段是否已完成
        val isPeriodCompleted = records.firstOrNull { it.periodIndex == currentPeriod.signIndex }?.completed ?: false

        println("[DakaWorker] 手动模式 - 当前时段: ${currentPeriod.name}, 是否完成: $isPeriodCompleted")

        if (!isPeriodCompleted) {
            val (blocked, reason) = ReminderGate.shouldBlock(context, "Worker")
            if (blocked) {
                DiagnosticsStore.recordWorkerCheck(reason ?: "Worker锁定")
                return Result.success()
            }
            println("[DakaWorker] 手动模式 - 需要提醒！")
            DiagnosticsStore.recordWorkerCheck("手动模式：未完成 -> 提醒")

            // 计算已完成的时段数量
            val completedCount = records.count { it.completed }
            val notificationHelper = NotificationHelper(context)
            notificationHelper.showReminder(completedCount)
            ReminderGate.markTriggered(context)

            dataStore.edit { prefs ->
                prefs[LAST_NOTIFIED_PERIOD_KEY] = currentPeriodKey
                prefs[LAST_NOTIFIED_TIME_KEY] = System.currentTimeMillis()
            }
        } else {
            println("[DakaWorker] 手动模式 - 当前时段已完成，不需要提醒")
            DiagnosticsStore.recordWorkerCheck("手动模式：已完成 -> 不提醒")
        }

        return Result.success()
    }

    /**
     * 自动模式检查
     */
    private suspend fun checkAutoMode(): Result {
        try {
            // 从本地文件读取 curl 命令
            val curlCommand = CurlParser.readCurl(context)

            if (curlCommand.isNullOrBlank()) {
                println("[DakaWorker] 未配置 curl 命令，跳过检查")
                DiagnosticsStore.recordWorkerCheck("自动模式：未配置curl -> 跳过")
                return Result.success()
            }

            // 解析 Authorization
            val authorization = CurlParser.parseAuthorization(curlCommand)

            if (authorization.isNullOrEmpty()) {
                println("[DakaWorker] curl 命令中未找到 Authorization，跳过检查")
                DiagnosticsStore.recordWorkerCheck("自动模式：缺少Authorization -> 跳过")
                return Result.success()
            }

            // 检查当前时间
            val currentTime = java.time.LocalTime.now()

            // 找到当前时段
            val currentPeriod = SignChecker.getCurrentPeriod(currentTime, context)

            if (currentPeriod == null) {
                println("[DakaWorker] 当前不在打卡时段内，跳过检查")
                DiagnosticsStore.recordWorkerCheck("自动模式：不在时段 -> 跳过")
                return Result.success()
            }

            println("[DakaWorker] 当前在 ${currentPeriod.name} 时段，开始检查打卡状态...")

            // 请求打卡状态
            val api = DakaApi(context)
            val result = api.getSignStatus()

            result.fold(
                onSuccess = { signStatus ->
                    val signCount = signStatus.data.signCount
                    val currentTimeStr = currentTime.format(
                        java.time.format.DateTimeFormatter.ofPattern("HH:mm")
                    )

                    println("[DakaWorker] 当前时间: $currentTimeStr, 打卡次数: $signCount")

                    // ========== 核心修复：检查当前时段是否已完成 ==========
                    val isPeriodCompleted = when (currentPeriod.signIndex) {
                        0 -> signStatus.data.index0Submit
                        1 -> signStatus.data.index1Submit
                        2 -> signStatus.data.index2Submit
                        else -> true
                    }

                    println("[DakaWorker] 时段 ${currentPeriod.name} 是否已完成: $isPeriodCompleted")

                    // 更新缓存（仅记录打卡次数，用于显示）
                    val dataStore = context.workerDataStore
                    dataStore.edit { preferences ->
                        preferences[LAST_SIGN_COUNT_KEY] = signCount
                    }

                    // 判断是否需要提醒：当前在时段内 且 该时段未完成
                    if (!isPeriodCompleted) {
                        println("[DakaWorker] 需要提醒！当前时段尚未完成打卡")
                        DiagnosticsStore.recordWorkerCheck("自动模式：未完成 -> 提醒")

                        // 计算已完成的时段数量（用于通知显示）
                        val completedPeriods = listOf(
                            signStatus.data.index0Submit,
                            signStatus.data.index1Submit,
                            signStatus.data.index2Submit
                        ).count { it }

                        val notificationHelper = NotificationHelper(context)
                        notificationHelper.showReminder(completedPeriods)
                    } else {
                        println("[DakaWorker] 当前时段已完成，不需要提醒")
                        DiagnosticsStore.recordWorkerCheck("自动模式：已完成 -> 不提醒")
                    }

                    return Result.success()
                },
            onFailure = { e ->
                println("[DakaWorker] 请求失败: ${e.message}")
                DiagnosticsStore.recordWorkerCheck("自动模式：请求失败 -> 重试")
                // 网络错误，这次失败但下次继续重试
                return Result.retry()
            }
        )
        } catch (e: Exception) {
            println("[DakaWorker] 自动模式异常: ${e.message}")
            e.printStackTrace()
            DiagnosticsStore.recordWorkerCheck("自动模式异常：${e.message}")
            return Result.retry()
        }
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
