package com.dakareminder.app.service

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.dakareminder.app.data.SpotCheckManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 通道3：系统短信数据库 content://sms 实时观察器
 * 解决本机双卡互发或停留在「短信」App 前台对话页时系统不发状态栏通知、以及部分 ROM 拦截 SMS_RECEIVED 广播的场景。
 */
object SmsInboxObserver {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var isRegistered: Boolean = false
    @Volatile
    private var appContextRef: Context? = null

    private val debouncedScanRunnable = Runnable {
        val ctx = appContextRef ?: return@Runnable
        ioScope.launch {
            runCatching {
                SpotCheckManager.scanRecentInboxSms(ctx, sourceChannel = "短信收件箱监听")
            }
        }
    }

    private val contentObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            onChange(selfChange, null)
        }

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            mainHandler.removeCallbacks(debouncedScanRunnable)
            // 延迟 650ms 等待长短信多段合并落库完成
            mainHandler.postDelayed(debouncedScanRunnable, 650L)
        }
    }

    fun ensureRegistered(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (isRegistered) return
        synchronized(this) {
            if (isRegistered) return
            runCatching {
                appCtx.contentResolver.registerContentObserver(
                    Uri.parse("content://sms"),
                    true,
                    contentObserver
                )
                isRegistered = true
            }.onFailure { e ->
                println("[SmsInboxObserver] 注册 content://sms 观察器失败: ${e.message}")
            }
        }
    }
}
