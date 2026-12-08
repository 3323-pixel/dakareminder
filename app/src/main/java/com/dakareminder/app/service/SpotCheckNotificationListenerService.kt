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
import kotlinx.coroutines.delay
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

    override fun onCreate() {
        super.onCreate()
        SmsInboxObserver.ensureRegistered(applicationContext)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val appCtx = applicationContext
        SmsInboxObserver.ensureRegistered(appCtx)
        runCatching {
            DiagnosticsStore.init(appCtx)
            DiagnosticsStore.recordWorkerCheck("短信通知栏监听服务已连接")
        }
        // 连接瞬间扫描当前状态栏已存在的未读短信通知 + 收件箱最近短信
        runCatching { activeNotifications }.getOrNull()?.forEach { sbn ->
            processStatusBarNotification(sbn, isRealtimePost = false)
        }
        scope.launch {
            runCatching { SpotCheckManager.scanRecentInboxSms(appCtx, "通知服务启动扫描") }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        processStatusBarNotification(sbn, isRealtimePost = true)
    }

    private fun processStatusBarNotification(
        sbn: StatusBarNotification?,
        isRealtimePost: Boolean
    ) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (sbn.isOngoing) return

        val nowMillis = System.currentTimeMillis()
        // 仅在服务重连回放旧通知时过滤 20 分钟前的历史通知；
        // 实时新到达的 onNotificationPosted 绝不因已有联系人旧会话沿用早期 postTime 而丢弃！
        if (!isRealtimePost && sbn.postTime > 0L && (nowMillis - sbn.postTime) > 20 * 60_000L) return
        val appCtx = applicationContext
        if (!ReminderRuntime.isEnabled(appCtx)) return

        val extracted = extractTitleAndFullBody(notification)

        scope.launch {
            runCatching {
                val cfg = SettingsRepository(appCtx).getSpotCheckConfigOnce()
                if (!cfg.enabled) return@launch
                if (extracted != null) {
                    // 通用解析：无论是系统默认短信、智能短信卡片/原子通知还是政务小程序通知，只要命中核查关键词即捕获
                    val combinedText = if (extracted.first.isNotBlank() && !extracted.second.contains(extracted.first)) {
                        "${extracted.first}\n${extracted.second}"
                    } else {
                        extracted.second
                    }
                    SpotCheckManager.ingestCandidateMessage(
                        context = appCtx,
                        sender = extracted.first,
                        rawBody = combinedText,
                        sourceChannel = "通知栏监听",
                        isSimulatedTest = false,
                        nowMillis = nowMillis,
                        isFreshArrival = isRealtimePost
                    )
                }
                // 任意外部通知到达时，若已授权读取短信，顺带联动扫描一次标准 Telephony.Sms 收件箱（覆盖通知被折叠/隐藏详情场景）
                if (SpotCheckManager.isReadSmsGranted(appCtx)) {
                    delay(600L)
                    SpotCheckManager.scanRecentInboxSms(appCtx, "通知联动收件箱")
                }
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

        // 收集所有可能承载完整长短信与折叠列表的字段（BIG_TEXT / MessagingStyle / InboxStyle TEXT_LINES / TEXT / ticker）
        val segments = linkedSetOf<String>()
        extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { segments += it }

        extractAllMessagingStyleTexts(extras)?.takeIf { it.isNotEmpty() }?.let { segments += it }

        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("\n")
            ?.let { segments += it }

        extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { segments += it }

        extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { segments += it }

        extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { segments += it }

        notification.tickerText?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { segments += it }

        if (segments.isEmpty()) return null
        return title to segments.joinToString("\n")
    }

    @Suppress("DEPRECATION")
    private fun extractAllMessagingStyleTexts(extras: Bundle): String? {
        val texts = mutableListOf<String>()
        for (key in listOf(Notification.EXTRA_MESSAGES, Notification.EXTRA_HISTORIC_MESSAGES)) {
            val rawArr: Array<Parcelable> = extras.getParcelableArray(key) ?: continue
            for (item in rawArr) {
                val b = item as? Bundle ?: continue
                val sender = b.getCharSequence("sender")?.toString()?.trim().orEmpty()
                val txt = b.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (txt.isNotEmpty()) {
                    texts += if (sender.isNotEmpty()) "$sender: $txt" else txt
                }
            }
        }
        return texts.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
