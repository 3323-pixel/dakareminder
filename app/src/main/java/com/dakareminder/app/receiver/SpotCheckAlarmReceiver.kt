package com.dakareminder.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.dakareminder.app.data.SpotCheckManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 限时打卡追呼与冲刺闹钟广播接收器：
 * 同步持有 PARTIAL_WAKE_LOCK 并在 onReceive 生命周期内完成 AlarmService 前台响铃拉起，
 * 防止息屏 Doze 状态下异步协程未执行完 CPU 即重新休眠。
 */
class SpotCheckAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SPOT_CHECK_ALARM) return
        val taskId = intent.getStringExtra(EXTRA_TASK_ID)
        val kind = intent.getStringExtra(EXTRA_ALARM_KIND) ?: KIND_CHASE
        val appContext = context.applicationContext

        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = pm?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "dakareminder:spot_chase_wl"
        )?.apply {
            setReferenceCounted(false)
            runCatching { acquire(15_000L) }
        }

        try {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(8_000L) {
                    SpotCheckManager.onScheduledAlarmFired(
                        context = appContext,
                        taskId = taskId,
                        alarmKind = kind
                    )
                }
            }
        } catch (e: Exception) {
            println("[SpotCheckAlarmReceiver] 追呼闹钟处理异常: ${e.message}")
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                }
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
        const val KIND_TRAMPOLINE = "TRAMPOLINE"
    }
}
