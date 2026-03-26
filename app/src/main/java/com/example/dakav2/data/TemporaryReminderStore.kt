package com.example.dakav2.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.dakav2.receiver.TemporaryReminderReceiver
import com.example.dakav2.util.DiagnosticsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private val Context.tempReminderStore by preferencesDataStore(name = "temp_reminder")

@Serializable
data class TemporaryReminder(
    val id: String,
    val title: String,
    val content: String = "",
    val location: String = "",
    val dateTime: String,
    val advanceMinutes: Int,
    val repeatType: String = REPEAT_ONCE,
    val weeklyDays: List<Int> = emptyList(),
    val snoozeUntil: String = "",
    val lastTriggeredAt: String = "",
    val state: String = STATE_SCHEDULED
) {
    companion object {
        const val REPEAT_ONCE = "ONCE"
        const val REPEAT_WEEKLY = "WEEKLY"

        const val STATE_SCHEDULED = "SCHEDULED" // 已调度
        const val STATE_TRIGGERED = "TRIGGERED" // 已触发提醒中
        const val STATE_SNOOZED = "SNOOZED"     // 稍后提醒中
    }

    fun eventDateTime(): LocalDateTime = LocalDateTime.parse(dateTime)

    fun isWeekly(): Boolean = repeatType == REPEAT_WEEKLY

    fun getDisplayRepeatText(): String {
        return if (!isWeekly()) {
            "单次"
        } else {
            "每周${weeklyDays.sorted().joinToString("/") { dayLabel(it) }}"
        }
    }

    fun getTriggerDateTime(): LocalDateTime {
        if (state == STATE_SNOOZED && snoozeUntil.isNotBlank()) {
            return LocalDateTime.parse(snoozeUntil)
        }
        return eventDateTime().minusMinutes(advanceMinutes.toLong())
    }

    /**
     * 判断提醒是否真正过期（不再需要调度且非正在提醒状态）
     */
    fun isExpired(now: LocalDateTime = LocalDateTime.now()): Boolean {
        if (state == STATE_TRIGGERED) return false
        if (isWeekly()) return false
        
        val triggerTime = getTriggerDateTime()
        // 如果已经过了触发时间超过24小时且未处理，视为过期
        return triggerTime.plusHours(24).isBefore(now)
    }

    fun nextOccurrenceFrom(now: LocalDateTime = LocalDateTime.now()): LocalDateTime {
        val eventTime = eventDateTime().toLocalTime()
        if (!isWeekly()) return LocalDateTime.of(eventDateTime().toLocalDate(), eventTime)
        
        val candidates = weeklyDays.ifEmpty { listOf(eventDateTime().dayOfWeek.value) }
        // 从当前时间开始寻找最近的一个符合周几设定的日期
        for (offset in 0..14L) {
            val date = now.toLocalDate().plusDays(offset)
            if (date.dayOfWeek.value in candidates) {
                val candidate = LocalDateTime.of(date, eventTime)
                // 触发时间必须在当前时间之后
                if (!candidate.minusMinutes(advanceMinutes.toLong()).isBefore(now)) {
                    return candidate
                }
            }
        }
        return eventDateTime() // 兜底
    }

    /**
     * 推进周重复提醒到下一个时间点
     */
    fun advanceToNextWeekly(now: LocalDateTime = LocalDateTime.now()): TemporaryReminder {
        if (!isWeekly()) return this
        val next = nextOccurrenceFrom(now.plusMinutes(1))
        return copy(
            dateTime = next.toString(),
            state = STATE_SCHEDULED,
            snoozeUntil = "",
            lastTriggeredAt = ""
        )
    }

    private fun dayLabel(value: Int): String = when (value) {
        DayOfWeek.MONDAY.value -> "一"
        DayOfWeek.TUESDAY.value -> "二"
        DayOfWeek.WEDNESDAY.value -> "三"
        DayOfWeek.THURSDAY.value -> "四"
        DayOfWeek.FRIDAY.value -> "五"
        DayOfWeek.SATURDAY.value -> "六"
        DayOfWeek.SUNDAY.value -> "日"
        else -> value.toString()
    }
}

