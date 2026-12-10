package com.dakareminder.app.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.*
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.dakareminder.app.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.dakareminder.app.R
import com.dakareminder.app.ui.AlarmActivity
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ForcedAlarmPolicy
import com.dakareminder.app.util.ReminderRuntime
import com.dakareminder.app.util.ExactAlarmScheduler
import com.dakareminder.app.util.ReminderStateRepository
import com.dakareminder.app.data.ManualSignManager

class AlarmService : Service() {

    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var isAlarmRunning = false
    private val handler = Handler(Looper.getMainLooper())
    private var vibrationRunnable: Runnable? = null
    private var lastAlertNotificationId: Int = 0
    private var popupCheckRunnable: Runnable? = null
    private var timeoutRunnable: Runnable? = null
    private var currentTitle: String = "打卡提醒"
    private var currentMessage: String = "请及时完成今日打卡"
    private var currentReminderId: String = ""
    private var currentCanSnooze: Boolean = false
    private var currentPeriodIndex: Int = -1
    private var currentSpotCheckId: String = ""
    private val popupCheckDelayMs = 950L
    private var musicScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var musicLoadJob: Job? = null

    companion object {
        const val CHANNEL_ID = "alarm_channel_v2"
        private const val NOTIFICATION_ID = 3001
        private const val ALERT_NOTIFICATION_ID = 3002
        const val ACTION_START = "com.example.daka.START_ALARM"
        const val ACTION_STOP = "com.example.daka.STOP_ALARM"
        const val EXTRA_RECORD_DISMISS = "extra_record_dismiss"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_REMINDER_ID = "extra_reminder_id"
        const val EXTRA_CAN_SNOOZE = "extra_can_snooze"
        const val EXTRA_PERIOD_INDEX = "extra_period_index"
        const val EXTRA_SPOT_CHECK_ID = "extra_spot_check_id"

        @Volatile
        var isRinging: Boolean = false
            private set
        @Volatile private var ringingTitle: String = "打卡提醒"
        @Volatile private var ringingMessage: String = "请及时完成今日打卡"
        @Volatile private var ringingReminderId: String = ""
        @Volatile private var ringingCanSnooze: Boolean = false
        @Volatile private var ringingPeriodIndex: Int = -1
        @Volatile private var ringingSpotCheckId: String = ""

        fun isRingingForSpotCheck(taskId: String): Boolean =
            isRinging && taskId.isNotBlank() && ringingSpotCheckId == taskId

        fun ringingAlarmIntent(context: Context): Intent {
            return Intent(context, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                putExtra(EXTRA_TITLE, ringingTitle)
                putExtra(EXTRA_MESSAGE, ringingMessage)
                putExtra(EXTRA_REMINDER_ID, ringingReminderId)
                putExtra(EXTRA_CAN_SNOOZE, ringingCanSnooze)
                putExtra(EXTRA_PERIOD_INDEX, ringingPeriodIndex)
                putExtra(EXTRA_SPOT_CHECK_ID, ringingSpotCheckId)
            }
        }

        fun startAlarm(
            context: Context,
            title: String = "打卡提醒",
            message: String = "请及时完成今日打卡",
            reminderId: String = "",
            canSnooze: Boolean = false,
            periodIndex: Int = -1,
            spotCheckId: String = ""
        ) {
            if (!ReminderRuntime.isEnabled(context)) return
            val intent = Intent(context, AlarmService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_MESSAGE, message)
                putExtra(EXTRA_REMINDER_ID, reminderId)
                putExtra(EXTRA_CAN_SNOOZE, canSnooze)
                putExtra(EXTRA_PERIOD_INDEX, periodIndex)
                putExtra(EXTRA_SPOT_CHECK_ID, spotCheckId)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: RuntimeException) {
                DiagnosticsStore.init(context)
                val reason = "强提醒服务启动失败：${e.javaClass.simpleName}: ${e.message}"
                DiagnosticsStore.recordAlarmDecision(reason)
                println("[AlarmService] $reason")

                // 1. 若为短信限时提醒，立即走拥有 100% 系统 FGS 豁免权的 setAlarmClock 0.45 秒跳板强制拉起响铃服务！
                if (spotCheckId.isNotBlank()) {
                    runCatching {
                        com.dakareminder.app.data.SpotCheckManager.scheduleImmediateAlarmClockTrampoline(context, spotCheckId)
                    }
                }
                // 2. 同时直接挂载进程内悬浮弹窗与高优通知双兜底
                runCatching {
                    OverlayAlertService.showInProcessWindow(
                        context = context,
                        title = title,
                        message = message,
                        reminderId = reminderId,
                        canSnooze = canSnooze,
                        periodIndex = periodIndex,
                        spotCheckId = spotCheckId
                    )
                }
                runCatching {
                    NotificationHelper(context).showForcedAlarmFallback(
                        title = title,
                        message = message,
                        reminderId = reminderId,
                        canSnooze = canSnooze,
                        periodIndex = periodIndex,
                        spotCheckId = spotCheckId
                    )
                }.onFailure { fallbackError ->
                    println("[AlarmService] 普通通知兜底失败: ${fallbackError.message}")
                }
            }
        }

