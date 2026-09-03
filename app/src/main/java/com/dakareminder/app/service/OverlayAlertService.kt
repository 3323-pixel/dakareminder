package com.dakareminder.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.dakareminder.app.R
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.graphics.Color
import android.view.View
import com.dakareminder.app.ui.AlarmActivity
import com.dakareminder.app.util.DiagnosticsStore

class OverlayAlertService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var overlayTitle: String = "打卡提醒"
    private var overlayMessage: String = "请及时完成今日打卡"
    private var overlayReminderId: String = ""
    private var overlayCanSnooze: Boolean = false
    private var overlayPeriodIndex: Int = -1

    companion object {
        private const val CHANNEL_ID = "overlay_alert_channel"
        private const val NOTIFICATION_ID = 5001
        const val ACTION_SHOW = "com.example.daka.OVERLAY_SHOW"
        const val ACTION_HIDE = "com.example.daka.OVERLAY_HIDE"

        fun show(
            context: Context,
            title: String = "打卡提醒",
            message: String = "请及时完成今日打卡",
            reminderId: String = "",
            canSnooze: Boolean = false,
            periodIndex: Int = -1
        ) {
            val intent = Intent(context, OverlayAlertService::class.java).apply {
                action = ACTION_SHOW
                putExtra(AlarmService.EXTRA_TITLE, title)
                putExtra(AlarmService.EXTRA_MESSAGE, message)
                putExtra(AlarmService.EXTRA_REMINDER_ID, reminderId)
                putExtra(AlarmService.EXTRA_CAN_SNOOZE, canSnooze)
                putExtra(AlarmService.EXTRA_PERIOD_INDEX, periodIndex)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun hide(context: Context) {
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
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val started = intent ?: return START_NOT_STICKY
        when (started.action) {
            ACTION_SHOW -> {
                overlayTitle = started.getStringExtra(AlarmService.EXTRA_TITLE) ?: "打卡提醒"
                overlayMessage = started.getStringExtra(AlarmService.EXTRA_MESSAGE) ?: "请及时完成今日打卡"
                overlayReminderId = started.getStringExtra(AlarmService.EXTRA_REMINDER_ID) ?: ""
                overlayCanSnooze = started.getBooleanExtra(AlarmService.EXTRA_CAN_SNOOZE, false)
                overlayPeriodIndex = started.getIntExtra(AlarmService.EXTRA_PERIOD_INDEX, -1)
                startForegroundCompat(createNotification())
                showOverlay()
            }
            ACTION_HIDE -> hideOverlay()
        }
        return START_NOT_STICKY
    }

    private fun showOverlay() {
        if (overlayView != null) return
        if (!AlarmService.canDrawOverlays(this)) {
            DiagnosticsStore.recordPopupResult("悬浮窗权限未授权，无法兜底")
            hideOverlay()
            return
        }

        val textView = TextView(this).apply {
            text = "打卡提醒\n点我去确认打卡"
            textSize = 20f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#AA000000"))
            setPadding(40, 40, 40, 40)
        }

        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            addView(textView)
            setOnClickListener {
                openAlarmActivity()
                hideOverlay()
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        overlayView = container
        windowManager?.addView(overlayView, params)
        DiagnosticsStore.recordPopupResult("悬浮窗兜底已显示")
    }

    private fun openAlarmActivity() {
        try {
            val intent = Intent(this, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                putExtra(AlarmService.EXTRA_TITLE, overlayTitle)
                putExtra(AlarmService.EXTRA_MESSAGE, overlayMessage)
                putExtra(AlarmService.EXTRA_REMINDER_ID, overlayReminderId)
                putExtra(AlarmService.EXTRA_CAN_SNOOZE, overlayCanSnooze)
                putExtra(AlarmService.EXTRA_PERIOD_INDEX, overlayPeriodIndex)
            }
            startActivity(intent)
        } catch (e: Exception) {
            println("[OverlayAlertService] 打开提醒页面失败: ${e.message}")
        }
    }

    private fun hideOverlay() {
        overlayView?.let {
            runCatching { windowManager?.removeView(it) }
        }
        overlayView = null
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            println("[OverlayAlertService] 停止前台通知失败: ${e.message}")
        }
        stopSelf()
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
            .setContentText("正在显示兜底弹窗")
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
        hideOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
