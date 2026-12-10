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
import com.dakareminder.app.service.KeepAliveService
import com.dakareminder.app.service.OverlayAlertService
import com.dakareminder.app.service.SmsInboxObserver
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
    val nextFollowUpAtMillis: Long = 0L,
    val guardianNotified: Boolean = false,
    val isSimulatedTest: Boolean = false
) {
    fun isPendingConfirmation(): Boolean = !completed && !dismissed
}

object SpotCheckManager {

    private val ACTIVE_TASK_KEY = stringPreferencesKey("active_spot_check_task_v1")
    private val HISTORY_LIST_KEY = stringPreferencesKey("spot_check_history_v1")
    private val LAST_SUMMARY_KEY = stringPreferencesKey("spot_check_last_event_summary_v1")
    private val HANDLED_INBOX_IDS_KEY = stringPreferencesKey("spot_check_handled_sms_ids_v1")

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val ingestMutex = Mutex()
    private val recentFingerprints = LinkedHashMap<String, Long>()
    // 90 秒跨通道防抖（合并同一条新短信同时触发的广播+通知栏+收件箱回调，同时允许 2 分钟后再次发送相同测试短信）
    private const val DEDUP_WINDOW_MS = 90_000L
    private const val MAX_HISTORY_SIZE = 20

    // RequestCodes 8100..8110 独立于日常打卡 (1000..4000)，互不覆盖
    private const val REQ_CHASE_NEXT = 8100
    private const val REQ_SPRINT_30M = 8101
    private const val REQ_SPRINT_15M = 8102
    private const val REQ_SPRINT_5M = 8103
    private const val REQ_SPRINT_2M = 8104
    private const val REQ_GUARDIAN_15M = 8105
    private const val REQ_IMMEDIATE_TRAMPOLINE = 8106

    private val SPRINT_STAGES = listOf(
        30 to REQ_SPRINT_30M,
        15 to REQ_SPRINT_15M,
        5 to REQ_SPRINT_5M,
        2 to REQ_SPRINT_2M
    )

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

