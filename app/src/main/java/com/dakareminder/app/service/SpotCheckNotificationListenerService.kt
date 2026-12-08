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
            processStatusBarNotification(sbn)
        }
        scope.launch {
            runCatching { SpotCheckManager.scanRecentInboxSms(appCtx, "通知服务启动扫描") }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        processStatusBarNotification(sbn)
    }

    private fun processStatusBarNotification(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (sbn.isOngoing) return

        val nowMillis = System.currentTimeMillis()
        // 忽略超过 20 分钟前的旧历史未读通知（防止重启重连时回放昨日旧短信）
        if (sbn.postTime > 0L && (nowMillis - sbn.postTime) > 20 * 60_000L) return
        val appCtx = applicationContext
        if (!ReminderRuntime.isEnabled(appCtx)) return

        val extracted = extractTitleAndFullBody(notification)
        val isSmsPkg = SpotCheckManager.isKnownSmsPackage(appCtx, pkg)

        scope.launch {
            runCatching {
                val cfg = SettingsRepository(appCtx).getSpotCheckConfigOnce()
                if (!cfg.enabled) return@launch
                if (!SpotCheckManager.isAllowedNotificationPackage(appCtx, pkg, cfg.monitorOtherAppNotifications)) {
                    return@launch
                }
                if (extracted != null) {
                    // 将通知标题（小米智能短信常将“广东省社矫平台”提取到标题）与正文合并解析，避免漏掉关键词或时间戳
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
                        nowMillis = nowMillis
                    )
                }
                // 若来自系统短信包（哪怕通知被折叠成“您有1条通知类短信”隐藏了正文），联动扫描一次收件箱完整原文
                if (isSmsPkg && SpotCheckManager.isReadSmsGranted(appCtx)) {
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
