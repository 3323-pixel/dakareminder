package com.dakareminder.app.data

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import androidx.core.content.ContextCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.dakareminder.app.api.ServerChanApi
import com.dakareminder.app.receiver.SpotCheckAlarmReceiver
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.service.SpotCheckNotificationListenerService
import com.dakareminder.app.ui.AlarmActivity
import com.dakareminder.app.util.AlarmWakeup
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ReminderRuntime
import com.dakareminder.app.util.SpotCheckConfig
import com.dakareminder.app.util.SpotCheckSmsParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.abs

private val Context.spotCheckDataStore: DataStore<Preferences> by preferencesDataStore(name = "spot_check_store")

@Serializable
data class SpotCheckTask(
    val id: String,
    val sender: String,
    val rawBody: String,
    val normalizedBody: String,
    val matchedKeywords: List<String>,
    val receivedAtMillis: Long,
    val deadlineMillis: Long,
    val sourceChannel: String,
    val fingerprint: String,
    val completed: Boolean = false,
    val completedAtMillis: Long? = null,
    val dismissed: Boolean = false,
    val lastRemindedAtMillis: Long = 0L,
    val guardianNotified: Boolean = false,
    val isSimulatedTest: Boolean = false
) {
    fun isPendingConfirmation(): Boolean = !completed && !dismissed
}

object SpotCheckManager {

    private val ACTIVE_TASK_KEY = stringPreferencesKey("active_spot_check_task_v1")
    private val HISTORY_LIST_KEY = stringPreferencesKey("spot_check_history_v1")
    private val LAST_SUMMARY_KEY = stringPreferencesKey("spot_check_last_event_summary_v1")

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ingestMutex = Mutex()
    private val recentFingerprints = LinkedHashMap<String, Long>()
    private const val DEDUP_WINDOW_MS = 15 * 60_000L
    private const val MAX_HISTORY_SIZE = 20

    // RequestCodes 8100..8110 独立于日常打卡 (1000..4000)，互不覆盖
    private const val REQ_CHASE_NEXT = 8100
    private const val REQ_SPRINT_30M = 8101
    private const val REQ_SPRINT_15M = 8102
    private const val REQ_SPRINT_5M = 8103
    private const val REQ_SPRINT_2M = 8104
    private const val REQ_GUARDIAN_15M = 8105

    private val SPRINT_STAGES = listOf(
        30 to REQ_SPRINT_30M,
        15 to REQ_SPRINT_15M,
        5 to REQ_SPRINT_5M,
        2 to REQ_SPRINT_2M
    )

    private val KNOWN_SMS_PACKAGES = setOf(
        "com.android.mms",
        "com.miui.smsextra",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.hihonor.mms",
        "com.huawei.message",
        "com.android.messaging",
        "com.coloros.mms",
        "com.oplus.mms",
        "com.vivo.message",
        "com.meizu.pps",
        "com.lenovo.ideafriend",
        "com.asus.message"
    )

    private val logTimeFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

    fun observeActiveTask(context: Context): Flow<SpotCheckTask?> {
        val appContext = context.applicationContext
        return appContext.spotCheckDataStore.data.map { prefs ->
            decodeTask(prefs[ACTIVE_TASK_KEY])?.takeIf { it.isPendingConfirmation() }
        }
    }

    fun observeLastSummary(context: Context): Flow<String> {
        val appContext = context.applicationContext
        return appContext.spotCheckDataStore.data.map { prefs ->
            prefs[LAST_SUMMARY_KEY].orEmpty()
        }
    }

    suspend fun getActiveTaskOnce(context: Context): SpotCheckTask? {
        val prefs = context.applicationContext.spotCheckDataStore.data.first()
        return decodeTask(prefs[ACTIVE_TASK_KEY])?.takeIf { it.isPendingConfirmation() }
    }