    /**
     * 使用标准 Android AppOpsManager 检测短信权限是否被系统设为了「仅在使用中允许」(MODE_FOREGROUND)。
     * 若为 MODE_FOREGROUND，应用在后台时系统会拦截短信广播与收件箱读取，导致“只有打开 App 才弹窗”！
     */
    fun isSmsForegroundOnly(context: Context): Boolean {
        if (!isSmsPermissionGranted(context)) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
            val uid = Process.myUid()
            val pkg = context.packageName
            val readMode = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_READ_SMS, uid, pkg)
            val recvMode = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_RECEIVE_SMS, uid, pkg)
            readMode == AppOpsManager.MODE_FOREGROUND || recvMode == AppOpsManager.MODE_FOREGROUND
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * 后台也能真正读取与接收短信（「始终允许」，排除「仅在使用中允许」）
     */
    fun isSmsAlwaysAllowedInBackground(context: Context): Boolean {
        return isSmsPermissionGranted(context) && !isSmsForegroundOnly(context)
    }

    /**
     * 标准 Android 应用系统详情与权限设置页 Intent（全品牌通用）
     */
    fun createAppDetailsSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * 全唤醒点统一自愈入口：每当日常闹钟、系统任务或广播唤醒进程时，自动重绑通知监听、注册收件箱观察并恢复前台守护服务
     */
    fun ensureBackgroundWatchersAlive(context: Context) {
        val appContext = context.applicationContext
        if (!ReminderRuntime.isEnabled(appContext)) return
        runCatching { SpotCheckNotificationListenerService.ensureReboundIfPermitted(appContext) }
        runCatching { SmsInboxObserver.ensureRegistered(appContext) }
        if (ReminderRuntime.isBackgroundEnhancementEnabled(appContext)) {
            runCatching {
                val keepAlive = Intent(appContext, KeepAliveService::class.java).apply {
                    action = KeepAliveService.ACTION_START
                }
                appContext.startForegroundService(keepAlive)
            }
        }
    }

    /**
     * 当后台非豁免上下文（如 ContentObserver / 后台回调）直接调用 startForegroundService 被 Android 14/15 拒绝时，
     * 立即通过拥有 100% 系统豁免权的 AlarmManager.setAlarmClock 在 450ms 后拉起 SpotCheckAlarmReceiver 强制响铃弹窗！
     */
    fun scheduleImmediateAlarmClockTrampoline(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        scheduleBroadcastAlarm(
            context = context.applicationContext,
            requestCode = REQ_IMMEDIATE_TRAMPOLINE,
            triggerAtMillis = System.currentTimeMillis() + 450L,
            taskId = taskId,
            kind = SpotCheckAlarmReceiver.KIND_TRAMPOLINE
        )
    }

    /**
     * 跳转系统电池/自启动/后台弹出权限管理页（按通用厂商管理页尝试，不可达时自动回退标准应用详情页）
     */
    fun openBackgroundPopupAndAutostartSettings(context: Context) {
        val pkg = context.packageName
        val candidates = listOf(
            // vivo / iQOO i管家应用权限管理
            Intent().apply {
                component = ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity")
                putExtra("packagename", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent().apply {
                component = ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // OPPO / ColorOS / Realme
            Intent().apply {
                component = ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // 小米澎湃 / MIUI
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                putExtra("extra_pkgname", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // 荣耀 / 华为
            Intent().apply {
                component = ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent().apply {
                component = ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            // 全品牌标准兜底：系统应用详情页
            createAppDetailsSettingsIntent(context)
        )
        for (intent in candidates) {
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
    }

    /**
     * 通用识别系统默认短信/信息/5G消息组件（动态读取系统默认短信包 + 通用命名特征，不写死单一手机品牌）
     */
    fun isKnownSmsPackage(context: Context, pkg: String): Boolean {
        if (pkg.isBlank() || pkg == context.packageName) return false
        val defaultSms = runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()
        if (!defaultSms.isNullOrBlank() && pkg == defaultSms) return true
        val lower = pkg.lowercase()
        return lower.contains(".mms") ||
            lower.endsWith("mms") ||
            lower.contains("message") ||
            lower.contains("messaging") ||
            lower.contains("sms") ||
            lower.contains(".rcs")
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
        nowMillis: Long = System.currentTimeMillis(),
        isFreshArrival: Boolean = false,
        inboxSmsId: Long? = null
    ): SpotCheckTask? = ingestMutex.withLock {
        val appContext = context.applicationContext
        if (!ReminderRuntime.isEnabled(appContext)) return@withLock null

        val settingsRepo = SettingsRepository(appContext)
        val rawCfg = settingsRepo.getSpotCheckConfigOnce()
        val effectiveCfg = if (isSimulatedTest) rawCfg.copy(enabled = true) else rawCfg
        if (!effectiveCfg.enabled) return@withLock null

        if (!isSimulatedTest && inboxSmsId != null) {
            val handledIds = getHandledInboxSmsIds(appContext)
            if (inboxSmsId in handledIds) {
                return@withLock getActiveTaskOnce(appContext)
            }
        }

        val parsed = SpotCheckSmsParser.parse(
            sender = sender,
            rawText = rawBody,
            config = effectiveCfg,
            receivedAtMillis = nowMillis,
            isFreshArrival = isFreshArrival
        ) ?: return@withLock null

        // 过滤通知栏重连回放的已过期历史短信（截止时间已过去超过 2 分钟）
        if (!isSimulatedTest && parsed.deadlineMillis < nowMillis - 2 * 60_000L) {
            if (inboxSmsId != null) markInboxSmsIdHandled(appContext, inboxSmsId)
            return@withLock null
        }

        val currentActive = getActiveTaskOnce(appContext)

        if (!isSimulatedTest) {
            // 1. 内存 90 秒多通道并发去重（同一条新短信同时命中通知栏+广播+收件箱时只建 1 单）
            pruneRecentFingerprints(nowMillis)
            val prevSeenAt = recentFingerprints[parsed.fingerprint]
            if (prevSeenAt != null && (nowMillis - prevSeenAt) <= DEDUP_WINDOW_MS) {
                if (inboxSmsId != null) markInboxSmsIdHandled(appContext, inboxSmsId)
                println("[SpotCheckManager] 多通道 90s 指纹去重命中，跳过重复触发: ${parsed.fingerprint}")
                return@withLock currentActive
            }

            // 2. 与当前仍未确认且未超时的活跃待办比对去重（若当前卡片已超时，收到新短信允许直接覆盖刷新！）
            if (currentActive != null && !currentActive.isSimulatedTest && currentActive.deadlineMillis > nowMillis) {
                val sameDeadline = abs(currentActive.deadlineMillis - parsed.deadlineMillis) <= 90_000L
                val sameTextRecent = (
                    SpotCheckSmsParser.buildNormalizedText(currentActive.rawBody) ==
                        SpotCheckSmsParser.buildNormalizedText(parsed.rawBody)
                    ) && (nowMillis - currentActive.receivedAtMillis) <= DEDUP_WINDOW_MS
                if (currentActive.fingerprint == parsed.fingerprint || sameDeadline || sameTextRecent) {
                    recentFingerprints[parsed.fingerprint] = nowMillis
                    if (inboxSmsId != null) markInboxSmsIdHandled(appContext, inboxSmsId)
                    println("[SpotCheckManager] 当前已有相同未超时期限任务在倒计时中，跳过重复建单")
                    return@withLock currentActive
                }
            }

            // 3. 仅对非实时历史回放（!isFreshArrival）检查近 6 小时已完成历史，防止重启回放旧通知；
            //    对于刚刚新收到的实时短信（isFreshArrival == true 或全新 inboxSmsId），即使正文与几分钟前测试过的完全一致也正常触发！
            if (!isFreshArrival && inboxSmsId == null) {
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
            }

            recentFingerprints[parsed.fingerprint] = nowMillis
            if (inboxSmsId != null) markInboxSmsIdHandled(appContext, inboxSmsId)
        }

        // 旧版 v1.16~v1.18 默认追呼间隔为 10 分钟；对未过期的限时提醒统一升级为更紧凑的 5 分钟默认节拍
        val nextDue = SpotCheckSmsParser.computeNextChaseTriggerMillis(
            receivedAtMillis = nowMillis,
            lastRemindedAtMillis = nowMillis,
            deadlineMillis = parsed.deadlineMillis,
            chaseIntervalMinutes = effectiveCfg.chaseIntervalMinutes
        ) ?: 0L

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
            nextFollowUpAtMillis = nextDue,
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
        recentFingerprints.clear()
        saveActiveTaskAndHistory(appContext, completedTask, "$timeTag 已确认完成限时打卡")
        cancelAllSpotCheckAlarms(appContext)
        SignPlatformLaunchTracker.clearSpotCheck()
        OverlayAlertService.hideInProcessWindow(appContext)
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
        recentFingerprints.clear()
        saveActiveTaskAndHistory(appContext, dismissedTask, note)
        cancelAllSpotCheckAlarms(appContext)
        SignPlatformLaunchTracker.clearSpotCheck()
        OverlayAlertService.hideInProcessWindow(appContext)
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
        // 40 秒防抖（TRAMPOLINE 为后台 FGS 豁免跳板补拉，不走 40 秒跳过，确保首次立刻响铃）
        if (alarmKind != SpotCheckAlarmReceiver.KIND_TRAMPOLINE &&
            refreshed.lastRemindedAtMillis > 0L &&
            (nowMillis - refreshed.lastRemindedAtMillis) < 40_000L
        ) {
            scheduleAlarmsForTask(appContext, refreshed, cfg, nowMillis)
            return@withLock
        }

        val nextDue = SpotCheckSmsParser.computeNextChaseTriggerMillis(
            receivedAtMillis = refreshed.receivedAtMillis,
            lastRemindedAtMillis = nowMillis,
            deadlineMillis = refreshed.deadlineMillis,
            chaseIntervalMinutes = cfg.chaseIntervalMinutes
        ) ?: 0L
        val updated = refreshed.copy(
            lastRemindedAtMillis = nowMillis,
            nextFollowUpAtMillis = nextDue
        )
        saveActiveTaskOnly(appContext, updated)
        DiagnosticsStore.init(appContext)
        val dlTag = SpotCheckSmsParser.formatDeadlineHm(updated.deadlineMillis, nowMillis)
        DiagnosticsStore.recordTempReminderFire("限时追呼[$alarmKind] 截止 $dlTag")
        scheduleAlarmsForTask(appContext, updated, cfg, nowMillis)
        triggerSpotCheckAlarm(appContext, updated, nowMillis)
    }

    /**
     * 供用户点击全屏提醒「我知道了 / 去打卡」、切回前台或开机重启后恢复追呼闹钟：
     * - 若锚定于 lastRemindedAtMillis 的下次追呼时刻已到（且当前未在响铃），立即补响！
     * - 否则严格按原定锚点恢复精确闹钟，绝不向后推迟重置计时。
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
        val dueAt = SpotCheckSmsParser.computeNextChaseTriggerMillis(
            receivedAtMillis = active.receivedAtMillis,
            lastRemindedAtMillis = active.lastRemindedAtMillis,
            deadlineMillis = active.deadlineMillis,
            chaseIntervalMinutes = cfg.chaseIntervalMinutes
        )
        if (dueAt != null && nowMillis >= dueAt && !AlarmService.isRinging) {
            onScheduledAlarmFired(appContext, active.id, SpotCheckAlarmReceiver.KIND_CHASE, nowMillis)
        } else {
            if (dueAt != null && active.nextFollowUpAtMillis != dueAt) {
                saveActiveTaskOnly(appContext, active.copy(nextFollowUpAtMillis = dueAt))
            }
            scheduleAlarmsForTask(appContext, active, cfg, nowMillis)
        }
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
        data class RawInboxRow(val id: Long, val sender: String, val body: String, val dateMillis: Long)
        val candidates = mutableListOf<RawInboxRow>()

        runCatching {
            appContext.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                "${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.DATE} >= ?",
                arrayOf(Telephony.Sms.MESSAGE_TYPE_INBOX.toString(), sinceMillis.toString()),
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                var inspected = 0
                while (cursor.moveToNext() && inspected < 15) {
                    inspected++
                    val rowId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    val sender = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val smsDate = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    if (body.isBlank()) continue
                    totalCount++
                    if (body.contains("【") || body.contains("[") || body.contains("通知")) {
                        bracketCount++
                    }
                    candidates += RawInboxRow(rowId, sender, body, smsDate)
                }
            }
        }.onFailure { e ->
            println("[SpotCheckManager] 查询 Telephony.Sms.CONTENT_URI 异常: ${e.message}")
        }

        if (ReminderRuntime.isEnabled(appContext)) {
            val beforeActiveId = getActiveTaskOnce(appContext)?.id
            for (row in candidates) {
                val isFreshRow = row.dateMillis > 0L && (nowMillis - row.dateMillis) in -120_000L..180_000L
                val res = ingestCandidateMessage(
                    context = appContext,
                    sender = row.sender,
                    rawBody = row.body,
                    sourceChannel = sourceChannel,
                    isSimulatedTest = false,
                    nowMillis = nowMillis,
                    isFreshArrival = isFreshRow,
                    inboxSmsId = row.id.takeIf { it > 0L }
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
     * 常驻服务(30秒) / JobScheduler / WorkManager 后台巡检兜底：先扫描收件箱，再检查活跃待办是否已到追呼时刻
     */
    suspend fun checkActiveTaskInBackground(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val appContext = context.applicationContext
        runCatching { scanRecentInboxSms(appContext, "后台收件箱巡检", nowMillis) }
        val active = getActiveTaskOnce(appContext) ?: return
        if (nowMillis > active.deadlineMillis + 2 * 60_000L) {
            cancelAllSpotCheckAlarms(appContext)
            return
        }
        val cfg = SettingsRepository(appContext).getSpotCheckConfigOnce()
        val dueAt = SpotCheckSmsParser.computeNextChaseTriggerMillis(
            receivedAtMillis = active.receivedAtMillis,
            lastRemindedAtMillis = active.lastRemindedAtMillis,
            deadlineMillis = active.deadlineMillis,
            chaseIntervalMinutes = cfg.chaseIntervalMinutes
        )
        val fallbackIntervalMs = cfg.sanitized().chaseIntervalMinutes * 60_000L
        val isDue = (dueAt != null && nowMillis >= dueAt) ||
            (nowMillis < active.deadlineMillis && nowMillis - active.lastRemindedAtMillis >= fallbackIntervalMs)
        if (isDue && !AlarmService.isRinging) {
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
            REQ_GUARDIAN_15M,
            REQ_IMMEDIATE_TRAMPOLINE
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

        // 1. 仅注册最近一次追呼/冲刺的单一 setAlarmClock 精确闹钟（锚定于 lastRemindedAtMillis，避免多闹钟并发被国产系统限流及刷新漂移）
        val nextChaseAt = SpotCheckSmsParser.computeNextChaseTriggerMillis(
            receivedAtMillis = task.receivedAtMillis,
            lastRemindedAtMillis = task.lastRemindedAtMillis,
            deadlineMillis = task.deadlineMillis,
            chaseIntervalMinutes = config.chaseIntervalMinutes
        )
        if (nextChaseAt != null) {
            val safeTriggerAt = maxOf(nextChaseAt, nowMillis + 3_000L)
            scheduleBroadcastAlarm(
                context = context,
                requestCode = REQ_CHASE_NEXT,
                triggerAtMillis = safeTriggerAt,
                taskId = task.id,
                kind = SpotCheckAlarmReceiver.KIND_CHASE
            )
        }

        // 2. 截止前 15 分钟家属 Server酱 兜底预警（模拟测试不发真实微信以免惊动家属）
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

    private suspend fun getHandledInboxSmsIds(context: Context): Set<Long> {
        val raw = context.spotCheckDataStore.data.first()[HANDLED_INBOX_IDS_KEY].orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.split(",").mapNotNull { it.trim().toLongOrNull() }.toSet()
    }

    private suspend fun markInboxSmsIdHandled(context: Context, smsId: Long) {
        context.spotCheckDataStore.edit { prefs ->
            val oldList = prefs[HANDLED_INBOX_IDS_KEY]
                .orEmpty()
                .split(",")
                .mapNotNull { it.trim().toLongOrNull() }
            val merged = (listOf(smsId) + oldList.filterNot { it == smsId }).take(60)
            prefs[HANDLED_INBOX_IDS_KEY] = merged.joinToString(",")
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
