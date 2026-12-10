package com.dakareminder.app.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Parcelable
import android.os.PowerManager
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

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        // 被国产系统内存清理临时解绑时立即请求系统重新绑定
        ensureReboundIfPermitted(applicationContext)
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

        val extracted = extractTitleAndFullBody(notification, nowMillis)
        val isSmsPkg = SpotCheckManager.isKnownSmsPackage(appCtx, pkg)

        scope.launch {
            val pm = if (isRealtimePost && isSmsPkg) appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager else null
            val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dakareminder:nls_wl")?.apply {
                setReferenceCounted(false)
                runCatching { acquire(10_000L) }
            }
            try {
                runCatching {
                    val cfg = SettingsRepository(appCtx).getSpotCheckConfigOnce()
                    if (!cfg.enabled) return@runCatching
                    // 默认严格仅监听系统短信/信息组件，杜绝微信聊天、银行生物识别、新闻推送等非短信通知误报！
                    if (!SpotCheckManager.isAllowedNotificationPackage(appCtx, pkg, cfg.allowNonSmsApps)) {
                        return@runCatching
                    }
                    if (extracted != null) {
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
                    // 仅当系统短信包发出新通知时，联动扫描一次标准 Telephony.Sms 收件箱
                    if (isSmsPkg && SpotCheckManager.isReadSmsGranted(appCtx)) {
                        delay(600L)
                        SpotCheckManager.scanRecentInboxSms(appCtx, "通知联动收件箱")
                    }
                }.onFailure { e ->
                    println("[SpotCheckNotificationListener] 解析异常: ${e.message}")
                }
            } finally {
                runCatching { if (wl?.isHeld == true) wl.release() }
            }
        }
    }

    private fun extractTitleAndFullBody(notification: Notification, nowMillis: Long): Pair<String, String>? {
        val extras = notification.extras ?: return null
        val title = (
            extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
                ?: extras.getCharSequence(Notification.EXTRA_TITLE)
            )?.toString()?.trim().orEmpty()

        // 严禁拼接历史未读消息列表（EXTRA_HISTORIC_MESSAGES / 全量 EXTRA_TEXT_LINES），
        // 仅提取当前最新一条通知正文，彻底杜绝新来普通短信把上午未划掉的旧核查通知重新带出导致误报！
        val latestMessagingText = extractLatestSingleMessagingText(extras, nowMillis)
        if (latestMessagingText == SKIP_STALE_MESSAGE_TOKEN) return null

        val primaryBody = listOfNotNull(
            latestMessagingText?.takeIf { it.isNotEmpty() },
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.lastOrNull()?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            notification.tickerText?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        ).maxByOrNull { it.length } ?: return null

        return title to primaryBody
    }

    @Suppress("DEPRECATION")
    private fun extractLatestSingleMessagingText(extras: Bundle, nowMillis: Long): String? {
        val rawArr: Array<Parcelable> = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
        val lastBundle = rawArr.lastOrNull() as? Bundle ?: return null
        val msgTime = lastBundle.getLong("time", 0L)
        if (msgTime > 0L && (nowMillis - msgTime) > 10 * 60_000L) {
            return SKIP_STALE_MESSAGE_TOKEN
        }
        val sender = lastBundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
        val txt = lastBundle.getCharSequence("text")?.toString()?.trim().orEmpty()
        if (txt.isEmpty()) return null
        return if (sender.isNotEmpty()) "$sender: $txt" else txt
    }

    private val SKIP_STALE_MESSAGE_TOKEN = "__SKIP_STALE_MSG__"

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
