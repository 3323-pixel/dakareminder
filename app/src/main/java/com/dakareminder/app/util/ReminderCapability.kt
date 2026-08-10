package com.dakareminder.app.util

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.dakareminder.app.service.AlarmService

object ReminderCapability {

    data class Snapshot(
        val exactAlarmGranted: Boolean,
        val fullScreenGranted: Boolean,
        val overlayGranted: Boolean,
        val level: String,
        val summary: String
    )

    fun detect(context: Context): Snapshot {
        val exact = ExactAlarmScheduler.canScheduleExactAlarms(context)
        val fullScreen = if (Build.VERSION.SDK_INT >= 34) {
            context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        } else {
            true
        }
        val overlay = AlarmService.canDrawOverlays(context)

        val level = when {
            exact && fullScreen && overlay -> "A"
            exact && fullScreen -> "B"
            exact -> "C"
            else -> "D"
        }

        val summary = when (level) {
            "A" -> "A · 精确闹钟/全屏/悬浮窗齐全"
            "B" -> "B · 精确闹钟+全屏可用，悬浮窗缺失"
            "C" -> "C · 仅精确闹钟可用，弹窗能力降级"
            else -> "D · 无精确闹钟，可靠性下降"
        }

        return Snapshot(
            exactAlarmGranted = exact,
            fullScreenGranted = fullScreen,
            overlayGranted = overlay,
            level = level,
            summary = summary
        )
    }
}
