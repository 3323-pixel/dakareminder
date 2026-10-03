package com.dakareminder.app.util

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import com.dakareminder.app.service.AlarmService

object ReminderCapability {

    data class Snapshot(
        val notificationsEnabled: Boolean,
        val exactAlarmGranted: Boolean,
        val fullScreenGranted: Boolean,
        val overlayGranted: Boolean,
        val level: String,
        val summary: String,
        val batteryOptimizationExempt: Boolean = true
    )

    fun missingPermissions(snapshot: Snapshot): List<String> = buildList {
        if (!snapshot.notificationsEnabled) add("通知")
        if (!snapshot.exactAlarmGranted) add("精确闹钟")
        if (!snapshot.fullScreenGranted) add("全屏提醒")
        if (!snapshot.overlayGranted) add("悬浮窗")
        if (!snapshot.batteryOptimizationExempt) add("电池优化")
    }

    fun levelFor(notifications: Boolean, exact: Boolean, fullScreen: Boolean, overlay: Boolean): String = when {
        !notifications -> "D"
        exact && fullScreen && overlay -> "A"
        exact && fullScreen -> "B"
        exact -> "C"
        else -> "D"
    }

    fun detect(context: Context): Snapshot {
        val exact = ExactAlarmScheduler.canScheduleExactAlarms(context)
        val fullScreen = if (Build.VERSION.SDK_INT >= 34) {
            context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        } else {
            true
        }
        val overlay = AlarmService.canDrawOverlays(context)
        val batteryExempt = context.getSystemService(android.os.PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName)
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(AlarmService.CHANNEL_ID)
        val groupBlocked = channel?.group?.let { manager.getNotificationChannelGroup(it)?.isBlocked } == true
        val notifications = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE) && !groupBlocked

        val level = levelFor(notifications, exact, fullScreen, overlay)
        val summary = when {
            !notifications -> "D · 通知被禁用，提醒通知和停止按钮可能不可见"
            level == "A" -> "A · 通知/精确闹钟/全屏/悬浮窗已授权，后台弹窗仍受系统限制"
            level == "B" -> "B · 通知/精确闹钟/全屏可用，悬浮窗缺失"
            level == "C" -> "C · 通知/精确闹钟可用，全屏能力降级"
            else -> "D · 无精确闹钟，定时可靠性下降"
        }

        return Snapshot(
            notificationsEnabled = notifications,
            exactAlarmGranted = exact,
            fullScreenGranted = fullScreen,
            overlayGranted = overlay,
            level = level,
            summary = summary + if (batteryExempt) "；已排除系统电池优化" else "；未排除电池优化，息屏提醒可能被拦截",
            batteryOptimizationExempt = batteryExempt
        )
    }
}
