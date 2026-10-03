package com.dakareminder.app.receiver

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.util.ExactAlarmScheduler
import com.dakareminder.app.util.ReminderRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ExactAlarmPermissionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ||
            !ReminderRuntime.isEnabled(context) ||
            !ExactAlarmScheduler.canScheduleExactAlarms(context)
        ) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ExactAlarmScheduler.rescheduleAlarms(appContext)
                TemporaryReminderStore(appContext).rescheduleAll()
            } catch (e: Exception) {
                android.util.Log.w("ExactAlarmPermission", "授权后恢复提醒失败", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
