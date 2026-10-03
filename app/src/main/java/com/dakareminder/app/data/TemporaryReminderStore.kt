package com.dakareminder.app.data

import com.dakareminder.app.util.ReminderRuntime
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.dakareminder.app.receiver.TemporaryReminderReceiver
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ReminderStateRepository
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
        const val STATE_SCHEDULED = "SCHEDULED"
        const val STATE_ALERTING = "ALERTING"
        const val STATE_SNOOZED = "SNOOZED"
        const val STATE_COMPLETED = "COMPLETED"
        const val STATE_MISSED = "MISSED"
    }

    fun eventDateTime(): LocalDateTime = LocalDateTime.parse(dateTime)

    fun isWeekly(): Boolean = repeatType == REPEAT_WEEKLY
    fun isAlerting(): Boolean = state == STATE_ALERTING
    fun isSnoozed(): Boolean = state == STATE_SNOOZED

    fun getDisplayRepeatText(): String {
        return if (!isWeekly()) {
            "单次"
        } else {
            "每周${weeklyDays.sorted().joinToString("/") { dayLabel(it) }}"
        }
    }

    fun getTriggerDateTime(): LocalDateTime {
        if (snoozeUntil.isNotBlank()) return LocalDateTime.parse(snoozeUntil)
        return eventDateTime().minusMinutes(advanceMinutes.toLong())
    }

    fun nextOccurrenceFrom(now: LocalDateTime = LocalDateTime.now()): LocalDateTime {
        if (!isWeekly()) return eventDateTime()
        val eventTime = eventDateTime().toLocalTime()
        val candidates = weeklyDays.ifEmpty { listOf(eventDateTime().dayOfWeek.value) }
        for (offset in 0..7L) {
            val date = now.toLocalDate().plusDays(offset)
            if (date.dayOfWeek.value in candidates) {
                val candidate = LocalDateTime.of(date, eventTime)
                if (!candidate.minusMinutes(advanceMinutes.toLong()).isBefore(now)) {
                    return candidate
                }
            }
        }
        val fallbackDate = now.toLocalDate().plusWeeks(1)
        return LocalDateTime.of(fallbackDate, eventTime)
    }

    fun advanceToNextWeekly(now: LocalDateTime = LocalDateTime.now()): TemporaryReminder {
        if (!isWeekly()) return this
        val next = nextOccurrenceFrom(now.plusMinutes(1))
        return copy(dateTime = next.toString())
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

    suspend fun addReminder(title: String, dateTime: LocalDateTime, advanceMinutes: Int): TemporaryReminder {
        return addReminder(title, "", "", dateTime, advanceMinutes)
    }

    suspend fun addReminder(title: String, content: String, dateTime: LocalDateTime, advanceMinutes: Int): TemporaryReminder {
        return addReminder(title, content, "", dateTime, advanceMinutes)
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
            weeklyDays = weeklyDays.sorted()
        )
        val reminder = normalizeReminder(rawReminder)
        list.add(reminder)
        saveList(list)
        scheduleReminder(reminder)
        return reminder
    }

    suspend fun updateReminder(updated: TemporaryReminder) {
        val current = getAll().firstOrNull { it.id == updated.id }
        val merged = updated.copy(
            snoozeUntil = current?.snoozeUntil ?: updated.snoozeUntil,
            lastTriggeredAt = current?.lastTriggeredAt ?: updated.lastTriggeredAt,
            state = current?.state ?: updated.state
        )
        val normalized = normalizeReminder(merged)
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



    suspend fun clearTriggeredState(id: String) {
        val list = getAll().toMutableList()
        val index = list.indexOfFirst { it.id == id }
        if (index == -1) return
        list[index] = list[index].copy(
            lastTriggeredAt = "",
            state = TemporaryReminder.STATE_SCHEDULED
        )
        saveList(list)
    }

    suspend fun completeReminder(id: String) {
        val list = getAll().toMutableList()
        val index = list.indexOfFirst { it.id == id }
        if (index == -1) return
        val reminder = list[index]
        cancelReminder(id)
        if (reminder.isWeekly()) {
            val advanced = reminder.copy(
                snoozeUntil = "",
                lastTriggeredAt = "",
                state = TemporaryReminder.STATE_SCHEDULED
            ).advanceToNextWeekly()
            list[index] = advanced
            saveList(list)
            scheduleReminder(advanced)
            ReminderStateRepository.markScheduleCompleted(context, id)
            DiagnosticsStore.recordTempReminderFire("已完成本次: ${reminder.title}")
        } else {
            list.removeAt(index)
            saveList(list)
            ReminderStateRepository.markScheduleCompleted(context, id)
            DiagnosticsStore.recordTempReminderFire("已完成并移除: ${reminder.title}")
        }
    }

    suspend fun snoozeReminder(id: String, minutes: Int = 10) {
        val list = getAll().toMutableList()
        val index = list.indexOfFirst { it.id == id }
        if (index == -1) return
        val snoozeUntil = LocalDateTime.now().plusMinutes(minutes.toLong()).withSecond(0).withNano(0)
        val reminder = list[index].copy(
            snoozeUntil = snoozeUntil.toString(),
            lastTriggeredAt = "",
            state = TemporaryReminder.STATE_SNOOZED
        )
        list[index] = reminder
        saveList(list)
        cancelReminder(id)
        scheduleReminder(reminder)
        ReminderStateRepository.markScheduleSnoozed(
            context,
            id,
            snoozeUntil.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        )
        DiagnosticsStore.recordTempReminderSchedule("稍后提醒: ${reminder.title} -> ${reminder.getTriggerDateTime().format(timeFormatter)}")
    }

    suspend fun onReminderTriggered(id: String) {
        val list = getAll().toMutableList()
        val index = list.indexOfFirst { it.id == id }
        if (index == -1) return
        val reminder = list[index].copy(
            lastTriggeredAt = LocalDateTime.now().toString(),
            snoozeUntil = "",
            state = TemporaryReminder.STATE_ALERTING
        )
        list[index] = reminder
        saveList(list)
        DiagnosticsStore.recordTempReminderFire("待处理: ${reminder.title}")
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
            .sortedBy { it.getTriggerDateTime() }
    }

    private fun normalizeReminder(reminder: TemporaryReminder, now: LocalDateTime = LocalDateTime.now()): TemporaryReminder {
        val base = if (reminder.isWeekly()) {
            val normalizedDays = reminder.weeklyDays.sorted().distinct()
            val weekly = reminder.copy(weeklyDays = normalizedDays)
            when {
                weekly.isSnoozed() -> weekly
                weekly.isAlerting() -> {
                    val lastTriggered = weekly.lastTriggeredAt.takeIf { it.isNotBlank() }?.let(LocalDateTime::parse)
                    if (lastTriggered != null && lastTriggered.plusMinutes(5).isBefore(now)) {
                        weekly.copy(
                            dateTime = weekly.nextOccurrenceFrom(now).toString(),
                            lastTriggeredAt = "",
                            state = TemporaryReminder.STATE_SCHEDULED
                        )
                    } else {
                        weekly
                    }
                }
                else -> weekly.copy(
                    dateTime = weekly.nextOccurrenceFrom(now).toString(),
                    state = TemporaryReminder.STATE_SCHEDULED
                )
            }
        } else {
            when (reminder.state) {
                TemporaryReminder.STATE_ALERTING -> {
                    val lastTriggered = reminder.lastTriggeredAt.takeIf { it.isNotBlank() }?.let(LocalDateTime::parse)
                    if (lastTriggered != null && lastTriggered.plusMinutes(5).isBefore(now)) {
                        reminder.copy(state = TemporaryReminder.STATE_MISSED)
                    } else {
                        reminder
                    }
                }
                TemporaryReminder.STATE_COMPLETED -> reminder
                else -> reminder
            }
        }
        return if (!base.isWeekly() &&
            base.state == TemporaryReminder.STATE_SCHEDULED &&
            base.getTriggerDateTime().isBefore(now)
        ) {
            base.copy(state = TemporaryReminder.STATE_MISSED)
        } else {
            base
        }
    }

    suspend fun cancelAll() {
        getAll().forEach {
            if (!ReminderRuntime.isEnabled(context)) cancelReminder(it.id)
        }
    }

    private fun scheduleReminder(reminder: TemporaryReminder) {
        if (!ReminderRuntime.isEnabled(context)) return
        DiagnosticsStore.init(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
            DiagnosticsStore.recordTempReminderSchedule("未授权精确闹钟，调度失败: ${reminder.title}")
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
        val now = System.currentTimeMillis()
        val triggerTime = if (reminder.state == TemporaryReminder.STATE_ALERTING) {
            now + 15_000L
        } else {
            reminder.getTriggerDateTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        if (reminder.state != TemporaryReminder.STATE_ALERTING && triggerTime <= now) {
            DiagnosticsStore.recordTempReminderSchedule("触发时间已过期，未调度: ${reminder.title}")
            return
        }
        com.dakareminder.app.util.AlarmWakeup.schedule(context, triggerTime, pendingIntent)
        val repeatText = if (reminder.isWeekly()) reminder.getDisplayRepeatText() else "单次"
        DiagnosticsStore.recordTempReminderSchedule("${reminder.title} @ ${reminder.eventDateTime().format(timeFormatter)} · ${repeatText} · 提前${reminder.advanceMinutes}分钟")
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
