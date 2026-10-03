package com.dakareminder.app.util

/**
 * 强制提醒的会话策略：铃声由服务持有，页面销毁不能停铃；
 * 悬浮窗兜底只在「还在响、且本轮没打开过提醒页」时触发。
 */
object ForcedAlarmPolicy {

    fun shouldShowOverlayFallback(
        isAlarmRunning: Boolean,
        activityShownThisSession: Boolean
    ): Boolean = isAlarmRunning && !activityShownThisSession

    fun activityShownThisSession(alarmActivityTime: String?): Boolean {
        val value = alarmActivityTime?.trim().orEmpty()
        return value.isNotEmpty() && value != "无"
    }

    fun shouldStopAlarmOnActivityDestroy(
        isChangingConfigurations: Boolean,
        alreadyStopped: Boolean
    ): Boolean {
        return false
    }

    const val MAX_RING_DURATION_MS = 2 * 60 * 1000L

    fun allowNotificationStopAction(): Boolean = true
}