class TemporaryReminderStore(private val context: Context) {
    private val KEY_LIST = stringPreferencesKey("reminder_list")
    private val json = Json { ignoreUnknownKeys = true }
    private val timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun observeReminders(): Flow<List<TemporaryReminder>> {
        return context.tempReminderStore.data.map { prefs ->
            val raw = prefs[KEY_LIST] ?: "[]"
            val list = runCatching { json.decodeFromString<List<TemporaryReminder>>(raw) }.getOrElse { emptyList() }
            normalizeAndFilter(list)
        }
    }

    suspend fun getAll(): List<TemporaryReminder> {
        val raw = context.tempReminderStore.data.first()[KEY_LIST] ?: "[]"
        val list = runCatching { json.decodeFromString<List<TemporaryReminder>>(raw) }.getOrElse { emptyList() }
        val normalized = normalizeAndFilter(list)
        if (normalized != list) saveList(normalized)
        return normalized
    }

    suspend fun addReminder(
        title: String,
        content: String,
        location: String,
        dateTime: LocalDateTime,
        advanceMinutes: Int,
        repeatType: String = TemporaryReminder.REPEAT_ONCE,
        weeklyDays: List<Int> = emptyList()
    ): TemporaryReminder {
        val list = getAll().toMutableList()
        val rawReminder = TemporaryReminder(
            id = UUID.randomUUID().toString(),
            title = title,
            content = content,
            location = location,
            dateTime = dateTime.toString(),
            advanceMinutes = advanceMinutes,
            repeatType = repeatType,
            weeklyDays = weeklyDays.sorted(),
            state = TemporaryReminder.STATE_SCHEDULED
        )
        val reminder = normalizeReminder(rawReminder)
        list.add(reminder)
        saveList(list)
        scheduleReminder(reminder)
        return reminder
    }

    suspend fun updateReminder(updated: TemporaryReminder) {
        val normalized = normalizeReminder(updated.copy(state = TemporaryReminder.STATE_SCHEDULED, snoozeUntil = "", lastTriggeredAt = ""))
        val list = getAll().map { if (it.id == updated.id) normalized else it }
        saveList(list)
        cancelReminder(updated.id)
        scheduleReminder(normalized)
    }

    suspend fun deleteReminder(id: String) {
        val list = getAll().filterNot { it.id == id }
        saveList(list)
        cancelReminder(id)
    }

    /**
     * 标记完成：单次移除，周重复推进
     */
    suspend fun completeReminder(id: String) {
        val list = getAll().toMutableList()
        val index = list.indexOfFirst { it.id == id }
        if (index == -1) return
        val reminder = list[index]
        cancelReminder(id)
        
        if (reminder.isWeekly()) {
            val advanced = reminder.advanceToNextWeekly()
            list[index] = advanced
            saveList(list)
            scheduleReminder(advanced)
            DiagnosticsStore.recordTempReminderFire("完成周重复: ${reminder.title} -> 下次 ${advanced.dateTime}")
        } else {
            list.removeAt(index)
            saveList(list)
            DiagnosticsStore.recordTempReminderFire("完成单次并移除: ${reminder.title}")
        }
    }

    /**
     * 稍后提醒：状态设为 SNOOZED，设置稍后时间
     */
    suspend fun snoozeReminder(id: String, minutes: Int = 10) {
        val list = getAll().toMutableList()
        val index = list.indexOfFirst { it.id == id }
        if (index == -1) return
        
        val now = LocalDateTime.now()
        val snoozeTime = now.plusMinutes(minutes.toLong()).withSecond(0).withNano(0)
        
        val reminder = list[index].copy(
            state = TemporaryReminder.STATE_SNOOZED,
            snoozeUntil = snoozeTime.toString(),
            lastTriggeredAt = ""
        )
        list[index] = reminder
        saveList(list)
        cancelReminder(id)
        scheduleReminder(reminder)
        DiagnosticsStore.recordTempReminderSchedule("稍后提醒: ${reminder.title} -> ${snoozeTime.format(timeFormatter)}")
    }

