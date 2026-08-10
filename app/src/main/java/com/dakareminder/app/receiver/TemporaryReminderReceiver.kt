package com.dakareminder.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ReminderStateRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class TemporaryReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TEMP_REMINDER) return
        val pendingResult = goAsync()
        DiagnosticsStore.init(context)
        val title = intent.getStringExtra("title") ?: "临时提醒"
        val content = buildString {
            val detail = intent.getStringExtra("content").orEmpty().trim()
            val location = intent.getStringExtra("location").orEmpty().trim()
            if (detail.isNotBlank()) append(detail) else append("请按安排完成该事项")
            if (location.isNotBlank()) {
                append("\n地点：")
                append(location)
            }
        }
        val reminderId = intent.getStringExtra("reminder_id")
        CoroutineScope(Dispatchers.IO).launch {
            try {
                DiagnosticsStore.recordTempReminderFire("触发: $title")
                if (!reminderId.isNullOrBlank()) {
                    TemporaryReminderStore(context).onReminderTriggered(reminderId)
                    ReminderStateRepository.markScheduleTriggered(context, reminderId)
                }
                AlarmService.startAlarm(context, title, content, reminderId ?: "", true)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_TEMP_REMINDER = "com.example.daka.TEMP_REMINDER"
    }
}
