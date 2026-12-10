package com.dakareminder.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.dakareminder.app.R
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.SignPlatformLaunchTracker
import com.dakareminder.app.ui.AlarmActivity
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ReminderRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 悬浮窗强制弹窗控制器（支持进程内直接绘制与独立前台服务双模式）。
 * 当国产系统默认拦截后台 startActivity(AlarmActivity) 时，直接用已授权的 SYSTEM_ALERT_WINDOW 悬浮窗权限
 * 在屏幕中央弹出与全屏页一致的琥珀色/蓝色「打卡提醒」卡片（内置「去打卡」与「我知道了」按钮）。
 */
class OverlayAlertService : Service() {

    companion object {
        private const val CHANNEL_ID = "overlay_alert_channel"
        private const val NOTIFICATION_ID = 5001
        const val ACTION_SHOW = "com.example.daka.OVERLAY_SHOW"
        const val ACTION_HIDE = "com.example.daka.OVERLAY_HIDE"

        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile
        private var sharedOverlayView: View? = null

        /**
         * 进程内直接在主线程添加悬浮窗（无需二次调用 startForegroundService，彻底规避 Android 14/15 后台 FGS 限制）
         */
        fun showInProcessWindow(
            context: Context,
            title: String = "打卡提醒",
            message: String = "请及时完成今日打卡",
            reminderId: String = "",
            canSnooze: Boolean = false,
            periodIndex: Int = -1,
            spotCheckId: String = ""
        ): Boolean {
            val appCtx = context.applicationContext
            if (!ReminderRuntime.isEnabled(appCtx)) return false
            if (!AlarmService.canDrawOverlays(appCtx)) {
                DiagnosticsStore.init(appCtx)
                DiagnosticsStore.recordPopupResult("悬浮窗权限未授权，无法兜底")
                return false
            }
            mainHandler.post {
                removeSharedViewInternal(appCtx)
                val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
                val card = buildStyledOverlayCard(
                    appCtx = appCtx,
                    title = title,
                    message = message,
                    reminderId = reminderId,
                    canSnooze = canSnooze,
                    periodIndex = periodIndex,
                    spotCheckId = spotCheckId
                )
                val density = appCtx.resources.displayMetrics.density
                val margin = (20 * density).toInt()
                val params = WindowManager.LayoutParams(
                    minOf((340 * density).toInt(), appCtx.resources.displayMetrics.widthPixels - margin * 2),
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    } else {
                        @Suppress("DEPRECATION")
                        WindowManager.LayoutParams.TYPE_PHONE
                    },
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.CENTER
                }
                try {
                    wm.addView(card, params)
                    sharedOverlayView = card
                    DiagnosticsStore.init(appCtx)
                    DiagnosticsStore.recordPopupResult("居中悬浮弹窗兜底已显示")
                } catch (e: RuntimeException) {
                    DiagnosticsStore.init(appCtx)
                    DiagnosticsStore.recordPopupResult("悬浮窗添加失败: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            return true
        }

        fun hideInProcessWindow(context: Context) {
            val appCtx = context.applicationContext
            mainHandler.post {
                removeSharedViewInternal(appCtx)
            }
        }

        private fun removeSharedViewInternal(appCtx: Context) {
            val existing = sharedOverlayView ?: return
            sharedOverlayView = null
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            runCatching { wm?.removeView(existing) }
        }

        private fun buildStyledOverlayCard(
            appCtx: Context,
            title: String,
            message: String,
            reminderId: String,
            canSnooze: Boolean,
            periodIndex: Int,
            spotCheckId: String
        ): View {
            val density = appCtx.resources.displayMetrics.density
            val padH = (22 * density).toInt()
            val padV = (20 * density).toInt()
            val isSpotCheck = spotCheckId.isNotBlank()

            val cardBg = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (isSpotCheck) {
                    intArrayOf(Color.parseColor("#EA580C"), Color.parseColor("#9A3412"))
                } else {
                    intArrayOf(Color.parseColor("#1E88E5"), Color.parseColor("#6A1B9A"))
                }
            ).apply {
                cornerRadius = 22f * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#55FFFFFF"))
            }

            val primaryBtnBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(if (isSpotCheck) Color.WHITE else Color.parseColor("#4CAF50"))
            }

            val secondaryBtnBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(Color.parseColor("#38FFFFFF"))
            }

            return LinearLayout(appCtx).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg
                setPadding(padH, padV, padH, padV)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    elevation = 16f * density
                }

                addView(TextView(appCtx).apply {
                    text = "🔔  $title"
                    textSize = 22f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                })

                addView(TextView(appCtx).apply {
                    text = message
                    textSize = 15f
                    maxLines = 4
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#F5FFFFFF"))
                    setPadding(0, (10 * density).toInt(), 0, (18 * density).toInt())
                })

                addView(Button(appCtx).apply {
                    text = if (reminderId.isNotBlank() && !isSpotCheck) "完成本次" else "去打卡"
                    textSize = 17f
                    typeface = Typeface.DEFAULT_BOLD
                    isAllCaps = false
                    background = primaryBtnBg
                    setTextColor(if (isSpotCheck) Color.parseColor("#92400E") else Color.WHITE)
                    setOnClickListener {
                        handleGoSignFromOverlay(
                            appCtx = appCtx,
                            title = title,
                            message = message,
                            reminderId = reminderId,
                            canSnooze = canSnooze,
                            periodIndex = periodIndex,
                            spotCheckId = spotCheckId
                        )
                    }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (50 * density).toInt()
                ).apply {
                    bottomMargin = (10 * density).toInt()
                })

