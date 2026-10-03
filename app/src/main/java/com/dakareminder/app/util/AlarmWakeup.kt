package com.dakareminder.app.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.dakareminder.app.ui.ReminderTapActivity

/**
 * 用系统闹钟通道调度唤醒。setAlarmClock 比 setExactAndAllowWhileIdle
 * 更不容易被 Doze / 国产 ROM 推迟或丢掉。
 */
object AlarmWakeup {
    private const val SHOW_REQUEST_CODE = 9001

    fun notificationTapOpensAlarm(alarmVisible: Boolean): Boolean = alarmVisible

    fun schedule(context: Context, triggerAtMillis: Long, operation: PendingIntent) {
        if (!ReminderRuntime.isEnabled(context)) return
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val showIntent = PendingIntent.getActivity(
            context,
            SHOW_REQUEST_CODE,
            Intent(context, ReminderTapActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent),
                operation
            )
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    operation
                )
            } else {
                alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAtMillis, operation)
            }
        }
    }
}
