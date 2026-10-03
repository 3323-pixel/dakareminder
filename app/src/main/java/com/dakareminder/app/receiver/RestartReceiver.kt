package com.dakareminder.app.receiver

import com.dakareminder.app.util.ReminderRuntime
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dakareminder.app.service.KeepAliveService

class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(context)) return
        if (intent.action == "com.example.daka.RESTART_SERVICE") {
            // 服务被杀死后重启
            val serviceIntent = Intent(context, KeepAliveService::class.java).apply {
                action = KeepAliveService.ACTION_START
            }
            runCatching { context.startForegroundService(serviceIntent) }
                .onFailure { android.util.Log.w("RestartReceiver", "系统限制后台增强重启", it) }
        }
    }
}
