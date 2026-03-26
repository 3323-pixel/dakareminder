package com.example.dakav2.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.dakav2.api.DakaApi
import com.example.dakav2.api.ServerChanApi
import com.example.dakav2.data.ManualSignManager
import com.example.dakav2.data.SettingsRepository
import com.example.dakav2.service.AlarmService
import com.example.dakav2.util.CurlParser
import com.example.dakav2.util.DiagnosticsStore
import com.example.dakav2.util.ExactAlarmScheduler
import com.example.dakav2.util.SignCacheManager
import com.example.dakav2.util.SignChecker
import com.example.dakav2.util.ReminderGate
import com.example.dakav2.service.jobDataStore
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

/**
 * 精确闘钟接收器
 * 在打卡时间点准确触发，检查是否需要提醒
 */
class AlarmReceiver : BroadcastReceiver() {

    private val LAST_NOTIFIED_PERIOD_KEY = stringPreferencesKey("last_notified_period")
    private val LAST_NOTIFIED_TIME_KEY = longPreferencesKey("last_notified_time")

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != "com.example.daka.EXACT_ALARM" &&
            action != ExactAlarmScheduler.ACTION_GUARDIAN_CHECK &&
            action != ExactAlarmScheduler.ACTION_FOLLOW_UP_ALARM) {
            return
        }

        val periodIndex = intent.getIntExtra("period_index", -1)
        println("[AlarmReceiver] 收到闹钟: action=$action, periodIndex=$periodIndex, time=${java.time.LocalDateTime.now()}")
        DiagnosticsStore.init(context)

        if (periodIndex == -1) {
            println("[AlarmReceiver] periodIndex=-1，忽略")
            return
        }

        if (action == ExactAlarmScheduler.ACTION_GUARDIAN_CHECK) {
            // 家属通知闹钟：重新调度明天并检查是否需要通知家属
            ExactAlarmScheduler.rescheduleGuardianAlarmForTomorrow(context, periodIndex)

            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    checkAndNotifyGuardian(context, periodIndex)
                } catch (e: Exception) {
                    println("[AlarmReceiver] 家属通知异常: ${e.message}")
                    e.printStackTrace()
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }

        // 常规打卡提醒闹钟 / 时段内补提醒闹钟
        DiagnosticsStore.recordAlarmReceiver(periodIndex)

        if (action == "com.example.daka.EXACT_ALARM") {
            // 仅时段开始闹钟需要重调度到明天
            ExactAlarmScheduler.rescheduleAlarmForTomorrow(context, periodIndex)
            println("[AlarmReceiver] 已重新调度明天闹钟: periodIndex=$periodIndex")
        }

        // 使用 goAsync 让 BroadcastReceiver 可以执行异步操作
        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                checkAndNotify(context, periodIndex)
            } catch (e: Exception) {
                println("[AlarmReceiver] 异常: ${e.message}")
                e.printStackTrace()
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun checkAndNotify(context: Context, periodIndex: Int) {
        // 手动模式：直接检查本地记录
        val settingsRepository = SettingsRepository(context)
        val isManualMode = settingsRepository.isManualMode.first()
        println("[AlarmReceiver] isManualMode=$isManualMode, periodIndex=$periodIndex")
        if (isManualMode) {
            val manualSignManager = ManualSignManager(context)
            val records = manualSignManager.getTodayRecords()
            val isPeriodCompleted = records.firstOrNull { it.periodIndex == periodIndex }?.completed ?: false

            println("[AlarmReceiver] 手动模式 - records=${records.map { "${it.periodIndex}:${it.completed}" }}")
            println("[AlarmReceiver] 手动模式 - 时段 $periodIndex 是否完成: $isPeriodCompleted")
            if (!isPeriodCompleted) {
                val (blocked, reason) = ReminderGate.shouldBlock(context, "AlarmReceiver")
                if (blocked) {
                    DiagnosticsStore.recordAlarmDecision(reason ?: "AlarmReceiver锁定")
                    ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, periodIndex)
                    return
                }
                println("[AlarmReceiver] 手动模式 - 需要提醒！触发闹钟服务")
                DiagnosticsStore.recordAlarmDecision("手动模式：未完成 -> 提醒")
                AlarmService.startAlarm(context)
                ReminderGate.markTriggered(context)
                // 记录提醒，防止短时间内重复弹窗
                val currentDate = java.time.LocalDate.now().toString()
                val currentPeriodKey = "${currentDate}_${periodIndex}"
                context.jobDataStore.edit { prefs ->
                    prefs[LAST_NOTIFIED_PERIOD_KEY] = currentPeriodKey
                    prefs[LAST_NOTIFIED_TIME_KEY] = System.currentTimeMillis()
                }
                ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, periodIndex)
            } else {
                println("[AlarmReceiver] 手动模式 - 已完成打卡，无需提醒")
                DiagnosticsStore.recordAlarmDecision("手动模式：已完成 -> 不提醒")
                ExactAlarmScheduler.cancelFollowUpAlarm(context, periodIndex)
            }
            return
        }

        // 读取 curl 命令
        val curlCommand = CurlParser.readCurl(context)
        if (curlCommand.isNullOrBlank()) {
            println("[AlarmReceiver] 未配置 curl 命令，跳过检查")
            DiagnosticsStore.recordAlarmDecision("自动模式：未配置curl -> 跳过")
            return
        }

        // 解析 Authorization
        val authorization = CurlParser.parseAuthorization(curlCommand)
        if (authorization.isNullOrEmpty()) {
            println("[AlarmReceiver] curl 命令中未找到 Authorization，跳过检查")
            DiagnosticsStore.recordAlarmDecision("自动模式：缺少Authorization -> 跳过")
            return
        }

        // 请求服务器确认打卡状态
        val api = DakaApi(context)
        val result = api.getSignStatus()

        result.fold(
            onSuccess = { signStatus ->
                val isPeriodCompleted = when (periodIndex) {
                    0 -> signStatus.data.index0Submit
                    1 -> signStatus.data.index1Submit
                    2 -> signStatus.data.index2Submit
                    else -> true
                }

                println("[AlarmReceiver] 时段 $periodIndex 是否完成: $isPeriodCompleted")

                if (!isPeriodCompleted) {
                    val (blocked, reason) = ReminderGate.shouldBlock(context, "AlarmReceiver")
                    if (blocked) {
                        DiagnosticsStore.recordAlarmDecision(reason ?: "AlarmReceiver锁定")
                        ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, periodIndex)
                        return
                    }
                    println("[AlarmReceiver] 需要提醒！触发闹钟服务")
                    DiagnosticsStore.recordAlarmDecision("自动模式：未完成 -> 提醒")
                    AlarmService.startAlarm(context)
                    ReminderGate.markTriggered(context)
                    // 记录提醒，防止短时间内重复弹窗
                    val currentDate = java.time.LocalDate.now().toString()
                    val currentPeriodKey = "${currentDate}_${periodIndex}"
                    context.jobDataStore.edit { prefs ->
                        prefs[LAST_NOTIFIED_PERIOD_KEY] = currentPeriodKey
                        prefs[LAST_NOTIFIED_TIME_KEY] = System.currentTimeMillis()
                    }
                    ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, periodIndex)
                } else {
                    println("[AlarmReceiver] 已完成打卡，无需提醒")
                    DiagnosticsStore.recordAlarmDecision("自动模式：已完成 -> 不提醒")
                    ExactAlarmScheduler.cancelFollowUpAlarm(context, periodIndex)
                }
            },
            onFailure = { e ->
                println("[AlarmReceiver] 网络请求失败: ${e.message}")
                DiagnosticsStore.recordAlarmDecision("自动模式：网络失败 -> 使用缓存")
                // 网络失败时，基于缓存判断是否需要提醒
                SignCacheManager.init(context)
                SignCacheManager.isNewDay()
                val isPeriodCompleted = SignCacheManager.isPeriodCompleted(periodIndex)
                println("[AlarmReceiver] 缓存时段完成状态: $isPeriodCompleted")

                if (!isPeriodCompleted) {
                    val (blocked, reason) = ReminderGate.shouldBlock(context, "AlarmReceiver")
                    if (blocked) {
                        DiagnosticsStore.recordAlarmDecision(reason ?: "AlarmReceiver锁定")
                        ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, periodIndex)
                        return
                    }
                    println("[AlarmReceiver] 基于缓存判断需要提醒")
                    DiagnosticsStore.recordAlarmDecision("自动模式：缓存未完成 -> 提醒")
                    AlarmService.startAlarm(context)
                    ReminderGate.markTriggered(context)
                    // 记录提醒，防止短时间内重复弹窗
                    val currentDate = java.time.LocalDate.now().toString()
                    val currentPeriodKey = "${currentDate}_${periodIndex}"
                    context.jobDataStore.edit { prefs ->
                        prefs[LAST_NOTIFIED_PERIOD_KEY] = currentPeriodKey
                        prefs[LAST_NOTIFIED_TIME_KEY] = System.currentTimeMillis()
                    }
                    ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, periodIndex)
                } else {
                    ExactAlarmScheduler.cancelFollowUpAlarm(context, periodIndex)
                }
            }
        )
    }

    /**
     * 检查时段打卡状态，未完成则通过 Server酱 通知家属
     */
    private suspend fun checkAndNotifyGuardian(context: Context, periodIndex: Int) {
        val settingsRepository = SettingsRepository(context)

        // 检查家属通知是否启用
        val guardianEnabled = settingsRepository.guardianEnabled.first()
        if (!guardianEnabled) {
            println("[AlarmReceiver] 家属通知未启用，跳过")
            return
        }

        val sendKey = settingsRepository.guardianSendKey.first()
        if (sendKey.isBlank()) {
            println("[AlarmReceiver] 家属 SendKey 未配置，跳过")
            return
        }

        // 检查打卡完成状态
        val isManualMode = settingsRepository.isManualMode.first()
        val isPeriodCompleted = if (isManualMode) {
            val manualSignManager = ManualSignManager(context)
            val records = manualSignManager.getTodayRecords()
            records.firstOrNull { it.periodIndex == periodIndex }?.completed ?: false
        } else {
            // 自动模式：尝试网络检查，失败则用缓存
            val curlCommand = CurlParser.readCurl(context)
            if (!curlCommand.isNullOrBlank()) {
                val api = DakaApi(context)
                val result = api.getSignStatus()
                result.fold(
                    onSuccess = { signStatus ->
                        when (periodIndex) {
                            0 -> signStatus.data.index0Submit
                            1 -> signStatus.data.index1Submit
                            2 -> signStatus.data.index2Submit
                            else -> true
                        }
                    },
                    onFailure = {
                        SignCacheManager.init(context)
                        SignCacheManager.isPeriodCompleted(periodIndex)
                    }
                )
            } else {
                SignCacheManager.init(context)
                SignCacheManager.isPeriodCompleted(periodIndex)
            }
        }

        println("[AlarmReceiver] 家属通知检查: periodIndex=$periodIndex, completed=$isPeriodCompleted")

        if (isPeriodCompleted) {
            println("[AlarmReceiver] 已完成打卡，无需通知家属")
            return
        }

        // 获取时段名称
        val periods = SignChecker.getAllPeriods(context)
        val periodName = periods.firstOrNull { it.signIndex == periodIndex }?.name ?: "时段$periodIndex"

        val guardianName = settingsRepository.guardianName.first()
        val displayName = guardianName.ifBlank { "被监护人" }

        val title = "${displayName}${periodName}还未打卡"
        val desp = "${displayName}的${periodName}打卡时段即将结束（剩余15分钟），目前尚未完成打卡，请提醒。"

        val result = ServerChanApi.send(sendKey, title, desp)
        result.fold(
            onSuccess = {
                println("[AlarmReceiver] 家属通知发送成功: $title")
            },
            onFailure = { e ->
                println("[AlarmReceiver] 家属通知发送失败: ${e.message}")
            }
        )
    }
}
