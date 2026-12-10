package com.dakareminder.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Telephony
import com.dakareminder.app.data.SpotCheckManager
import com.dakareminder.app.util.ReminderRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 原生短信广播接收通道：
 * 同步持有 PARTIAL_WAKE_LOCK 并在 onReceive 生命周期内完成解析与 AlarmService 前台响铃拉起，
 * 保留 Android 14/15 广播接收期的后台启动前台服务豁免权。
 */
class SmsSpotCheckReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val appContext = context.applicationContext
        if (!ReminderRuntime.isEnabled(appContext)) return

        val messages = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull()
        if (messages.isNullOrEmpty()) return

        // 将同一发送方的多段长短信（>70字分片 PDU）按顺序完整拼接后再做关键词与时间戳解析
        val groupedBySender = linkedMapOf<String, StringBuilder>()
        for (sms in messages) {
            if (sms == null) continue
            val sender = (sms.displayOriginatingAddress ?: sms.originatingAddress ?: "短信").trim()
            val part = sms.displayMessageBody ?: sms.messageBody ?: ""
            if (part.isNotEmpty()) {
                groupedBySender.getOrPut(sender) { StringBuilder() }.append(part)
            }
        }
        if (groupedBySender.isEmpty()) return

        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = pm?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "dakareminder:sms_recv_wl"
        )?.apply {
            setReferenceCounted(false)
            runCatching { acquire(12_000L) }
        }

        val nowMillis = System.currentTimeMillis()
        try {
            SpotCheckManager.ensureBackgroundWatchersAlive(appContext)
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(8_000L) {
                    for ((sender, fullBodyBuilder) in groupedBySender) {
                        SpotCheckManager.ingestCandidateMessage(
                            context = appContext,
                            sender = sender,
                            rawBody = fullBodyBuilder.toString(),
                            sourceChannel = "短信广播",
                            isSimulatedTest = false,
                            nowMillis = nowMillis,
                            isFreshArrival = true
                        )
                    }
                }
            }
        } catch (e: Exception) {
            println("[SmsSpotCheckReceiver] 处理短信广播异常: ${e.message}")
        } finally {
            runCatching {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                }
            }
        }
    }
}
