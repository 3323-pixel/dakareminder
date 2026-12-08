package com.dakareminder.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dakareminder.app.data.SpotCheckManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 突击核查限时追呼（每10/5分钟）、四级极限冲刺（30/15/5/2分钟）与家属微信预警广播接收器
 */
class SpotCheckAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SPOT_CHECK_ALARM) return
        val taskId = intent.getStringExtra(EXTRA_TASK_ID)
        val kind = intent.getStringExtra(EXTRA_ALARM_KIND) ?: KIND_CHASE
        val appContext = context.applicationContext

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SpotCheckManager.onScheduledAlarmFired(
                    context = appContext,
                    taskId = taskId,
                    alarmKind = kind
                )
            } catch (e: Exception) {
                println("[SpotCheckAlarmReceiver] 追呼闹钟处理异常: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_SPOT_CHECK_ALARM = "com.dakareminder.app.SPOT_CHECK_ALARM"
        const val EXTRA_TASK_ID = "extra_spot_check_task_id"
        const val EXTRA_ALARM_KIND = "extra_spot_check_alarm_kind"
        const val KIND_CHASE = "CHASE"
        const val KIND_SPRINT = "SPRINT"
        const val KIND_GUARDIAN = "GUARDIAN"
    }
}
