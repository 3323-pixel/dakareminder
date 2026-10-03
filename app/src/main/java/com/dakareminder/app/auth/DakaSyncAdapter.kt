package com.dakareminder.app.auth

import com.dakareminder.app.util.ReminderRuntime
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.Context
import android.content.SyncResult
import android.os.Bundle
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.service.KeepAliveService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class DakaSyncAdapter(
    private val context: Context,
    autoInitialize: Boolean
) : AbstractThreadedSyncAdapter(context, autoInitialize) {

    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())

    override fun onPerformSync(
        account: android.accounts.Account?,
        extras: Bundle?,
        authority: String?,
        provider: ContentProviderClient?,
        syncResult: SyncResult?
    ) {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(context)) return
        println("=== [DakaSyncAdapter] 账号同步开始执行 ===")

        serviceScope.launch {
            try {
                // 确保前台服务正在运行
                // SyncAdapter 的作用是借系统同步框架周期性唤醒进程，保持提醒链路存活。
                // 打卡状态本身完全存在本地（ManualSignManager），无需与任何服务端同步。
                ensureKeepAliveServiceRunning()
                DiagnosticsStore.init(context)
                DiagnosticsStore.recordWorkerCheck("SyncAdapter：已唤醒并确认保活服务")
                println("[DakaSyncAdapter] 账号同步执行完成（仅保活）")

            } catch (e: Exception) {
                println("[DakaSyncAdapter] 异常: ${e.message}")
                e.printStackTrace()
            }
        }
    }

    private fun ensureKeepAliveServiceRunning() {
        if (!ReminderRuntime.isBackgroundEnhancementEnabled(context)) return
        try {
            val serviceIntent = android.content.Intent(context, KeepAliveService::class.java).apply {
                action = KeepAliveService.ACTION_START
            }
            context.startForegroundService(serviceIntent)
        } catch (e: Exception) {
            // 服务可能已在运行，忽略错误
        }
    }
}