                addView(Button(appCtx).apply {
                    text = "我知道了"
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    isAllCaps = false
                    background = secondaryBtnBg
                    setTextColor(Color.WHITE)
                    setOnClickListener {
                        hideInProcessWindow(appCtx)
                        runCatching { AlarmService.stopAlarm(appCtx, recordDismiss = true) }
                    }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (46 * density).toInt()
                ))
            }
        }

        private fun handleGoSignFromOverlay(
            appCtx: Context,
            title: String,
            message: String,
            reminderId: String,
            canSnooze: Boolean,
            periodIndex: Int,
            spotCheckId: String
        ) {
            CoroutineScope(Dispatchers.Main.immediate).launch {
                try {
                    if (reminderId.isNotBlank() && spotCheckId.isBlank()) {
                        withContext(Dispatchers.IO) {
                            com.dakareminder.app.data.TemporaryReminderStore(appCtx).completeReminder(reminderId)
                        }
                        hideInProcessWindow(appCtx)
                        AlarmService.stopAlarm(appCtx, recordDismiss = false)
                        return@launch
                    }

                    val selectedTarget = withContext(Dispatchers.IO) {
                        SettingsRepository(appCtx).signAppPackage.first()
                    }
                    if (SettingsRepository.isManualOnly(selectedTarget)) {
                        if (spotCheckId.isNotBlank()) {
                            SignPlatformLaunchTracker.recordSpotCheck(spotCheckId, "官方平台")
                        } else {
                            SignPlatformLaunchTracker.record(periodIndex, "官方平台")
                        }
                        Toast.makeText(appCtx, "请自行打开打卡平台，完成后返回本应用确认", Toast.LENGTH_LONG).show()
                        hideInProcessWindow(appCtx)
                        AlarmService.stopAlarm(appCtx, recordDismiss = true)
                        return@launch
                    }
                    val launchIntent = SettingsRepository.createLaunchIntent(appCtx, selectedTarget)
                    if (launchIntent != null) {
                        val platformName = SettingsRepository.resolveShortPlatformName(appCtx, selectedTarget)
                        if (spotCheckId.isNotBlank()) {
                            SignPlatformLaunchTracker.recordSpotCheck(spotCheckId, platformName)
                        } else {
                            SignPlatformLaunchTracker.record(periodIndex, platformName)
                        }
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        appCtx.startActivity(launchIntent)
                        hideInProcessWindow(appCtx)
                        AlarmService.stopAlarm(appCtx, recordDismiss = true)
                    } else {
                        // 目标未安装则回退拉起全屏提醒页或主界面
                        openAlarmActivityFallback(appCtx, title, message, reminderId, canSnooze, periodIndex, spotCheckId)
                    }
                } catch (_: Exception) {
                    openAlarmActivityFallback(appCtx, title, message, reminderId, canSnooze, periodIndex, spotCheckId)
                }
            }
        }

        private fun openAlarmActivityFallback(
            appCtx: Context,
            title: String,
            message: String,
            reminderId: String,
            canSnooze: Boolean,
            periodIndex: Int,
            spotCheckId: String
        ) {
            runCatching {
                val intent = Intent(appCtx, AlarmActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    putExtra(AlarmService.EXTRA_TITLE, title)
                    putExtra(AlarmService.EXTRA_MESSAGE, message)
                    putExtra(AlarmService.EXTRA_REMINDER_ID, reminderId)
                    putExtra(AlarmService.EXTRA_CAN_SNOOZE, canSnooze)
                    putExtra(AlarmService.EXTRA_PERIOD_INDEX, periodIndex)
                    putExtra(AlarmService.EXTRA_SPOT_CHECK_ID, spotCheckId)
                }
                appCtx.startActivity(intent)
            }
            hideInProcessWindow(appCtx)
        }

        fun show(
            context: Context,
            title: String = "打卡提醒",
            message: String = "请及时完成今日打卡",
            reminderId: String = "",
            canSnooze: Boolean = false,
            periodIndex: Int = -1,
            spotCheckId: String = ""
        ) {
            // 优先在当前进程直接挂载 WindowManager 悬浮窗，避免后台二次启动 FGS 被系统拦截
            showInProcessWindow(
                context = context,
                title = title,
                message = message,
                reminderId = reminderId,
                canSnooze = canSnooze,
                periodIndex = periodIndex,
                spotCheckId = spotCheckId
            )
        }

        fun hide(context: Context) {
            hideInProcessWindow(context)
            val intent = Intent(context, OverlayAlertService::class.java).apply {
                action = ACTION_HIDE
            }
            runCatching { context.startService(intent) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        DiagnosticsStore.init(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val started = intent ?: return START_NOT_STICKY
        when (started.action) {
            ACTION_SHOW -> {
                if (!ReminderRuntime.isEnabled(this)) {
                    hideInProcessWindow(this)
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat(createNotification())
                showInProcessWindow(
                    context = this,
                    title = started.getStringExtra(AlarmService.EXTRA_TITLE) ?: "打卡提醒",
                    message = started.getStringExtra(AlarmService.EXTRA_MESSAGE) ?: "请及时完成今日打卡",
                    reminderId = started.getStringExtra(AlarmService.EXTRA_REMINDER_ID) ?: "",
                    canSnooze = started.getBooleanExtra(AlarmService.EXTRA_CAN_SNOOZE, false),
                    periodIndex = started.getIntExtra(AlarmService.EXTRA_PERIOD_INDEX, -1),
                    spotCheckId = started.getStringExtra(AlarmService.EXTRA_SPOT_CHECK_ID) ?: ""
                )
            }
            ACTION_HIDE -> {
                hideInProcessWindow(this)
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "打卡提醒兜底弹窗",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "全屏提醒失败时显示悬浮窗兜底"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("打卡提醒")
            .setContentText("正在显示提醒弹窗")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
