package com.dakareminder.app.receiver

import com.dakareminder.app.util.ReminderRuntime
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dakareminder.app.api.ServerChanApi
import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.TimePeriodCache
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ExactAlarmScheduler
import com.dakareminder.app.util.ReminderStateRepository
import com.dakareminder.app.util.SignChecker
import com.dakareminder.app.util.ReminderCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * 精确闘钟接收器
 * 在打卡时间点准确触发，检查是否需要提醒
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!ReminderRuntime.isEnabled(context)) return
        val action = intent.action
        if (action != "com.example.daka.EXACT_ALARM" &&
            action != ExactAlarmScheduler.ACTION_GUARDIAN_CHECK &&
            action != ExactAlarmScheduler.ACTION_FOLLOW_UP_ALARM &&
            action != ExactAlarmScheduler.ACTION_DEADLINE_WARNING_ALARM) {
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

        val skipReschedule = intent.getBooleanExtra("skip_reschedule", false)
        if (action == "com.example.daka.EXACT_ALARM" && !skipReschedule) {
            ExactAlarmScheduler.rescheduleAlarmForTomorrow(context, periodIndex)
            println("[AlarmReceiver] 已重新调度明天闹钟: periodIndex=$periodIndex")
        }

        val isDeadlineWarning = action == ExactAlarmScheduler.ACTION_DEADLINE_WARNING_ALARM
        try {
            runBlocking {
                TimePeriodCache.refresh(context)
                SettingsCache.refresh(context)
                checkAndNotify(context, periodIndex, isDeadlineWarning)
            }
        } catch (e: Exception) {
            val reason = "提醒处理失败：${e.javaClass.simpleName}: ${e.message}"
            DiagnosticsStore.recordAlarmDecision(reason)
            println("[AlarmReceiver] $reason")
            e.printStackTrace()
            ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, periodIndex)
        }
    }

    private suspend fun checkAndNotify(
        context: Context,
        periodIndex: Int,
        isDeadlineWarning: Boolean = false
    ) {
        val settingsRepository = SettingsRepository(context)
        val intervalMinutes = settingsRepository.checkIntervalMinutes.first()
            .coerceAtLeast(com.dakareminder.app.util.AppConstants.MIN_CHECK_INTERVAL_MINUTES)

        val manualSignManager = ManualSignManager(context)
        val records = manualSignManager.getTodayRecords()
        val allPeriods = SignChecker.getAllPeriods(context)
        val targetPeriod = allPeriods.firstOrNull { it.signIndex == periodIndex }
        val isPeriodCompleted = records.firstOrNull {
            it.periodStableId == targetPeriod?.stableId
        }?.completed ?: false

        println("[AlarmReceiver] records=${records.map { "${it.periodIndex}:${it.completed}" }}")
        println("[AlarmReceiver] 时段 $periodIndex 是否完成: $isPeriodCompleted, isDeadlineWarning=$isDeadlineWarning")
        if (!isPeriodCompleted) {
            val nowMillis = System.currentTimeMillis()
            val unlockAt = targetPeriod?.earliestAllowedSignMillis
            if (unlockAt != null && nowMillis < unlockAt) {
                val unlockText = com.dakareminder.app.util.CheckInRuleEngine.formatMillisHm(unlockAt)
                DiagnosticsStore.recordAlarmDecision("未满间隔冷却中，已顺延至 $unlockText")
                ExactAlarmScheduler.scheduleAllAlarms(context)
                return
            }
            if (targetPeriod?.impossibleToday == true || targetPeriod?.missedWindow == true) {
                DiagnosticsStore.recordAlarmDecision("已超过本次极限截止时间或跨过今日 -> 重新调度下一档")
                ExactAlarmScheduler.scheduleAllAlarms(context)
                return
            }
            if (targetPeriod?.waitingPreviousSlotName != null) {
                DiagnosticsStore.recordAlarmDecision("等待前序「${targetPeriod.waitingPreviousSlotName}」完成后动态顺延 -> 跳过")
                return
            }
            if (targetPeriod != null && targetPeriod.exactStartTriggerMillis > nowMillis + 15_000L) {
                val startText = com.dakareminder.app.util.CheckInRuleEngine.formatMillisHm(targetPeriod.exactStartTriggerMillis)
                DiagnosticsStore.recordAlarmDecision("尚未到达生效起点 $startText -> 重新对齐闹钟")
                ExactAlarmScheduler.scheduleAllAlarms(context)
                return
            }

            if (isDeadlineWarning) {
                val lastReminded = ReminderStateRepository.getPeriodState(context, periodIndex).lastRemindedAt
                if (lastReminded > 0L && (nowMillis - lastReminded) < 45_000L) {
                    DiagnosticsStore.recordAlarmDecision("45秒内刚响铃，跳过重叠极限预警")
                    return
                }
            } else {
                val decision = ReminderCoordinator.evaluate(context, "AlarmReceiver", periodIndex, intervalMinutes)
                if (!decision.shouldNotify) {
                    DiagnosticsStore.recordAlarmDecision(decision.reason)
                    val lastReminded = ReminderStateRepository.getPeriodState(context, periodIndex).lastRemindedAt
                    ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, periodIndex, lastReminded)
                    return
                }
            }

            println("[AlarmReceiver] 需要提醒！触发闹钟服务")
            val ruleCfg = SettingsCache.getCheckInRuleConfig()
            val isIntervalMode = ruleCfg.resolvedMode() != com.dakareminder.app.util.CheckInRuleMode.FIXED
            val isUrgentSurvival = isIntervalMode &&
                targetPeriod != null &&
                targetPeriod.survivalDeadlineMillis > nowMillis &&
                (targetPeriod.survivalDeadlineMillis - nowMillis) <= 35 * 60_000L

            val alarmTitle = if (isUrgentSurvival) "极限时间预警" else "打卡提醒"
            val msg = if (isUrgentSurvival && targetPeriod != null) {
                val limitText = com.dakareminder.app.util.CheckInRuleEngine.formatSurvivalDeadlineHm(targetPeriod.survivalDeadlineMillis)
                val remainMins = ((targetPeriod.survivalDeadlineMillis - nowMillis + 59_999L) / 60_000L).coerceAtLeast(1L)
                val totalSlots = allPeriods.size
                val maxAchievable = allPeriods.count {
                    it.completed || (!it.impossibleToday && !it.missedWindow && nowMillis < it.latestDeadlineMillis)
                }
                val consequence = if (maxAchievable >= totalSlots) {
                    "超过 $limitText 今日将无法打满 ${totalSlots} 次"
                } else {
                    "超过 $limitText 将再缺一次（今日最多仅剩 ${maxAchievable} 次）"
                }
                "紧急！「${targetPeriod.name}」最晚极限 $limitText（仅剩 ${remainMins} 分钟），$consequence！"
            } else if (targetPeriod != null && ruleCfg.effectiveMinIntervalMinutes() > 0 && periodIndex > 0) {
                val limitHint = if (targetPeriod.survivalDeadlineMillis > 0L) {
                    "（最晚极限 ${com.dakareminder.app.util.CheckInRuleEngine.formatSurvivalDeadlineHm(targetPeriod.survivalDeadlineMillis)}）"
                } else ""
                "「${targetPeriod.name}」间隔已满足$limitHint，请前往官方平台打卡并回本应用确认"
            } else if (targetPeriod != null) {
                val limitHint = if (isIntervalMode && targetPeriod.survivalDeadlineMillis > 0L) {
                    "（最晚极限 ${com.dakareminder.app.util.CheckInRuleEngine.formatSurvivalDeadlineHm(targetPeriod.survivalDeadlineMillis)}）"
                } else ""
                "请及时完成「${targetPeriod.name}」$limitHint，完成后回本应用验证确认"
            } else {
                "请及时完成今日打卡"
            }

            DiagnosticsStore.recordAlarmDecision(if (isUrgentSurvival) "极限截止冲刺强提醒" else "未完成 -> 提醒")
            AlarmService.startAlarm(context, title = alarmTitle, message = msg, periodIndex = periodIndex)
            ReminderCoordinator.markTriggered(context, periodIndex, "AlarmReceiver")
            ExactAlarmScheduler.scheduleNextFollowUpAlarm(context, periodIndex)
        } else {
            println("[AlarmReceiver] 已完成打卡，无需提醒")
            DiagnosticsStore.recordAlarmDecision("已完成 -> 不提醒")
            ExactAlarmScheduler.cancelFollowUpAlarm(context, periodIndex)
        }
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
        val manualSignManager = ManualSignManager(context)
        val records = manualSignManager.getTodayRecords()
        val targetPeriod = SignChecker.getAllPeriods(context).firstOrNull { it.signIndex == periodIndex }
        val isPeriodCompleted =
            records.firstOrNull { it.periodStableId == targetPeriod?.stableId }?.completed ?: false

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

        val nowStr = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val result = ServerChanApi.send(sendKey, title, desp)
        result.fold(
            onSuccess = {
                settingsRepository.saveLastGuardianPushSummary("$nowStr 推送成功 · ${periodName}未打卡预警")
                println("[AlarmReceiver] 家属通知发送成功: $title")
            },
            onFailure = { e ->
                settingsRepository.saveLastGuardianPushSummary("$nowStr 推送失败 · ${e.message}")
                println("[AlarmReceiver] 家属通知发送失败: ${e.message}")
            }
        )
    }
}
