package com.dakareminder.app.util

import com.dakareminder.app.util.ReminderRuntime
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.dakareminder.app.util.AppConstants
import com.dakareminder.app.receiver.AlarmReceiver
import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.TimePeriodCache
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 精确闹钟调度器
 * 在每个打卡时间段开始时触发精确闹钟，确保提醒不会延迟
 */
object ExactAlarmScheduler {

    private const val REQUEST_CODE_BASE = 1000
    private const val FOLLOW_UP_REQUEST_CODE_BASE = 3000
    private const val GUARDIAN_REQUEST_CODE_BASE = 2000
    private const val DEADLINE_WARN_REQUEST_CODE_BASE = 4000
    const val ACTION_GUARDIAN_CHECK = "com.example.daka.GUARDIAN_CHECK"
    const val ACTION_FOLLOW_UP_ALARM = "com.example.daka.FOLLOW_UP_ALARM"
    const val ACTION_DEADLINE_WARNING_ALARM = "com.example.daka.DEADLINE_WARNING_ALARM"
    private val DEADLINE_WARNING_LEAD_MINUTES = listOf(30, 15, 5)

    // 默认打卡时间点（用于兜底）
    private val DEFAULT_TIME = LocalTime.of(9, 0)

    /**
     * 调度所有打卡时间点的精确闹钟
     */
    fun scheduleAllAlarms(context: Context) {
        if (!ReminderRuntime.isEnabled(context)) return
        DiagnosticsStore.init(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        // 检查是否有精确闹钟权限
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!alarmManager.canScheduleExactAlarms()) {
                println("[ExactAlarmScheduler] canScheduleExactAlarms=false")
                println("[ExactAlarmScheduler] 没有精确闹钟权限，请用户授权")
                DiagnosticsStore.recordExactAlarmPermission("未授权")
                DiagnosticsStore.recordExactAlarmSchedule("未调度：精确闹钟权限未授权")
                return
            } else {
                println("[ExactAlarmScheduler] canScheduleExactAlarms=true")
                DiagnosticsStore.recordExactAlarmPermission("已授权")
            }
        } else {
            DiagnosticsStore.recordExactAlarmPermission("SDK<31：无需授权")
        }

        cancelAllAlarms(context)

        val periods = SignChecker.getAllPeriods(context)
        val nowMillis = System.currentTimeMillis()
        periods.forEach { period ->
            val requestCode = getRequestCode(period.signIndex) ?: return@forEach
            if (period.completed || period.impossibleToday) {
                // 今日已完成或已跨过今日可打上限 -> 直接排明天基准时间
                val baseTime = LocalTime.of(period.baseStartHour, period.baseStartMinute)
                scheduleTomorrowAlarm(context, baseTime, requestCode, period.signIndex)
            } else if (period.exactStartTriggerMillis > nowMillis) {
                scheduleExactMillisAlarm(context, period.exactStartTriggerMillis, requestCode, period.signIndex)
            } else {
                // 今日起点已过（若仍在当前窗口内，由下方 scheduleFollowUpForCurrentPeriodIfNeeded 接管循环提醒）
                val baseTime = LocalTime.of(period.baseStartHour, period.baseStartMinute)
                scheduleTomorrowAlarm(context, baseTime, requestCode, period.signIndex)
            }
        }

        // 调度家属通知闹钟（每个时段有效截止前 15 分钟）
        scheduleGuardianAlarms(context, alarmManager, periods)
        // 调度极限时间冲刺强提醒闹钟（每次极限截止前 30分 / 15分 / 5分）
        scheduleDeadlineWarningAlarms(context, periods)

