package com.dakareminder.app.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Parcelable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.SpotCheckManager
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ReminderRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 突击核查通知栏监听通道（主力通道，完美突破小米 MIUI/HyperOS 对 1068 号段“通知类短信”广播拦截）
 * 全程纯本地匹配关键词，不联网、不上传任何通知内容。
 */
class SpotCheckNotificationListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        fun ensureReboundIfPermitted(context: Context) {
            if (!SpotCheckManager.isNotificationListenerEnabled(context)) return
            runCatching {
                requestRebind(ComponentName(context, SpotCheckNotificationListenerService::class.java))
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching {
            DiagnosticsStore.init(applicationContext)
            DiagnosticsStore.recordWorkerCheck("短信通知栏监听服务已连接")
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (sbn.isOngoing) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val nowMillis = System.currentTimeMillis()
        // 忽略超过 10 分钟前的旧历史未读通知（防止重启重连时回放昨日旧短信）
        if (sbn.postTime > 0L && (nowMillis - sbn.postTime) > 10 * 60_000L) return
        if (!ReminderRuntime.isEnabled(applicationContext)) return

        val extracted = extractTitleAndFullBody(notification) ?: return
        val appCtx = applicationContext

        scope.launch {
            runCatching {
                val cfg = SettingsRepository(appCtx).getSpotCheckConfigOnce()
                if (!cfg.enabled) return@launch
                if (!SpotCheckManager.isAllowedNotificationPackage(appCtx, pkg, cfg.monitorOtherAppNotifications)) {
                    return@launch
                }
                SpotCheckManager.ingestCandidateMessage(
                    context = appCtx,
                    sender = extracted.first,
                    rawBody = extracted.second,
                    sourceChannel = "通知栏监听",
                    isSimulatedTest = false,
                    nowMillis = nowMillis
                )
            }.onFailure { e ->
                println("[SpotCheckNotificationListener] 解析异常: ${e.message}")
            }
        }
    }

    private fun extractTitleAndFullBody(notification: Notification): Pair<String, String>? {
        val extras = notification.extras ?: return null
        val title = (
            extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
                ?: extras.getCharSequence(Notification.EXTRA_TITLE)
            )?.toString()?.trim().orEmpty()

        // 优先取 EXTRA_BIG_TEXT 与 MessagingStyle 最新消息，避免 70+ 字长短信被截断丢失末尾“人脸签到”或时间戳
        val candidates = mutableListOf<String>()
        extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { candidates += it }

        extractLatestMessagingStyleText(extras)?.takeIf { it.isNotEmpty() }?.let { candidates += it }

        extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { candidates += it }

        notification.tickerText?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { candidates += it }

        val bestBody = candidates.maxByOrNull { it.length } ?: return null
        return title to bestBody
    }

    @Suppress("DEPRECATION")
    private fun extractLatestMessagingStyleText(extras: Bundle): String? {
        val rawArr: Array<Parcelable> = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
        val lastBundle = rawArr.lastOrNull() as? Bundle ?: return null
        return lastBundle.getCharSequence("text")?.toString()?.trim()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
