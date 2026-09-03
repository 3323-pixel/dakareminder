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
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import com.dakareminder.app.R
import com.dakareminder.app.ui.AlarmActivity
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ReminderStateRepository

class AlarmService : Service() {

    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var isAlarmRunning = false
    private val handler = Handler(Looper.getMainLooper())
    private var vibrationRunnable: Runnable? = null
    private var lastAlertNotificationId: Int = 0
    private var popupCheckRunnable: Runnable? = null
    private var currentTitle: String = "打卡提醒"
    private var currentMessage: String = "请及时完成今日打卡"
    private var currentReminderId: String = ""
    private var currentCanSnooze: Boolean = false
    private var currentPeriodIndex: Int = -1
    private val popupCheckDelayMs = 8000L

    companion object {
        private const val CHANNEL_ID = "alarm_channel_v2"
        private const val NOTIFICATION_ID = 3001
        const val ACTION_START = "com.example.daka.START_ALARM"
        const val ACTION_STOP = "com.example.daka.STOP_ALARM"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_REMINDER_ID = "extra_reminder_id"
        const val EXTRA_CAN_SNOOZE = "extra_can_snooze"
        const val EXTRA_PERIOD_INDEX = "extra_period_index"

        fun startAlarm(
            context: Context,
            title: String = "打卡提醒",
            message: String = "请及时完成今日打卡",
            reminderId: String = "",
            canSnooze: Boolean = false,
            periodIndex: Int = -1
        ) {
            val intent = Intent(context, AlarmService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_MESSAGE, message)
                putExtra(EXTRA_REMINDER_ID, reminderId)
                putExtra(EXTRA_CAN_SNOOZE, canSnooze)
                putExtra(EXTRA_PERIOD_INDEX, periodIndex)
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

                // 后台前台服务被系统拒绝时，至少保留可见、可点击的提醒。
                runCatching {
                    NotificationHelper(context).showNotification(title, message)
                }.onFailure { fallbackError ->
                    println("[AlarmService] 普通通知兜底失败: ${fallbackError.message}")
                }
            }
        }