        fun stopAlarm(context: Context, recordDismiss: Boolean = false) {
            val intent = Intent(context, AlarmService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_RECORD_DISMISS, recordDismiss)
            }
            context.startService(intent)
        }

        /**
         * 检查是否有悬浮窗权限
         */
        fun canDrawOverlays(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Settings.canDrawOverlays(context)
            } else {
                true
            }
        }

        /**
         * 获取悬浮窗权限设置 Intent
         */
        fun getOverlayPermissionIntent(context: Context): Intent {
            return Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:${context.packageName}")
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        println("[AlarmService] Service 创建")
        DiagnosticsStore.init(this)
        createNotificationChannel()
        vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        println("[AlarmService] 收到命令: ${intent?.action}, time=${java.time.LocalDateTime.now()}")
        when (intent?.action) {
            ACTION_START -> {
                if (!ReminderRuntime.isEnabled(this)) {
                    stopAlarm()
                    return START_NOT_STICKY
                }
                currentTitle = intent.getStringExtra(EXTRA_TITLE) ?: "打卡提醒"
                currentMessage = intent.getStringExtra(EXTRA_MESSAGE) ?: "请及时完成今日打卡"
                currentReminderId = intent.getStringExtra(EXTRA_REMINDER_ID) ?: ""
                currentCanSnooze = intent.getBooleanExtra(EXTRA_CAN_SNOOZE, false)
                currentPeriodIndex = intent.getIntExtra(EXTRA_PERIOD_INDEX, -1)
                currentSpotCheckId = intent.getStringExtra(EXTRA_SPOT_CHECK_ID) ?: ""
                startAlarm()
            }
            ACTION_STOP -> {
                stopAlarm(recordDismiss = intent.getBooleanExtra(EXTRA_RECORD_DISMISS, false))
            }
            else -> {
                if (intent == null) {
                    stopSelf()
                }
            }
        }
        return START_REDELIVER_INTENT
    }

    private fun startAlarm() {
        if (isAlarmRunning) {
            println("[AlarmService] 闹钟已在运行，重新触发提醒")
        }

        println("[AlarmService] 启动闹钟")
        isAlarmRunning = true
        isRinging = true
        ringingTitle = currentTitle
        ringingMessage = currentMessage
        ringingReminderId = currentReminderId
        ringingCanSnooze = currentCanSnooze
        ringingPeriodIndex = currentPeriodIndex
        ringingSpotCheckId = currentSpotCheckId
        DiagnosticsStore.recordAlarmServiceStart()
        DiagnosticsStore.recordAlarmStartTime()
        println("[AlarmService] SDK=${Build.VERSION.SDK_INT}")

        // 启动前台通知
        val notification = createAlarmNotification()
        startForegroundCompat(notification)

        // 通过全屏通知强制弹窗
        postFullScreenAlert()

        // 尝试直接打开全屏提醒页面（部分系统会限制后台拉起）
        openAlarmActivity()

        // 每轮最多响两分钟；每次新追呼触发均重置完整的 2 分钟响铃窗口。
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        timeoutRunnable = Runnable {
            DiagnosticsStore.recordAlarmDecision("本轮响铃达到两分钟，自动停止")
            stopAlarm(recordDismiss = true)
        }.also { handler.postDelayed(it, ForcedAlarmPolicy.MAX_RING_DURATION_MS) }

        // 播放音乐
        startMusic()

        // 开始柔和震动（每3秒轻震动一次）
        startGentleVibration()

        // 全屏页未拉起时，用悬浮窗兜底。闹钟已停则不再弹出。
        popupCheckRunnable?.let { handler.removeCallbacks(it) }
        popupCheckRunnable = Runnable {
            if (!isAlarmRunning) {
                return@Runnable
            }
            val shown = AlarmActivity.isInForeground || ForcedAlarmPolicy.activityShownThisSession(
                DiagnosticsStore.getSnapshot().alarmActivityTime
            )
            if (ForcedAlarmPolicy.shouldShowOverlayFallback(isAlarmRunning, shown)) {
                DiagnosticsStore.recordPopupResult("后台全屏页被系统拦截，触发居中悬浮窗强弹窗兜底")
                runCatching {
                    OverlayAlertService.showInProcessWindow(
                        this@AlarmService,
                        currentTitle,
                        currentMessage,
                        currentReminderId,
                        currentCanSnooze,
                        currentPeriodIndex,
                        currentSpotCheckId
                    )
                }.onFailure { e ->
                    println("[AlarmService] 悬浮窗兜底启动失败: ${e.message}")
                }
            } else {
                DiagnosticsStore.recordPopupResult("弹窗成功")
            }
        }
        handler.postDelayed(popupCheckRunnable!!, popupCheckDelayMs)
    }

    /**
     * 按系统版本启动前台服务。
     *
     * FOREGROUND_SERVICE_TYPE_SPECIAL_USE 与 Manifest 里的 foregroundServiceType="specialUse"
     * 都是 API 34 才引入的。在 API 29-33 上该类型值无法被系统识别，
     * 传给 startForeground 会抛 IllegalArgumentException，导致提醒服务起不来，
     * 因此低版本必须走不带 type 的重载（以无类型前台服务运行，功能不受影响）。
     */
    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopAlarm(recordDismiss: Boolean = false) {
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        timeoutRunnable = null
        if (recordDismiss && isAlarmRunning) {
            val periodIndex = currentPeriodIndex
            val spotId = currentSpotCheckId
            val periodKey = periodIndex.takeIf { it >= 0 }?.let(ReminderStateRepository::periodKey)
            val appContext = applicationContext
            // 服务销毁不能取消关闭记录和补提醒调度。任务结束后作用域自行释放。
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    if (spotId.isNotBlank()) {
                        com.dakareminder.app.data.SpotCheckManager.rescheduleActiveTaskIfNeeded(appContext)
                    } else {
                        ReminderStateRepository.markPeriodDismissed(appContext, periodKey)
                        if (ReminderRuntime.isEnabled(appContext) && periodIndex >= 0 &&
                            !ManualSignManager(appContext).isPeriodCompleted(periodIndex)) {
                            ExactAlarmScheduler.scheduleNextFollowUpAlarm(appContext, periodIndex)
                        }
                    }
                }.onFailure {
                    DiagnosticsStore.recordAlarmDecision("停止后恢复提醒失败: ${it.message}")
                }
            }
        }
        ringingSpotCheckId = ""
        popupCheckRunnable?.let { handler.removeCallbacks(it) }
        popupCheckRunnable = null
        vibrationRunnable?.let { handler.removeCallbacks(it) }
        vibrationRunnable = null
        musicLoadJob?.cancel()
        musicLoadJob = null
        isRinging = false

        runCatching { OverlayAlertService.hide(this) }
        cancelAlertNotification()

        if (!isAlarmRunning) {
            try {
                stopSelf()
            } catch (e: Exception) {
                println("[AlarmService] 停止空闲服务异常: ${e.message}")
            }
            return
        }

        println("[AlarmService] 停止闹钟")
        isAlarmRunning = false
        DiagnosticsStore.recordAlarmServiceStop()

        releasePlayer()
        println("[AlarmService] 音乐已停止")

        vibrator?.cancel()
        println("[AlarmService] 震动已停止")

        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } catch (e: Exception) {
            println("[AlarmService] 停止服务异常: ${e.message}")
        }
    }

    private fun cancelAlertNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java).cancel(ALERT_NOTIFICATION_ID)
        }
        lastAlertNotificationId = 0
    }

    private fun openAlarmActivity() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            println("[AlarmService] isInteractive=${powerManager.isInteractive}")
            startActivity(alarmActivityIntent())
            println("[AlarmService] 已打开提醒页面")
        } catch (e: Exception) {
            println("[AlarmService] 打开提醒页面失败: ${e.message}")
            e.printStackTrace()
        }
    }

    private fun alarmActivityIntent(): Intent {
        return Intent(this, AlarmActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            putExtra(EXTRA_TITLE, currentTitle)
            putExtra(EXTRA_MESSAGE, currentMessage)
            putExtra(EXTRA_REMINDER_ID, currentReminderId)
            putExtra(EXTRA_CAN_SNOOZE, currentCanSnooze)
            putExtra(EXTRA_PERIOD_INDEX, currentPeriodIndex)
            putExtra(EXTRA_SPOT_CHECK_ID, currentSpotCheckId)
        }
    }

    private fun alarmActivityPendingIntent(requestCode: Int): PendingIntent {
        return PendingIntent.getActivity(
            this,
            requestCode,
            alarmActivityIntent(),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun startMusic() {
        releasePlayer()
        musicLoadJob?.cancel()
        musicLoadJob = musicScope.launch {
            val customUri = runCatching {
                withContext(Dispatchers.IO) {
                    SettingsRepository(this@AlarmService).alarmSoundUri.first()
                }
            }.getOrDefault("")
            if (!isActive || !isAlarmRunning) return@launch
            try {
                if (customUri.isNotBlank()) {
                    try {
                        startUriMusic(Uri.parse(customUri))
                        return@launch
                    } catch (e: Exception) {
                        println("[AlarmService] 自定义铃声播放失败，回退默认铃声: ${e.message}")
                        releasePlayer()
                    }
                }
                startDefaultMusic()
            } catch (e: Exception) {
                println("[AlarmService] 播放 MP3 失败: ${e.message}")
                releasePlayer()
            }
        }
    }

    private fun releasePlayer() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) {
                    it.stop()
                }
                it.reset()
                it.release()
            }
        } catch (e: Exception) {
            println("[AlarmService] 释放播放器异常: ${e.message}")
        }
        mediaPlayer = null
    }

    private fun startUriMusic(uri: Uri) {
        mediaPlayer = MediaPlayer().apply {
            setDataSource(this@AlarmService, uri)
            configureAlarmPlayer("自定义铃声")
        }
    }

    private fun startDefaultMusic() {
        val afd = assets.openFd("alarm.mp3")
        mediaPlayer = MediaPlayer().apply {
            afd.use {
                setDataSource(it.fileDescriptor, it.startOffset, it.declaredLength)
            }
            configureAlarmPlayer("默认 MP3 铃声")
        }
    }

    private fun MediaPlayer.configureAlarmPlayer(label: String) {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .setUsage(AudioAttributes.USAGE_ALARM)
                .build()
        )
        isLooping = true
        setVolume(0.5f, 0.5f)
        setOnPreparedListener {
            it.start()
            println("[AlarmService] 开始播放$label")
        }
        setOnErrorListener { mp, what, extra ->
            println("[AlarmService] $label 播放错误: what=$what, extra=$extra")
            mp.release()
            mediaPlayer = null
            if (label != "默认 MP3 铃声") {
                try {
                    startDefaultMusic()
                } catch (e: Exception) {
                    println("[AlarmService] 默认铃声回退失败: ${e.message}")
                }
            }
            true
        }
        prepareAsync()
    }

    private fun startGentleVibration() {
        vibrationRunnable?.let { handler.removeCallbacks(it) }
        vibrationRunnable = object : Runnable {
            override fun run() {
                if (isAlarmRunning) {
                    // 柔和震动：每3秒轻震动一次
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator?.vibrate(
                            VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE)
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator?.vibrate(longArrayOf(0, 200), -1)
                    }
                    handler.postDelayed(this, 3000)
                }
            }
        }
        handler.post(vibrationRunnable!!)
        println("[AlarmService] 开始柔和震动")
    }

    private fun buildLockScreenPublicNotification(
        alarmPendingIntent: PendingIntent,
        accentColor: Int
    ): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("打卡提醒")
            .setContentText("请及时完成打卡")
            .setColor(accentColor)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(alarmPendingIntent)
            .build()
    }

    private fun createAlarmNotification(): Notification {
        val alarmPendingIntent = alarmActivityPendingIntent(0)
        val accentColor = if (currentSpotCheckId.isNotBlank()) 0xFFD97706.toInt() else 0xFF2196F3.toInt()
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(currentTitle)
            .setContentText(currentMessage)
            .setColor(accentColor)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(buildLockScreenPublicNotification(alarmPendingIntent, accentColor))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .setAutoCancel(false)
            .setSound(null)
            .setVibrate(longArrayOf(0))
            .setContentIntent(alarmPendingIntent)
            .setFullScreenIntent(alarmPendingIntent, true)

        if (ForcedAlarmPolicy.allowNotificationStopAction()) {
            val stopIntent = Intent(this, AlarmService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_RECORD_DISMISS, true)
            }
            val stopPendingIntent = PendingIntent.getService(
                this,
                0,
                stopIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "停止",
                stopPendingIntent
            )
        }

        return builder.build()
    }

    private fun postFullScreenAlert() {
        val alarmPendingIntent = alarmActivityPendingIntent(1)
        val notificationManager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 34) {
            if (notificationManager.canUseFullScreenIntent()) {
                DiagnosticsStore.recordFullScreenPermission("已授权(提醒时检查)")
            } else {
                DiagnosticsStore.recordFullScreenPermission("未授权(提醒时检查)")
            }
        }

        val accentColor = if (currentSpotCheckId.isNotBlank()) 0xFFD97706.toInt() else 0xFF2196F3.toInt()
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(currentTitle)
            .setContentText(currentMessage)
            .setColor(accentColor)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(buildLockScreenPublicNotification(alarmPendingIntent, accentColor))
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentIntent(alarmPendingIntent)
            .setFullScreenIntent(alarmPendingIntent, true)

        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, AlarmService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_RECORD_DISMISS, true)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopPendingIntent)

        lastAlertNotificationId = ALERT_NOTIFICATION_ID
        notificationManager.notify(ALERT_NOTIFICATION_ID, builder.build())
        println("[AlarmService] 已发送全屏提醒通知 id=$ALERT_NOTIFICATION_ID")
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "打卡强提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "用于后台、锁屏和息屏状态下弹出打卡强提醒"
                // 禁用通知声音，只通过 MediaPlayer 播放
                setSound(null, null)
                enableVibration(true)
                enableLights(true)
                setShowBadge(true)
            }

            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        println("[AlarmService] Service 销毁")
        stopAlarm()
        musicScope.cancel()
    }

    override fun onBind(intent: Intent?) = null
}