    /**
     * 触发提醒：状态设为 TRIGGERED，记录触发时间，但不推进 dateTime
     */
    suspend fun onReminderTriggered(id: String) {
        val list = getAll().toMutableList()
        val index = list.indexOfFirst { it.id == id }
        if (index == -1) return
        
        val reminder = list[index].copy(
            state = TemporaryReminder.STATE_TRIGGERED,
            lastTriggeredAt = LocalDateTime.now().toString()
        )
        list[index] = reminder
        saveList(list)
        DiagnosticsStore.recordTempReminderFire("触发提醒中: ${reminder.title}")
    }

    suspend fun rescheduleAll() {
        val list = getAll()
        list.forEach { scheduleReminder(it) }
    }

    private suspend fun saveList(list: List<TemporaryReminder>) {
        val raw = json.encodeToString(list)
        context.tempReminderStore.edit { prefs ->
            prefs[KEY_LIST] = raw
        }
    }

    private fun normalizeAndFilter(list: List<TemporaryReminder>): List<TemporaryReminder> {
        val now = LocalDateTime.now()
        return list.map { normalizeReminder(it, now) }
            .filterNot { it.isExpired(now) }
            .sortedBy { it.dateTime }
    }

    private fun normalizeReminder(reminder: TemporaryReminder, now: LocalDateTime = LocalDateTime.now()): TemporaryReminder {
        if (!reminder.isWeekly()) return reminder
        
        // 如果周重复提醒处于已调度状态，且当前时间已经过了设定的 dateTime，则推进到下一个周期
        if (reminder.state == TemporaryReminder.STATE_SCHEDULED) {
            val eventTime = reminder.eventDateTime()
            if (eventTime.isBefore(now.minusMinutes(30))) { // 给予30分钟缓冲
                return reminder.advanceToNextWeekly(now)
            }
        }
        return reminder
    }

    private fun scheduleReminder(reminder: TemporaryReminder) {
        DiagnosticsStore.init(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
            return
        }
        
        val intent = Intent(context, TemporaryReminderReceiver::class.java).apply {
            action = TemporaryReminderReceiver.ACTION_TEMP_REMINDER
            putExtra("reminder_id", reminder.id)
            putExtra("title", reminder.title)
            putExtra("content", reminder.content)
            putExtra("location", reminder.location)
        }
        
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            reminder.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        
        val triggerDateTime = reminder.getTriggerDateTime()
        val triggerTime = triggerDateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        
        // 如果触发时间已过期且不是正在提醒状态，不进行物理调度（由 normalize 处理）
        if (triggerTime <= System.currentTimeMillis()) {
            if (reminder.state != TemporaryReminder.STATE_TRIGGERED) {
                DiagnosticsStore.recordTempReminderSchedule("已过期未调度: ${reminder.title} @ ${triggerDateTime.format(timeFormatter)}")
                return
            }
        }
        
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pendingIntent)
            } else {
                alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerTime, pendingIntent)
            }
            val stateText = when(reminder.state) {
                TemporaryReminder.STATE_SNOOZED -> "稍后"
                TemporaryReminder.STATE_TRIGGERED -> "补弹窗"
                else -> "正常"
            }
            DiagnosticsStore.recordTempReminderSchedule("已调度($stateText): ${reminder.title} @ ${triggerDateTime.format(timeFormatter)}")
        } catch (e: Exception) {
            DiagnosticsStore.recordTempReminderSchedule("调度异常: ${reminder.title} ${e.message}")
        }
    }

    private fun cancelReminder(id: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, TemporaryReminderReceiver::class.java).apply {
            action = TemporaryReminderReceiver.ACTION_TEMP_REMINDER
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)
    }
}
