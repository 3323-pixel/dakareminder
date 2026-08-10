package com.dakareminder.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dakareminder.app.service.KeepAliveService

class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "com.example.daka.RESTART_SERVICE") {
            // 服务被杀死后重启
            val serviceIntent = Intent(context, KeepAliveService::class.java).apply {
                action = KeepAliveService.ACTION_START
            }
            context.startForegroundService(serviceIntent)
        }
    }
}
