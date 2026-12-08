package com.dakareminder.app.data

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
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
        "com.xiaomi.rcs",
        "com.xiaomi.xmsf",
        "com.miui.notification",
        "com.miui.securitycenter",
        "com.cmcc.ccs",
        "com.chinamobile.rcs",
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

    enum class XiaomiServiceSmsState {
        NOT_XIAOMI,
        ALLOWED,
        BLOCKED,
        UNKNOWN
    }

    data class InboxScanReport(
        val readPermissionGranted: Boolean,
        val totalRecentSmsCount: Int,
        val bracketNoticeSmsCount: Int,
        val matchedSpotCheck: Boolean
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

    fun isReceiveSmsGranted(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isReadSmsGranted(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isSmsPermissionGranted(context: Context): Boolean {
        return isReceiveSmsGranted(context) && isReadSmsGranted(context)
    }

    fun isXiaomiDevice(): Boolean {
        val m = (Build.MANUFACTURER ?: "").lowercase()
        val b = (Build.BRAND ?: "").lowercase()
        return m.contains("xiaomi") || b.contains("xiaomi") || b.contains("redmi") || b.contains("poco")
    }

    /**
     * 检测小米 MIUI / 澎湃 OS 专属「通知类短信」(OP_READ_NOTIFICATION_SMS = 10018) 权限状态。
     * 小米会将任何含【…平台】通知字样的短信（包括本机双卡互发测试）归为通知类短信：若未允许，广播和收件箱查询均会被系统隐藏。
     */
    fun getXiaomiServiceSmsState(context: Context): XiaomiServiceSmsState {
        if (!isXiaomiDevice()) return XiaomiServiceSmsState.NOT_XIAOMI
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return XiaomiServiceSmsState.UNKNOWN
            val method = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java
            )
            val mode = method.invoke(appOps, 10018, Process.myUid(), context.packageName) as? Int
                ?: return XiaomiServiceSmsState.UNKNOWN
            if (mode == AppOpsManager.MODE_ALLOWED) {
                XiaomiServiceSmsState.ALLOWED
            } else {
                XiaomiServiceSmsState.BLOCKED
            }
        } catch (_: Throwable) {
            XiaomiServiceSmsState.UNKNOWN
        }
    }

    /**
     * 一键直达小米原生应用权限编辑页（可直接把「短信」和「通知类短信」设为始终允许），失败时自动回退系统应用详情页。
     */
    fun openXiaomiPermissionEditor(context: Context) {
        val pkg = context.packageName
        val candidates = listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity"
                )
                putExtra("extra_pkgname", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                putExtra("extra_pkgname", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidates) {
            if (runCatching { context.startActivity(intent) }.isSuccess) {
                return
            }
        }
    }

    fun isKnownSmsPackage(context: Context, pkg: String): Boolean {
        if (pkg.isBlank() || pkg == context.packageName) return false
        if (pkg in KNOWN_SMS_PACKAGES) return true
        val defaultSms = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
        if (!defaultSms.isNullOrBlank() && pkg == defaultSms) return true
        return pkg.endsWith(".mms") || pkg.contains(".messaging") || pkg.contains("smsextra")
    }

    fun isAllowedNotificationPackage(
        context: Context,
        pkg: String,
        allowOtherApps: Boolean
    ): Boolean {
        if (pkg.isBlank() || pkg == context.packageName) return false
        if (isKnownSmsPackage(context, pkg)) return true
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
            // 3. 与持久化历史记录比对去重（防止收件箱扫描重复触发已完成或已关闭的同条短信）
            val historyRaw = appContext.spotCheckDataStore.data.first()[HISTORY_LIST_KEY]
            val historyList = runCatching {
                json.decodeFromString<List<SpotCheckTask>>(historyRaw ?: "[]")
            }.getOrDefault(emptyList())
            val alreadyHandledInHistory = historyList.any { hist ->
                !hist.isSimulatedTest &&
                    (nowMillis - hist.receivedAtMillis) <= 6 * 3600_000L &&
                    (hist.fingerprint == parsed.fingerprint || abs(hist.deadlineMillis - parsed.deadlineMillis) <= 90_000L)
            }
            if (alreadyHandledInHistory) {
                recentFingerprints[parsed.fingerprint] = nowMillis
                return@withLock currentActive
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
        val dlTag = SpotCheckSmsParser.formatDeadlineHm(task.deadlineMillis, nowMillis)
        val summary = "$timeTag 捕获限时提醒（$sourceChannel · 截止 $dlTag）"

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
        saveActiveTaskAndHistory(appContext, completedTask, "$timeTag 已确认完成限时打卡")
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
        val note = if (current.isSimulatedTest) "$timeTag 已结束模拟测试" else "$timeTag 已手动关闭限时待办"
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
     * 通道3：主动扫描系统收件箱 content://sms/inbox 最近 45 分钟内的已接收短信。
     * 即使本机双卡互发时停留在短信对话页不弹通知、或广播被拦截，只要收件箱可读就能立即捕获未过期核查短信。
     */
    suspend fun scanRecentInboxSms(
        context: Context,
        sourceChannel: String = "短信收件箱",
        nowMillis: Long = System.currentTimeMillis()
    ): InboxScanReport {
        val appContext = context.applicationContext
        if (!isReadSmsGranted(appContext)) {
            return InboxScanReport(
                readPermissionGranted = false,
                totalRecentSmsCount = 0,
                bracketNoticeSmsCount = 0,
                matchedSpotCheck = false
            )
        }
        var totalCount = 0
        var bracketCount = 0
        var matched = false
        val sinceMillis = nowMillis - 45 * 60_000L
        val candidates = mutableListOf<Pair<String, String>>()

        runCatching {
            appContext.contentResolver.query(
                Uri.parse("content://sms/inbox"),
                arrayOf("_id", "address", "body", "date"),
                "date >= ?",
                arrayOf(sinceMillis.toString()),
                "date DESC"
            )?.use { cursor ->
                val addrIdx = cursor.getColumnIndex("address")
                val bodyIdx = cursor.getColumnIndex("body")
                var inspected = 0
                while (cursor.moveToNext() && inspected < 15) {
                    inspected++
                    val sender = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    if (body.isBlank()) continue
                    totalCount++
                    if (body.contains("【") || body.contains("[") || body.contains("通知")) {
                        bracketCount++
                    }
                    candidates += (sender to body)
                }
            }
        }.onFailure { e ->
            println("[SpotCheckManager] 查询 content://sms/inbox 异常: ${e.message}")
        }

        if (ReminderRuntime.isEnabled(appContext)) {
            val beforeActiveId = getActiveTaskOnce(appContext)?.id
            for ((sender, body) in candidates) {
                val res = ingestCandidateMessage(
                    context = appContext,
                    sender = sender,
                    rawBody = body,
                    sourceChannel = sourceChannel,
                    isSimulatedTest = false,
                    nowMillis = nowMillis
                )
                if (res != null && res.id != beforeActiveId) {
                    matched = true
                    break
                }
            }
        }

        return InboxScanReport(
            readPermissionGranted = true,
            totalRecentSmsCount = totalCount,
            bracketNoticeSmsCount = bracketCount,
            matchedSpotCheck = matched
        )
    }

    /**
     * WorkManager 后台巡检兜底：先扫描一次收件箱，再检查活跃待办追呼
     */
    suspend fun checkActiveTaskInBackground(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val appContext = context.applicationContext
        runCatching { scanRecentInboxSms(appContext, "后台收件箱巡检", nowMillis) }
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
        val title = SpotCheckSmsParser.buildDiscreetPopupTitle()
        val message = SpotCheckSmsParser.buildDiscreetPopupMessage(
            deadlineMillis = task.deadlineMillis,
            nowMillis = nowMillis,
            isSimulatedTest = task.isSimulatedTest
        )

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

        val guardianName = settingsRepo.guardianName.first().trim().ifBlank { "家人" }
        val dlText = SpotCheckSmsParser.formatDeadlineHm(task.deadlineMillis, nowMillis)
        val remainMin = ((task.deadlineMillis - nowMillis + 59_999L) / 60_000L).coerceAtLeast(1L)
        val title = "提醒：${guardianName}有一项限时打卡待完成（剩${remainMin}分）"
        val desp = "${guardianName}有一项限时打卡需在 **$dlText** 前完成（目前剩余约 ${remainMin} 分钟），本机尚未确认完成，请及时电话或微信提醒。"

        val res = ServerChanApi.send(sendKey, title, desp)
        if (res.isSuccess) {
            val updated = task.copy(guardianNotified = true)
            saveActiveTaskOnly(context, updated)
            val ts = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).format(logTimeFmt)
            settingsRepo.saveLastGuardianPushSummary("$ts 推送成功 · 限时打卡提醒")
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