        println("[ExactAlarmScheduler] 已调度所有精确闹钟")
        DiagnosticsStore.recordExactAlarmSchedule(
            periods.joinToString(separator = " | ") { p ->
                val tag = if (p.completed) "✓" else String.format("%02d:%02d", p.startHour, p.startMinute)
                "${p.name}=$tag"
            }
        )
    }

    suspend fun rescheduleAlarms(context: Context) {
        val appContext = context.applicationContext
        TimePeriodCache.refresh(appContext)
        SettingsCache.refresh(appContext)
        scheduleAllAlarms(appContext)
        scheduleFollowUpForCurrentPeriodIfNeeded(appContext)
    }

    private fun scheduleExactMillisAlarm(
        context: Context,
        triggerAtMillis: Long,
        requestCode: Int,
        periodIndex: Int
    ) {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = "com.example.daka.EXACT_ALARM"
            putExtra("period_index", periodIndex)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            AlarmWakeup.schedule(context, triggerAtMillis, pendingIntent)
            val targetDt = java.time.Instant.ofEpochMilli(triggerAtMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()
            println("[ExactAlarmScheduler] 已调度今日精确闹钟: periodIndex=$periodIndex, time=$targetDt")
        } catch (e: SecurityException) {
            println("[ExactAlarmScheduler] 调度闹钟失败 (权限问题): ${e.message}")
        }
    }

    private fun scheduleTomorrowAlarm(
        context: Context,
        time: LocalTime,
        requestCode: Int,
        periodIndex: Int
    ) {
        val targetDateTime = LocalDateTime.of(LocalDate.now().plusDays(1), time)
        val triggerAtMillis = targetDateTime
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        scheduleExactMillisAlarm(context, triggerAtMillis, requestCode, periodIndex)
    }

    /**
     * 重新调度指定时间段的闹钟到明天
     */
    fun scheduleNextFollowUpAlarm(
        context: Context,
        periodIndex: Int,
        lastRemindedAtMillis: Long = 0L
    ): Boolean {
        val intervalMinutes = getCheckIntervalMinutes(context)
        val triggerAtMillis = FollowUpTiming.nextTriggerMillis(
            nowMillis = System.currentTimeMillis(),
            intervalMinutes = intervalMinutes,
            lastRemindedAt = lastRemindedAtMillis
        )
        return scheduleFollowUpAt(context, periodIndex, triggerAtMillis)
    }

    private fun scheduleFollowUpAt(
        context: Context,
        periodIndex: Int,
        triggerAtMillis: Long
    ): Boolean {
        if (!ReminderRuntime.isEnabled(context)) return false
        DiagnosticsStore.init(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
            DiagnosticsStore.recordFollowUpSchedule("未调度：无精确闹钟权限 period=$periodIndex")
            return false
        }

        val period = SignChecker.getAllPeriods(context).firstOrNull { it.signIndex == periodIndex } ?: run {
            DiagnosticsStore.recordFollowUpSchedule("未调度：未找到时段 period=$periodIndex")
            return false
        }
        val periodEndMillis = if (period.latestDeadlineMillis > 0L) {
            period.latestDeadlineMillis
        } else {
            LocalDateTime.of(LocalDate.now(), LocalTime.of(period.endHour, period.endMinute, 59))
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        val nowMs = System.currentTimeMillis()
        if (nowMs >= periodEndMillis) {
            cancelFollowUpAlarm(context, periodIndex)
            DiagnosticsStore.recordFollowUpSchedule("已取消：时段已结束 period=$periodIndex")
            return false
        }
        val effectiveTriggerMillis = if (triggerAtMillis >= periodEndMillis) {
            val remainMs = periodEndMillis - nowMs
            if (remainMs <= 75_000L) {
                cancelFollowUpAlarm(context, periodIndex)
                DiagnosticsStore.recordFollowUpSchedule("已取消：距时段极限截止不足75秒 period=$periodIndex")
                return false
            }
            val lastChance = (periodEndMillis - 90_000L).coerceAtLeast(nowMs + 60_000L)
            if (lastChance >= periodEndMillis - 15_000L) {
                cancelFollowUpAlarm(context, periodIndex)
                return false
            }
            lastChance
        } else {
            triggerAtMillis
        }
        val nextTrigger = java.time.Instant.ofEpochMilli(effectiveTriggerMillis)
            .atZone(ZoneId.systemDefault())
            .toLocalDateTime()

        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_FOLLOW_UP_ALARM
            putExtra("period_index", periodIndex)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            FOLLOW_UP_REQUEST_CODE_BASE + periodIndex,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            AlarmWakeup.schedule(context, effectiveTriggerMillis, pendingIntent)
            CoroutineScope(Dispatchers.IO).launch {
                ReminderStateRepository.recordNextFollowUp(
                    context,
                    periodIndex,
                    effectiveTriggerMillis
                )
            }
            DiagnosticsStore.recordFollowUpSchedule("已调度：period=$periodIndex @ ${nextTrigger.toLocalTime()}")
            println("[ExactAlarmScheduler] 已调度时段内补提醒: periodIndex=$periodIndex, time=$nextTrigger")
            return true
        } catch (e: SecurityException) {
            DiagnosticsStore.recordFollowUpSchedule("调度失败：period=$periodIndex ${e.message}")
            println("[ExactAlarmScheduler] 调度时段内补提醒失败: ${e.message}")
            return false
        }
    }

    fun cancelFollowUpAlarm(context: Context, periodIndex: Int) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        DiagnosticsStore.init(context)
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_FOLLOW_UP_ALARM
            putExtra("period_index", periodIndex)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            FOLLOW_UP_REQUEST_CODE_BASE + periodIndex,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)
        cancelDeadlineWarningAlarms(context, periodIndex)
        CoroutineScope(Dispatchers.IO).launch {
            ReminderStateRepository.clearNextFollowUp(context, periodIndex)
        }
        DiagnosticsStore.recordFollowUpSchedule("已取消：period=$periodIndex")
    }

    suspend fun scheduleFollowUpForCurrentPeriodIfNeeded(
        context: Context,
        forceRecompute: Boolean = false
    ): Boolean {
        val currentPeriod = SignChecker.getCurrentPeriod(LocalTime.now(), context) ?: run {
            DiagnosticsStore.init(context)
            DiagnosticsStore.recordFollowUpSchedule("未补建：当前不在任何时段")
            return false
        }

        val shouldSchedule = !ManualSignManager(context).isPeriodCompleted(currentPeriod.signIndex)

        if (!shouldSchedule) {
            cancelFollowUpAlarm(context, currentPeriod.signIndex)
            DiagnosticsStore.recordFollowUpSchedule("未补建：当前时段已完成 period=${currentPeriod.signIndex}")
            return false
        }

        val state = ReminderStateRepository.getPeriodState(context, currentPeriod.signIndex)
        if (forceRecompute) {
            ReminderStateRepository.clearNextFollowUp(context, currentPeriod.signIndex)
            return scheduleNextFollowUpAlarm(context, currentPeriod.signIndex, state.lastRemindedAt)
        }
        val nowMillis = System.currentTimeMillis()
        val periodEndMillis = if (currentPeriod.latestDeadlineMillis > 0L) {
            currentPeriod.latestDeadlineMillis
        } else {
            LocalDateTime.of(
                LocalDate.now(),
                LocalTime.of(currentPeriod.endHour, currentPeriod.endMinute, 59)
            ).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        val restored = FollowUpTiming.restoreTriggerMillis(nowMillis, state.nextFollowUpAt, periodEndMillis)
        if (restored > 0L) {
            DiagnosticsStore.recordFollowUpSchedule("恢复已保存补提醒 period=${currentPeriod.signIndex}")
            return scheduleFollowUpAt(context, currentPeriod.signIndex, restored)
        }
        val missedRetry = FollowUpTiming.missedFollowUpRetryMillis(nowMillis, state.nextFollowUpAt, periodEndMillis)
        if (missedRetry > 0L) {
            DiagnosticsStore.recordFollowUpSchedule("补提醒已过点，5秒后补响 period=${currentPeriod.signIndex}")
            return scheduleFollowUpAt(context, currentPeriod.signIndex, missedRetry)
        }
        return scheduleNextFollowUpAlarm(context, currentPeriod.signIndex, state.lastRemindedAt)
    }

    suspend fun rescheduleCurrentPeriodFollowUpForIntervalChange(context: Context): Boolean {
        val appContext = context.applicationContext
        SettingsCache.refresh(appContext)
        return scheduleFollowUpForCurrentPeriodIfNeeded(appContext, forceRecompute = true)
    }

    fun rescheduleAlarmForTomorrow(context: Context, periodIndex: Int) {
        if (!ReminderRuntime.isEnabled(context)) return
        DiagnosticsStore.init(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!alarmManager.canScheduleExactAlarms()) {
                return
            }
        }

        val time = getTimeForPeriod(context, periodIndex) ?: return
        val requestCode = getRequestCode(periodIndex) ?: return

        val tomorrow = LocalDate.now().plusDays(1)
        val targetDateTime = LocalDateTime.of(tomorrow, time)

        val triggerAtMillis = targetDateTime
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = "com.example.daka.EXACT_ALARM"
            putExtra("period_index", periodIndex)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            AlarmWakeup.schedule(context, triggerAtMillis, pendingIntent)
            println("[ExactAlarmScheduler] 已重新调度闹钟到明天: periodIndex=$periodIndex, time=$targetDateTime")
            DiagnosticsStore.recordExactAlarmSchedule("明天 period=$periodIndex @ ${targetDateTime.toLocalTime()}")
        } catch (e: SecurityException) {
            println("[ExactAlarmScheduler] 重新调度闘钟失败: ${e.message}")
        }
    }

    /**
     * 调度家属通知闹钟（每个时段结束前15分钟）
     */
    private fun scheduleGuardianAlarms(
        context: Context,
        alarmManager: AlarmManager,
        periods: List<SignChecker.TimePeriod>
    ) {
        // Bug #3 fix: check if guardian is enabled before scheduling
        val guardianEnabled = try {
            SettingsCache.isGuardianEnabled()
        } catch (e: Exception) {
            false
        }
        if (!guardianEnabled) {
            println("[ExactAlarmScheduler] 家属通知未启用，跳过调度家属闹钟")
            return
        }

        val nowMillis = System.currentTimeMillis()
        periods.forEach { period ->
            val requestCode = GUARDIAN_REQUEST_CODE_BASE + period.signIndex
            val baseEnd = LocalTime.of(period.baseEndHour, period.baseEndMinute)
            val baseStart = LocalTime.of(period.baseStartHour, period.baseStartMinute)
            if (java.time.Duration.between(baseStart, baseEnd).toMinutes() < 15) {
                return@forEach
            }

            val triggerAtMillis: Long = if (!period.completed && !period.impossibleToday && period.latestDeadlineMillis > 0L) {
                val todayGuardianMillis = period.latestDeadlineMillis - 15 * 60_000L
                if (todayGuardianMillis > nowMillis && (period.latestDeadlineMillis - period.exactStartTriggerMillis) >= 15 * 60_000L) {
                    todayGuardianMillis
                } else {
                    LocalDateTime.of(LocalDate.now().plusDays(1), baseEnd.minusMinutes(15))
                        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }
            } else {
                LocalDateTime.of(LocalDate.now().plusDays(1), baseEnd.minusMinutes(15))
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }

            val timeRange = "${String.format("%02d:%02d", period.startHour, period.startMinute)}-${String.format("%02d:%02d", period.endHour, period.endMinute)}"
            val intent = Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_GUARDIAN_CHECK
                putExtra("period_index", period.signIndex)
                putExtra("period_name", period.name)
                putExtra("period_time_range", timeRange)
            }

            val pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            try {
                AlarmWakeup.schedule(context, triggerAtMillis, pendingIntent)
                val targetDt = java.time.Instant.ofEpochMilli(triggerAtMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()
                println("[ExactAlarmScheduler] 已调度家属通知闹钟: ${period.name}, time=$targetDt")
            } catch (e: SecurityException) {
                println("[ExactAlarmScheduler] 调度家属通知闹钟失败: ${e.message}")
            }
        }
    }

    /**
     * 重新调度指定时段的家属通知闹钟到明天
     */
    fun rescheduleGuardianAlarmForTomorrow(context: Context, periodIndex: Int) {
        if (!ReminderRuntime.isEnabled(context)) return
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!alarmManager.canScheduleExactAlarms()) return
        }

        val period = SignChecker.getAllPeriods(context).firstOrNull { it.signIndex == periodIndex } ?: return
        val endTime = LocalTime.of(period.baseEndHour, period.baseEndMinute)
        val guardianTime = endTime.minusMinutes(15)

        val tomorrow = LocalDate.now().plusDays(1)
        val targetDateTime = LocalDateTime.of(tomorrow, guardianTime)

        val triggerAtMillis = targetDateTime
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        val timeRange = "${String.format("%02d:%02d", period.baseStartHour, period.baseStartMinute)}-${String.format("%02d:%02d", period.baseEndHour, period.baseEndMinute)}"

        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_GUARDIAN_CHECK
            putExtra("period_index", periodIndex)
            putExtra("period_name", period.name)
            putExtra("period_time_range", timeRange)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            GUARDIAN_REQUEST_CODE_BASE + periodIndex,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            AlarmWakeup.schedule(context, triggerAtMillis, pendingIntent)
            println("[ExactAlarmScheduler] 已重新调度家属通知闹钟到明天: periodIndex=$periodIndex, time=$targetDateTime")
        } catch (e: SecurityException) {
            println("[ExactAlarmScheduler] 重新调度家属通知闹钟失败: ${e.message}")
        }
    }

    /**
     * 取消所有精确闹钟
     */
    fun cancelAllAlarms(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        // 取消所有可能的 requestCode（最多 10 个）
        (0 until 10).forEach { idx ->
            val requestCode = REQUEST_CODE_BASE + idx
            val intent = Intent(context, AlarmReceiver::class.java).apply {
                action = "com.example.daka.EXACT_ALARM"
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
        }

        // 取消所有时段内补提醒闹钟
        (0 until 10).forEach { idx ->
            val requestCode = FOLLOW_UP_REQUEST_CODE_BASE + idx
            val intent = Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_FOLLOW_UP_ALARM
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
        }

        // 取消所有家属通知闹钟
        (0 until 10).forEach { idx ->
            val requestCode = GUARDIAN_REQUEST_CODE_BASE + idx
            val intent = Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_GUARDIAN_CHECK
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
            cancelDeadlineWarningAlarms(context, idx)
        }

        println("[ExactAlarmScheduler] 已取消所有精确闹钟")
    }

    private fun scheduleDeadlineWarningAlarms(
        context: Context,
        periods: List<SignChecker.TimePeriod>
    ) {
        val ruleConfig = try {
            SettingsCache.getCheckInRuleConfig()
        } catch (_: Exception) {
            CheckInRuleConfig()
        }
        if (ruleConfig.resolvedMode() == CheckInRuleMode.FIXED || !ruleConfig.urgentDeadlineAlertEnabled) {
            return
        }
        val nowMillis = System.currentTimeMillis()
        periods.forEach { period ->
            // 今日已完成、已过期或已跨过今日可打上限 -> 直接排明天基准时间与明天基准极限冲刺闹钟
            DEADLINE_WARNING_LEAD_MINUTES.forEachIndexed { stageIdx, leadMin ->
                val warnAtMillis = if (!period.completed && !period.impossibleToday && !period.missedWindow && period.survivalDeadlineMillis > nowMillis) {
                    val todayWarn = period.survivalDeadlineMillis - leadMin * 60_000L
                    if (todayWarn > nowMillis + 5_000L && (period.exactStartTriggerMillis <= 0L || todayWarn >= period.exactStartTriggerMillis)) {
                        todayWarn
                    } else {
                        computeTomorrowBaseWarnMillis(period, ruleConfig, leadMin)
                    }
                } else {
                    computeTomorrowBaseWarnMillis(period, ruleConfig, leadMin)
                } ?: return@forEachIndexed

                val requestCode = DEADLINE_WARN_REQUEST_CODE_BASE + period.signIndex * 10 + stageIdx
                val intent = Intent(context, AlarmReceiver::class.java).apply {
                    action = ACTION_DEADLINE_WARNING_ALARM
                    putExtra("period_index", period.signIndex)
                    putExtra("lead_minutes", leadMin)
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    requestCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                try {
                    AlarmWakeup.schedule(context, warnAtMillis, pendingIntent)
                    val dt = java.time.Instant.ofEpochMilli(warnAtMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()
                    println("[ExactAlarmScheduler] 已调度极限冲刺预警: ${period.name} 截止前${leadMin}分 @ $dt")
                } catch (e: SecurityException) {
                    println("[ExactAlarmScheduler] 调度极限冲刺预警失败: ${e.message}")
                }
            }
        }
    }

    private fun computeTomorrowBaseWarnMillis(
        period: SignChecker.TimePeriod,
        ruleConfig: CheckInRuleConfig,
        leadMin: Int
    ): Long? {
        val tomorrow = LocalDate.now().plusDays(1)
        val tomorrowStartMs = LocalDateTime.of(tomorrow, LocalTime.of(period.baseStartHour, period.baseStartMinute))
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val tomorrowEndMs = CheckInRuleEngine.computeRawWindowEndMillis(
            today = tomorrow,
            endHour = period.baseEndHour,
            endMinute = period.baseEndMinute,
            mode = ruleConfig.resolvedMode()
        )
        val warnMs = tomorrowEndMs - leadMin * 60_000L
        return if (warnMs >= tomorrowStartMs && warnMs > System.currentTimeMillis() + 5_000L) warnMs else null
    }

    fun cancelDeadlineWarningAlarms(context: Context, periodIndex: Int) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        DEADLINE_WARNING_LEAD_MINUTES.indices.forEach { stageIdx ->
            val requestCode = DEADLINE_WARN_REQUEST_CODE_BASE + periodIndex * 10 + stageIdx
            val intent = Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_DEADLINE_WARNING_ALARM
                putExtra("period_index", periodIndex)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
        }
    }

    /**
     * 检查是否有精确闘钟权限
     */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            return alarmManager.canScheduleExactAlarms()
        }
        return true
    }

    /**
     * 获取精确闹钟设置 Intent
     */
    fun getExactAlarmSettingsIntent(context: Context): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = android.net.Uri.parse("package:${context.packageName}")
            }
        } else {
            null
        }
    }

    private fun getCheckIntervalMinutes(context: Context): Int {
        return try {
            SettingsCache.getCheckIntervalMinutes()
        } catch (e: Exception) {
            AppConstants.CHECK_INTERVAL_MINUTES
        }
    }

    private fun getRequestCode(periodIndex: Int): Int? {
        return REQUEST_CODE_BASE + periodIndex
    }

    private fun getTimeForPeriod(context: Context, periodIndex: Int): LocalTime? {
        val period = SignChecker.getAllPeriods(context).firstOrNull { it.signIndex == periodIndex }
        return if (period != null) {
            LocalTime.of(period.baseStartHour, period.baseStartMinute)
        } else {
            null
        }
    }
}