    private fun decodeTask(raw: String?): SpotCheckTask? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<SpotCheckTask>(raw) }.getOrNull()
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            .orEmpty()
        if (flat.isBlank()) return false
        val expected = ComponentName(context, SpotCheckNotificationListenerService::class.java)
        return flat.split(":").any { entry ->
            val cn = ComponentName.unflattenFromString(entry)
            cn == expected || cn?.packageName == context.packageName
        }
    }

    fun createNotificationListenerSettingsIntent(context: Context): Intent {
        val cn = ComponentName(context, SpotCheckNotificationListenerService::class.java)
        return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            putExtra("android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME", cn.flattenToString())
        }
    }

    fun isSmsPermissionGranted(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isAllowedNotificationPackage(
        context: Context,
        pkg: String,
        allowOtherApps: Boolean
    ): Boolean {
        if (pkg.isBlank() || pkg == context.packageName) return false
        if (pkg in KNOWN_SMS_PACKAGES) return true
        val defaultSms = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
        if (!defaultSms.isNullOrBlank() && pkg == defaultSms) return true
        if (pkg.endsWith(".mms") || pkg.contains(".messaging")) return true
        return allowOtherApps
    }

    /**
     * 双通道统一入口（通知栏监听 + 短信广播 + 一键模拟测试），内置互斥锁与 15 分钟指纹去重
     */
    suspend fun ingestCandidateMessage(
        context: Context,
        sender: String,
        rawBody: String,
        sourceChannel: String,
        isSimulatedTest: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): SpotCheckTask? = ingestMutex.withLock {
        val appContext = context.applicationContext
        if (!ReminderRuntime.isEnabled(appContext)) return@withLock null

        val settingsRepo = SettingsRepository(appContext)
        val rawCfg = settingsRepo.getSpotCheckConfigOnce()
        val effectiveCfg = if (isSimulatedTest) rawCfg.copy(enabled = true) else rawCfg
        if (!effectiveCfg.enabled) return@withLock null

        val parsed = SpotCheckSmsParser.parse(
            sender = sender,
            rawText = rawBody,
            config = effectiveCfg,
            receivedAtMillis = nowMillis
        ) ?: return@withLock null

        // 过滤通知栏重连回放的已过期历史短信（截止时间已过去超过 2 分钟）
        if (!isSimulatedTest && parsed.deadlineMillis < nowMillis - 2 * 60_000L) {
            return@withLock null
        }

        val currentActive = getActiveTaskOnce(appContext)

        if (!isSimulatedTest) {
            // 1. 内存近期指纹去重
            pruneRecentFingerprints(nowMillis)
            val prevSeenAt = recentFingerprints[parsed.fingerprint]
            if (prevSeenAt != null && (nowMillis - prevSeenAt) <= DEDUP_WINDOW_MS) {
                println("[SpotCheckManager] 双通道指纹去重命中，跳过重复触发: ${parsed.fingerprint}")
                return@withLock currentActive
            }

            // 2. 与当前活跃待办核查单比对去重（同一截止时刻 ±90s 或归一化正文一致）
            if (currentActive != null && !currentActive.isSimulatedTest) {
                val sameDeadline = abs(currentActive.deadlineMillis - parsed.deadlineMillis) <= 90_000L
                val sameTextRecent = (
                    SpotCheckSmsParser.buildNormalizedText(currentActive.rawBody) ==
                        SpotCheckSmsParser.buildNormalizedText(parsed.rawBody)
                    ) && (nowMillis - currentActive.receivedAtMillis) <= DEDUP_WINDOW_MS
                if (currentActive.fingerprint == parsed.fingerprint || sameDeadline || sameTextRecent) {
                    recentFingerprints[parsed.fingerprint] = nowMillis
                    println("[SpotCheckManager] 当前已有相同核查任务在倒计时中，跳过重复建单")
                    return@withLock currentActive
                }
            }
            recentFingerprints[parsed.fingerprint] = nowMillis
        }

        val task = SpotCheckTask(
            id = "spot_${UUID.randomUUID()}",
            sender = parsed.sender,
            rawBody = parsed.rawBody,
            normalizedBody = parsed.normalizedBody,
            matchedKeywords = parsed.matchedKeywords,
            receivedAtMillis = nowMillis,
            deadlineMillis = parsed.deadlineMillis,
            sourceChannel = sourceChannel,
            fingerprint = parsed.fingerprint,
            completed = false,
            lastRemindedAtMillis = nowMillis,
            guardianNotified = false,
            isSimulatedTest = isSimulatedTest
        )

        val timeTag = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).format(logTimeFmt)
        val dlTag = SpotCheckSmsParser.formatDeadlineHms(task.deadlineMillis, nowMillis)
        val summary = "$timeTag 捕获核查（$sourceChannel · 截止 $dlTag）"

        saveActiveTaskAndHistory(appContext, task, summary)
        DiagnosticsStore.init(appContext)
        DiagnosticsStore.recordTempReminderFire("突击核查[$sourceChannel] 截止 $dlTag")

        scheduleAlarmsForTask(appContext, task, effectiveCfg, nowMillis)
        triggerSpotCheckAlarm(appContext, task, nowMillis)
        return@withLock task
    }

    /**
     * 用户在首页通过算术验证码确认已完成人脸核查 -> 停止闹钟并清空全部追呼调度
     */
    suspend fun completeActiveTask(
        context: Context,
        taskId: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ) = ingestMutex.withLock {
        val appContext = context.applicationContext
        val current = getActiveTaskOnce(appContext) ?: return@withLock
        if (taskId != null && current.id != taskId) return@withLock

        val completedTask = current.copy(
            completed = true,
            completedAtMillis = nowMillis
        )
        val timeTag = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).format(logTimeFmt)
        saveActiveTaskAndHistory(appContext, completedTask, "$timeTag 已确认完成核查")
        cancelAllSpotCheckAlarms(appContext)
        SignPlatformLaunchTracker.clearSpotCheck()
        if (AlarmService.isRingingForSpotCheck(current.id)) {
            AlarmService.stopAlarm(appContext, recordDismiss = false)
            AlarmActivity.finishIfShowing(appContext)
        }
    }

    /**
     * 关闭模拟测试卡片，或手动解除已超时的旧核查卡片
     */
    suspend fun dismissActiveTask(
        context: Context,
        taskId: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ) = ingestMutex.withLock {
        val appContext = context.applicationContext
        val current = getActiveTaskOnce(appContext) ?: return@withLock
        if (taskId != null && current.id != taskId) return@withLock

        val dismissedTask = current.copy(dismissed = true)
        val timeTag = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).format(logTimeFmt)
        val note = if (current.isSimulatedTest) "$timeTag 已结束模拟核查测试" else "$timeTag 已手动关闭核查待办"
        saveActiveTaskAndHistory(appContext, dismissedTask, note)
        cancelAllSpotCheckAlarms(appContext)
        SignPlatformLaunchTracker.clearSpotCheck()
        if (AlarmService.isRingingForSpotCheck(current.id)) {
            AlarmService.stopAlarm(appContext, recordDismiss = false)
            AlarmActivity.finishIfShowing(appContext)
        }
    }

    /**
     * 精确闹钟或后台巡检到期回调
     */
    suspend fun onScheduledAlarmFired(
        context: Context,
        taskId: String?,
        alarmKind: String,
        nowMillis: Long = System.currentTimeMillis()
    ) = ingestMutex.withLock {
        val appContext = context.applicationContext
        if (!ReminderRuntime.isEnabled(appContext)) {
            cancelAllSpotCheckAlarms(appContext)
            return@withLock
        }
        val active = getActiveTaskOnce(appContext)
        if (active == null || (taskId != null && active.id != taskId)) {
            if (active == null) cancelAllSpotCheckAlarms(appContext)
            return@withLock
        }

        val settingsRepo = SettingsRepository(appContext)
        val cfg = settingsRepo.getSpotCheckConfigOnce()

        if (alarmKind == SpotCheckAlarmReceiver.KIND_GUARDIAN) {
            maybeNotifyGuardian(appContext, settingsRepo, active, nowMillis)
            return@withLock
        }

        // 若截止时间已过超过 2 分钟，停止无限夜间追呼，保留首页红卡提示用户
        if (nowMillis > active.deadlineMillis + 2 * 60_000L) {
            cancelAllSpotCheckAlarms(appContext)
            return@withLock
        }

        // 若距截止已不足 15 分钟且尚未通知家属，顺带兜底检查一次家属推送
        if ((active.deadlineMillis - nowMillis) in 1..(15 * 60_000L)) {
            maybeNotifyGuardian(appContext, settingsRepo, active, nowMillis)
        }

        val refreshed = getActiveTaskOnce(appContext) ?: return@withLock
        // 40 秒防抖：避免 10 分钟追呼与 15 分钟冲刺在同一分钟重叠双响
        if (refreshed.lastRemindedAtMillis > 0L && (nowMillis - refreshed.lastRemindedAtMillis) < 40_000L) {
            scheduleAlarmsForTask(appContext, refreshed, cfg, nowMillis)
            return@withLock
        }

        val updated = refreshed.copy(lastRemindedAtMillis = nowMillis)
        saveActiveTaskOnly(appContext, updated)
        scheduleAlarmsForTask(appContext, updated, cfg, nowMillis)
        triggerSpotCheckAlarm(appContext, updated, nowMillis)
    }

    /**
     * 供用户点击全屏提醒「稍后处理 / 去打卡」或开机重启后恢复下一次追呼闹钟
     */
    suspend fun rescheduleActiveTaskIfNeeded(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val appContext = context.applicationContext
        if (!ReminderRuntime.isEnabled(appContext)) {
            cancelAllSpotCheckAlarms(appContext)
            return
        }
        val active = getActiveTaskOnce(appContext)
        if (active == null || nowMillis > active.deadlineMillis + 2 * 60_000L) {
            cancelAllSpotCheckAlarms(appContext)
            return
        }
        val cfg = SettingsRepository(appContext).getSpotCheckConfigOnce()
        scheduleAlarmsForTask(appContext, active, cfg, nowMillis)
    }

    /**
     * WorkManager 后台巡检兜底：若存在未确认核查且距上次响铃已超追呼间隔，自动补响
     */
    suspend fun checkActiveTaskInBackground(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val appContext = context.applicationContext
        val active = getActiveTaskOnce(appContext) ?: return
        if (nowMillis > active.deadlineMillis + 60_000L) return
        val cfg = SettingsRepository(appContext).getSpotCheckConfigOnce()
        val chaseMs = cfg.sanitized().chaseIntervalMinutes * 60_000L
        if (nowMillis - active.lastRemindedAtMillis >= chaseMs) {
            onScheduledAlarmFired(appContext, active.id, SpotCheckAlarmReceiver.KIND_CHASE, nowMillis)
        } else {
            scheduleAlarmsForTask(appContext, active, cfg, nowMillis)
        }
    }

    fun cancelAllSpotCheckAlarms(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val allCodes = listOf(
            REQ_CHASE_NEXT,
            REQ_SPRINT_30M,
            REQ_SPRINT_15M,
            REQ_SPRINT_5M,
            REQ_SPRINT_2M,
            REQ_GUARDIAN_15M
        )
        for (code in allCodes) {
            val pi = PendingIntent.getBroadcast(
                appContext,
                code,
                Intent(appContext, SpotCheckAlarmReceiver::class.java).apply {
                    action = SpotCheckAlarmReceiver.ACTION_SPOT_CHECK_ALARM
                },
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                alarmManager.cancel(pi)
                pi.cancel()
            }
        }
    }

    private fun scheduleAlarmsForTask(
        context: Context,
        task: SpotCheckTask,
        config: SpotCheckConfig,
        nowMillis: Long
    ) {
        cancelAllSpotCheckAlarms(context)
        if (!task.isPendingConfirmation() || nowMillis >= task.deadlineMillis) return

        val cleanCfg = config.sanitized()
        val sprintTimes = mutableListOf<Long>()

        // 1. 截止前 30 / 15 / 5 / 2 分钟四级极限冲刺闹钟
        for ((leadMin, reqCode) in SPRINT_STAGES) {
            val triggerAt = task.deadlineMillis - leadMin * 60_000L
            if (triggerAt > nowMillis + 25_000L) {
                sprintTimes += triggerAt
                scheduleBroadcastAlarm(
                    context = context,
                    requestCode = reqCode,
                    triggerAtMillis = triggerAt,
                    taskId = task.id,
                    kind = SpotCheckAlarmReceiver.KIND_SPRINT
                )
            }
        }

        // 2. 下一次常规追呼闹钟（剩余不足 20 分钟时自动加密为每 5 分钟追呼）
        val remainMs = task.deadlineMillis - nowMillis
        val effectiveChaseMin = if (remainMs <= 20 * 60_000L) {
            minOf(cleanCfg.chaseIntervalMinutes, 5)
        } else {
            cleanCfg.chaseIntervalMinutes
        }
        var nextChaseAt = nowMillis + effectiveChaseMin * 60_000L
        if (nextChaseAt >= task.deadlineMillis && remainMs > 60_000L) {
            nextChaseAt = maxOf(nowMillis + 30_000L, task.deadlineMillis - 60_000L)
        }
        val collidesSprint = sprintTimes.any { abs(it - nextChaseAt) <= 45_000L }
        if (nextChaseAt < task.deadlineMillis && !collidesSprint) {
            scheduleBroadcastAlarm(
                context = context,
                requestCode = REQ_CHASE_NEXT,
                triggerAtMillis = nextChaseAt,
                taskId = task.id,
                kind = SpotCheckAlarmReceiver.KIND_CHASE
            )
        }

        // 3. 截止前 15 分钟家属 Server酱 兜底预警（模拟测试不发真实微信以免惊动家属）
        if (!task.isSimulatedTest && !task.guardianNotified) {
            val guardianAt = task.deadlineMillis - 15 * 60_000L
            if (guardianAt > nowMillis + 10_000L) {
                scheduleBroadcastAlarm(
                    context = context,
                    requestCode = REQ_GUARDIAN_15M,
                    triggerAtMillis = guardianAt,
                    taskId = task.id,
                    kind = SpotCheckAlarmReceiver.KIND_GUARDIAN
                )
            }
        }
    }

    private fun scheduleBroadcastAlarm(
        context: Context,
        requestCode: Int,
        triggerAtMillis: Long,
        taskId: String,
        kind: String
    ) {
        val intent = Intent(context, SpotCheckAlarmReceiver::class.java).apply {
            action = SpotCheckAlarmReceiver.ACTION_SPOT_CHECK_ALARM
            putExtra(SpotCheckAlarmReceiver.EXTRA_TASK_ID, taskId)
            putExtra(SpotCheckAlarmReceiver.EXTRA_ALARM_KIND, kind)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        AlarmWakeup.schedule(context, triggerAtMillis, pi)
    }

    private fun triggerSpotCheckAlarm(
        context: Context,
        task: SpotCheckTask,
        nowMillis: Long
    ) {
        val remainMs = (task.deadlineMillis - nowMillis).coerceAtLeast(0L)
        val remainMin = ((remainMs + 59_999L) / 60_000L).coerceAtLeast(1L)
        val dlText = SpotCheckSmsParser.formatDeadlineHms(task.deadlineMillis, nowMillis)
        val isUrgent = remainMs <= 20 * 60_000L

        val title = when {
            task.isSimulatedTest -> "🚨 突击核查模拟测试"
            isUrgent -> "🚨 紧急核查仅剩${remainMin}分钟"
            else -> "🚨 收到突击核查短信"
        }
        val snippet = if (task.normalizedBody.length > 90) {
            task.normalizedBody.take(90) + "…"
        } else {
            task.normalizedBody
        }
        val message = "请在 $dlText 前（仅剩 $remainMin 分钟）完成人脸核查签到！\n完成后请返回本应用确认解除追呼。\n\n短信内容：$snippet"

        AlarmService.startAlarm(
            context = context,
            title = title,
            message = message,
            spotCheckId = task.id
        )
    }

    private suspend fun maybeNotifyGuardian(
        context: Context,
        settingsRepo: SettingsRepository,
        task: SpotCheckTask,
        nowMillis: Long
    ) {
        if (task.isSimulatedTest || task.guardianNotified || task.completed || task.dismissed) return
        val guardianEnabled = settingsRepo.guardianEnabled.first()
        if (!guardianEnabled) return
        val sendKey = settingsRepo.guardianSendKey.first().trim()
        if (sendKey.isBlank()) return

        val guardianName = settingsRepo.guardianName.first().trim().ifBlank { "被监护人" }
        val dlText = SpotCheckSmsParser.formatDeadlineHms(task.deadlineMillis, nowMillis)
        val remainMin = ((task.deadlineMillis - nowMillis + 59_999L) / 60_000L).coerceAtLeast(1L)
        val title = "紧急：${guardianName}收到突击核查尚未确认（剩${remainMin}分）"
        val desp = "${guardianName}收到突击核查短信，要求在 **$dlText** 前完成人脸签到（目前仅剩约 ${remainMin} 分钟），本机尚未完成确认，请立即电话提醒！\n\n短信摘要：${task.normalizedBody}"

        val res = ServerChanApi.send(sendKey, title, desp)
        if (res.isSuccess) {
            val updated = task.copy(guardianNotified = true)
            saveActiveTaskOnly(context, updated)
            val ts = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).format(logTimeFmt)
            settingsRepo.saveLastGuardianPushSummary("$ts 推送成功 · 突击核查紧急预警")
        }
    }

    private suspend fun saveActiveTaskOnly(context: Context, task: SpotCheckTask) {
        val encoded = json.encodeToString(task)
        context.spotCheckDataStore.edit { prefs ->
            prefs[ACTIVE_TASK_KEY] = encoded
        }
    }

    private suspend fun saveActiveTaskAndHistory(
        context: Context,
        task: SpotCheckTask,
        summary: String
    ) {
        context.spotCheckDataStore.edit { prefs ->
            if (task.isPendingConfirmation()) {
                prefs[ACTIVE_TASK_KEY] = json.encodeToString(task)
            } else {
                prefs.remove(ACTIVE_TASK_KEY)
            }
            val oldHistory = runCatching {
                json.decodeFromString<List<SpotCheckTask>>(prefs[HISTORY_LIST_KEY] ?: "[]")
            }.getOrDefault(emptyList())
            val merged = (listOf(task) + oldHistory.filterNot { it.id == task.id })
                .take(MAX_HISTORY_SIZE)
            prefs[HISTORY_LIST_KEY] = json.encodeToString(merged)
            prefs[LAST_SUMMARY_KEY] = summary
        }
    }

    private fun pruneRecentFingerprints(nowMillis: Long) {
        val iter = recentFingerprints.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (nowMillis - entry.value > DEDUP_WINDOW_MS) {
                iter.remove()
            }
        }
    }
}