        fun stopAlarm(context: Context) {
            val intent = Intent(context, AlarmService::class.java).apply {
                action = ACTION_STOP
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
                currentTitle = intent.getStringExtra(EXTRA_TITLE) ?: "打卡提醒"
                currentMessage = intent.getStringExtra(EXTRA_MESSAGE) ?: "请及时完成今日打卡"
                currentReminderId = intent.getStringExtra(EXTRA_REMINDER_ID) ?: ""
                currentCanSnooze = intent.getBooleanExtra(EXTRA_CAN_SNOOZE, false)
                currentPeriodIndex = intent.getIntExtra(EXTRA_PERIOD_INDEX, -1)
                startAlarm()
            }
            ACTION_STOP -> {
                stopAlarm(recordUserStop = true)
            }
        }
        return START_NOT_STICKY
    }

    private fun startAlarm() {
        if (isAlarmRunning) {
            println("[AlarmService] 闹钟已在运行，重新触发提醒")
        }

        println("[AlarmService] 启动闹钟")
        isAlarmRunning = true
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

        // 播放音乐
        startMusic()

        // 开始柔和震动（每3秒轻震动一次）
        startGentleVibration()

        // 5秒后检查是否真正弹出全屏页面
        popupCheckRunnable?.let { handler.removeCallbacks(it) }
        popupCheckRunnable = Runnable {
            val snapshot = DiagnosticsStore.getSnapshot()
            val lastActivityTime = snapshot.alarmActivityTime
            if (lastActivityTime != "无") {
                DiagnosticsStore.recordPopupResult("弹窗成功")
            } else {
                DiagnosticsStore.recordPopupResult("弹窗失败，触发悬浮窗兜底")
                OverlayAlertService.show(this@AlarmService)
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

    private fun stopAlarm(recordUserStop: Boolean = false) {
        if (!isAlarmRunning) {
            if (recordUserStop) {
                CoroutineScope(Dispatchers.IO).launch {
                    val active = ReminderStateRepository.getActiveSession(this@AlarmService)
                    if (active?.type == "PERIOD") {
                        ReminderStateRepository.markPeriodDismissed(this@AlarmService, active.periodKey)
                    } else {
                        ReminderStateRepository.clearActiveSession(this@AlarmService)
                    }
                }
            }
            return
        }

        println("[AlarmService] 停止闹钟")
        isAlarmRunning = false
        DiagnosticsStore.recordAlarmServiceStop()
        if (recordUserStop) {
            CoroutineScope(Dispatchers.IO).launch {
                val active = ReminderStateRepository.getActiveSession(this@AlarmService)
                if (active?.type == "PERIOD") {
                    ReminderStateRepository.markPeriodDismissed(this@AlarmService, active.periodKey)
                } else {
                    ReminderStateRepository.clearActiveSession(this@AlarmService)
                }
            }
        }

        // 停止音乐
        try {
            mediaPlayer?.let {
                if (it.isPlaying) {
                    it.stop()
                }
                it.reset()
                it.release()
            }
            mediaPlayer = null
            println("[AlarmService] 音乐已停止")
        } catch (e: Exception) {
            println("[AlarmService] 停止音乐异常: ${e.message}")
        }

        // 停止震动
        vibrationRunnable?.let {
            handler.removeCallbacks(it)
        }
        vibrator?.cancel()
        println("[AlarmService] 震动已停止")

        // 停止前台服务
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } catch (e: Exception) {
            println("[AlarmService] 停止服务异常: ${e.message}")
        }
    }

    private fun openAlarmActivity() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            println("[AlarmService] isInteractive=${powerManager.isInteractive}")
            val intent = Intent(this, AlarmActivity::class.java).apply {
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
            }
            startActivity(intent)
            println("[AlarmService] 已打开提醒页面")
        } catch (e: Exception) {
            println("[AlarmService] 打开提醒页面失败: ${e.message}")
            e.printStackTrace()
        }
    }

    private fun startMusic() {
        try {
            // 若已在播放，先停止并释放
            mediaPlayer?.let {
                if (it.isPlaying) {
                    it.stop()
                }
                it.reset()
                it.release()
            }
            mediaPlayer = null

            val customUri = runBlocking(Dispatchers.IO) {
                SettingsRepository(this@AlarmService).alarmSoundUri.first()
            }
            if (customUri.isNotBlank()) {
                try {
                    startUriMusic(Uri.parse(customUri))
                    return
                } catch (e: Exception) {
                    println("[AlarmService] 自定义铃声播放失败，回退默认铃声: ${e.message}")
                    mediaPlayer?.release()
                    mediaPlayer = null
                }
            }

            startDefaultMusic()
        } catch (e: Exception) {
            println("[AlarmService] 播放 MP3 失败: ${e.message}")
            mediaPlayer?.release()
            mediaPlayer = null
        }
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

    private fun createAlarmNotification(): Notification {
        // 全屏Activity Intent
        val fullScreenIntent = Intent(this, AlarmActivity::class.java).apply {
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
        }

        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            0,
            fullScreenIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // 停止按钮 Intent
        val stopIntent = Intent(this, AlarmService::class.java).apply {
            action = ACTION_STOP
        }

        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(currentTitle)
            .setContentText(currentMessage)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .setAutoCancel(false)
            .setSound(null)  // 禁用通知声音
            .setVibrate(longArrayOf(0))  // 禁用通知震动
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "停止",
                stopPendingIntent
            )
            .setFullScreenIntent(fullScreenPendingIntent, true)

        return builder.build()
    }

    private fun postFullScreenAlert() {
        val fullScreenIntent = Intent(this, AlarmActivity::class.java).apply {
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
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            1,
            fullScreenIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notificationManager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 34) {
            if (notificationManager.canUseFullScreenIntent()) {
                DiagnosticsStore.recordFullScreenPermission("已授权(提醒时检查)")
            } else {
                DiagnosticsStore.recordFullScreenPermission("未授权(提醒时检查)")
                DiagnosticsStore.recordPopupResult("全屏通知权限未授权，触发悬浮窗兜底")
                OverlayAlertService.show(this)
            }
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(currentTitle)
            .setContentText(currentMessage)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setFullScreenIntent(fullScreenPendingIntent, true)

        lastAlertNotificationId = (System.currentTimeMillis() % 100000).toInt()
        notificationManager.notify(lastAlertNotificationId, builder.build())
        println("[AlarmService] 已发送全屏提醒通知 id=$lastAlertNotificationId")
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
    }

    override fun onBind(intent: Intent?) = null
}
