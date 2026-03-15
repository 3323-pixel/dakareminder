package com.example.dakav2.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.dakav2.receiver.TemporaryReminderReceiver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import com.example.dakav2.util.DiagnosticsStore

private val Context.tempReminderStore by preferencesDataStore(name = "temp_reminder")

@Serializable
data class TemporaryReminder(
    val id: String,
    val title: String,
    val content: String,
    val dateTime: String, // ISO-8601
    val advanceMinutes: Int
) {
    /**
     * 计算实际触发时间（事件时间 - 提前分钟数）
     */
    fun getTriggerDateTime(): LocalDateTime {
        return LocalDateTime.parse(dateTime).minusMinutes(advanceMinutes.toLong())
    }

    /**
     * 触发时间是否已过期
     */
    fun isTriggerExpired(): Boolean {
        return getTriggerDateTime().isBefore(LocalDateTime.now())
    }
}

class TemporaryReminderStore(private val context: Context) {
    private val KEY_LIST = stringPreferencesKey("reminder_list")
    private val json = Json { ignoreUnknownKeys = true }

    fun observeReminders(): Flow<List<TemporaryReminder>> {
        return context.tempReminderStore.data.map { prefs ->
            val raw = prefs[KEY_LIST] ?: "[]"
            val list = runCatching { json.decodeFromString<List<TemporaryReminder>>(raw) }
                .getOrElse { emptyList() }
            // 过滤掉触发时间已过期的提醒
            list.filterNot { it.isTriggerExpired() }
        }
    }

    suspend fun getAll(): List<TemporaryReminder> {
        val raw = context.tempReminderStore.data.first()[KEY_LIST] ?: "[]"
        val list = runCatching { json.decodeFromString<List<TemporaryReminder>>(raw) }
            .getOrElse { emptyList() }
        // 过滤掉触发时间已过期的提醒，并回写清理存储
        val active = list.filterNot { it.isTriggerExpired() }
        if (active.size < list.size) {
            saveList(active)
        }
        return active
    }

    suspend fun addReminder(title: String, dateTime: LocalDateTime, advanceMinutes: Int): TemporaryReminder {
        val list = getAll().toMutableList()
        val reminder = TemporaryReminder(
            id = UUID.randomUUID().toString(),
            title = title,
            content = "",
            dateTime = dateTime.toString(),
            advanceMinutes = advanceMinutes
        )
        list.add(reminder)
        saveList(list)
        scheduleReminder(reminder)
        return reminder
    }

    suspend fun addReminder(title: String, content: String, dateTime: LocalDateTime, advanceMinutes: Int): TemporaryReminder {
        val list = getAll().toMutableList()
        val reminder = TemporaryReminder(
            id = UUID.randomUUID().toString(),
            title = title,
            content = content,
            dateTime = dateTime.toString(),
            advanceMinutes = advanceMinutes
        )
        list.add(reminder)
        saveList(list)
        scheduleReminder(reminder)
        return reminder
    }

    suspend fun deleteReminder(id: String) {
        val list = getAll().filterNot { it.id == id }
        saveList(list)
        cancelReminder(id)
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

    private fun scheduleReminder(reminder: TemporaryReminder) {
        DiagnosticsStore.init(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            if (!alarmManager.canScheduleExactAlarms()) {
                DiagnosticsStore.recordTempReminderSchedule("未授权精确闹钟，调度失败: ${reminder.title}")
                return
            }
        }
        val intent = Intent(context, TemporaryReminderReceiver::class.java).apply {
            action = TemporaryReminderReceiver.ACTION_TEMP_REMINDER
            putExtra("reminder_id", reminder.id)
            putExtra("title", reminder.title)
            putExtra("content", reminder.content)
        }
        val requestCode = reminder.id.hashCode()
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val triggerTime = reminder.getTriggerDateTime()
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        if (triggerTime <= System.currentTimeMillis()) {
            DiagnosticsStore.recordTempReminderSchedule("触发时间已过期，未调度: ${reminder.title}")
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pendingIntent)
        } else {
            alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerTime, pendingIntent)
        }
        DiagnosticsStore.recordTempReminderSchedule("${reminder.title} @ ${reminder.dateTime} - 提前${reminder.advanceMinutes}分钟")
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
