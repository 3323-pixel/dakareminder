package com.dakareminder.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.dakareminder.app.MainActivity
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.util.AlarmWakeup

/**
 * 通知 / 系统闹钟图标的点击入口：强制提醒正在响时回到闹钟页，否则打开首页。
 */
class ReminderTapActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = if (AlarmWakeup.notificationTapOpensAlarm(AlarmService.isRinging)) {
            AlarmService.ringingAlarmIntent(this)
        } else {
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            }
        }
        startActivity(target)
        finish()
    }
}
