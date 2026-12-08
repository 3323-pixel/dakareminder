package com.dakareminder.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.dakareminder.app.data.SpotCheckManager
import com.dakareminder.app.util.ReminderRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 原生短信广播接收通道（与通知栏监听互为双保险，支持多段长短信自动拼接）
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

        val nowMillis = System.currentTimeMillis()
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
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
            } catch (e: Exception) {
                println("[SmsSpotCheckReceiver] 处理短信广播异常: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }
}
