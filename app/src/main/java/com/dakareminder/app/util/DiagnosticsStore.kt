package com.dakareminder.app.util

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object DiagnosticsStore {

    private const val PREFS_NAME = "diagnostics_store"
    private const val KEY_ALARM_RECEIVER_TIME = "alarm_receiver_time"
    private const val KEY_ALARM_RECEIVER_PERIOD = "alarm_receiver_period"
    private const val KEY_ALARM_DECISION = "alarm_decision"
    private const val KEY_ALARM_SERVICE_START = "alarm_service_start"
    private const val KEY_ALARM_SERVICE_STOP = "alarm_service_stop"
    private const val KEY_JOB_CHECK = "job_check"
    private const val KEY_JOB_DECISION = "job_decision"
    private const val KEY_WORKER_CHECK = "worker_check"
    private const val KEY_WORKER_DECISION = "worker_decision"
    private const val KEY_SELF_TEST_TIME = "self_test_time"
    private const val KEY_SELF_TEST_NOTE = "self_test_note"
    private const val KEY_EXACT_ALARM_PERMISSION = "exact_alarm_permission"
    private const val KEY_EXACT_ALARM_SCHEDULE = "exact_alarm_schedule"
    private const val KEY_WORKER_SCHEDULE = "worker_schedule"
    private const val KEY_ALARM_ACTIVITY_TIME = "alarm_activity_time"
    private const val KEY_POPUP_RESULT = "popup_result"
    private const val KEY_ALARM_START_TIME = "alarm_start_time"
    private const val KEY_ALARM_DISMISS_TIME = "alarm_dismiss_time"
    private const val KEY_LOCK_REMAINING = "lock_remaining"
    private const val KEY_TEMP_REMINDER_SCHEDULE = "temp_reminder_schedule"
    private const val KEY_TEMP_REMINDER_FIRE = "temp_reminder_fire"
    private const val KEY_FULL_SCREEN_PERMISSION = "full_screen_permission"
    private const val KEY_OVERLAY_PERMISSION = "overlay_permission"
    private const val KEY_CAPABILITY_STATUS = "capability_status"
    private const val KEY_FOLLOW_UP_SCHEDULE = "follow_up_schedule"

    private lateinit var prefs: SharedPreferences
    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun nowString(): String {
        return LocalDateTime.now().format(formatter)
    }

    fun recordAlarmReceiver(periodIndex: Int) {
        prefs.edit()
            .putString(KEY_ALARM_RECEIVER_TIME, nowString())
            .putInt(KEY_ALARM_RECEIVER_PERIOD, periodIndex)
            .apply()
    }

    fun recordAlarmDecision(decision: String) {
        prefs.edit().putString(KEY_ALARM_DECISION, "${nowString()} · $decision").apply()
    }

    fun recordAlarmServiceStart() {
        prefs.edit().putString(KEY_ALARM_SERVICE_START, nowString()).apply()
    }

    fun recordAlarmServiceStop() {
        prefs.edit().putString(KEY_ALARM_SERVICE_STOP, nowString()).apply()
    }

    fun recordAlarmStartTime() {
        prefs.edit()
            .putString(KEY_ALARM_START_TIME, nowString())
            .putString(KEY_ALARM_ACTIVITY_TIME, "无")
            .putString(KEY_POPUP_RESULT, "无")
            .apply()
    }

    fun recordAlarmActivityShown() {
        prefs.edit().putString(KEY_ALARM_ACTIVITY_TIME, nowString()).apply()
    }

    fun recordPopupResult(result: String) {
        prefs.edit().putString(KEY_POPUP_RESULT, "${nowString()} · $result").apply()
    }

    fun recordAlarmDismissTime() {
        prefs.edit().putString(KEY_ALARM_DISMISS_TIME, nowString()).apply()
    }

    fun recordLockRemaining(text: String) {
        prefs.edit().putString(KEY_LOCK_REMAINING, text).apply()
    }

    fun recordTempReminderSchedule(text: String) {
        prefs.edit().putString(KEY_TEMP_REMINDER_SCHEDULE, "${nowString()} · $text").apply()
    }

    fun recordTempReminderFire(text: String) {
        prefs.edit().putString(KEY_TEMP_REMINDER_FIRE, "${nowString()} · $text").apply()
    }

    fun recordJobCheck(decision: String) {
        prefs.edit()
            .putString(KEY_JOB_CHECK, nowString())
            .putString(KEY_JOB_DECISION, decision)
            .apply()
    }

    fun recordWorkerCheck(decision: String) {
        prefs.edit()
            .putString(KEY_WORKER_CHECK, nowString())
            .putString(KEY_WORKER_DECISION, decision)
            .apply()
    }

    fun recordSelfTest(note: String) {
        prefs.edit()
            .putString(KEY_SELF_TEST_TIME, nowString())
            .putString(KEY_SELF_TEST_NOTE, note)
            .apply()
    }

    fun recordExactAlarmPermission(note: String) {
        prefs.edit()
            .putString(KEY_EXACT_ALARM_PERMISSION, "${nowString()} · $note")
            .apply()
    }

    fun recordExactAlarmSchedule(note: String) {
        prefs.edit()
            .putString(KEY_EXACT_ALARM_SCHEDULE, "${nowString()} · $note")
            .apply()
    }

    fun recordWorkerSchedule(note: String) {
        prefs.edit()
            .putString(KEY_WORKER_SCHEDULE, "${nowString()} · $note")
            .apply()
    }

    fun recordFullScreenPermission(note: String) {
        prefs.edit().putString(KEY_FULL_SCREEN_PERMISSION, "${nowString()} · $note").apply()
    }

    fun recordOverlayPermission(note: String) {
        prefs.edit().putString(KEY_OVERLAY_PERMISSION, "${nowString()} · $note").apply()
    }

    fun recordCapabilityStatus(note: String) {
        prefs.edit().putString(KEY_CAPABILITY_STATUS, "${nowString()} · $note").apply()
    }

    fun recordFollowUpSchedule(note: String) {
        prefs.edit().putString(KEY_FOLLOW_UP_SCHEDULE, "${nowString()} · $note").apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    data class Snapshot(
        val alarmReceiverTime: String,
        val alarmReceiverPeriod: String,
        val alarmDecision: String,
        val alarmServiceStart: String,
        val alarmServiceStop: String,
        val jobCheckTime: String,
        val jobDecision: String,
        val workerCheckTime: String,
        val workerDecision: String,
        val selfTestTime: String,
        val selfTestNote: String,
        val exactAlarmPermission: String,
        val exactAlarmSchedule: String,
        val workerSchedule: String,
        val alarmActivityTime: String,
        val popupResult: String,
        val alarmStartTime: String,
        val alarmDismissTime: String,
        val lockRemaining: String,
        val tempReminderSchedule: String,
        val tempReminderFire: String,
        val fullScreenPermission: String,
        val overlayPermission: String,
        val capabilityStatus: String,
        val followUpSchedule: String
    )

    fun getSnapshot(): Snapshot {
        val receiverTime = prefs.getString(KEY_ALARM_RECEIVER_TIME, "无") ?: "无"
        val receiverPeriod = prefs.getInt(KEY_ALARM_RECEIVER_PERIOD, -1)
        val alarmDecision = prefs.getString(KEY_ALARM_DECISION, "无") ?: "无"
        val alarmStart = prefs.getString(KEY_ALARM_SERVICE_START, "无") ?: "无"
        val alarmStop = prefs.getString(KEY_ALARM_SERVICE_STOP, "无") ?: "无"
        val jobCheck = prefs.getString(KEY_JOB_CHECK, "无") ?: "无"
        val jobDecision = prefs.getString(KEY_JOB_DECISION, "无") ?: "无"
        val workerCheck = prefs.getString(KEY_WORKER_CHECK, "无") ?: "无"
        val workerDecision = prefs.getString(KEY_WORKER_DECISION, "无") ?: "无"
        val selfTestTime = prefs.getString(KEY_SELF_TEST_TIME, "无") ?: "无"
        val selfTestNote = prefs.getString(KEY_SELF_TEST_NOTE, "无") ?: "无"
        val exactAlarmPermission = prefs.getString(KEY_EXACT_ALARM_PERMISSION, "无") ?: "无"
        val exactAlarmSchedule = prefs.getString(KEY_EXACT_ALARM_SCHEDULE, "无") ?: "无"
        val workerSchedule = prefs.getString(KEY_WORKER_SCHEDULE, "无") ?: "无"
        val alarmActivityTime = prefs.getString(KEY_ALARM_ACTIVITY_TIME, "无") ?: "无"
        val popupResult = prefs.getString(KEY_POPUP_RESULT, "无") ?: "无"
        val alarmStartTime = prefs.getString(KEY_ALARM_START_TIME, "无") ?: "无"
        val alarmDismissTime = prefs.getString(KEY_ALARM_DISMISS_TIME, "无") ?: "无"
        val lockRemaining = prefs.getString(KEY_LOCK_REMAINING, "无") ?: "无"
        val tempReminderSchedule = prefs.getString(KEY_TEMP_REMINDER_SCHEDULE, "无") ?: "无"
        val tempReminderFire = prefs.getString(KEY_TEMP_REMINDER_FIRE, "无") ?: "无"
        val fullScreenPermission = prefs.getString(KEY_FULL_SCREEN_PERMISSION, "无") ?: "无"
        val overlayPermission = prefs.getString(KEY_OVERLAY_PERMISSION, "无") ?: "无"
        val capabilityStatus = prefs.getString(KEY_CAPABILITY_STATUS, "无") ?: "无"
        val followUpSchedule = prefs.getString(KEY_FOLLOW_UP_SCHEDULE, "无") ?: "无"

        return Snapshot(
            alarmReceiverTime = receiverTime,
            alarmReceiverPeriod = if (receiverPeriod >= 0) receiverPeriod.toString() else "无",
            alarmDecision = alarmDecision,
            alarmServiceStart = alarmStart,
            alarmServiceStop = alarmStop,
            jobCheckTime = jobCheck,
            jobDecision = jobDecision,
            workerCheckTime = workerCheck,
            workerDecision = workerDecision,
            selfTestTime = selfTestTime,
            selfTestNote = selfTestNote,
            exactAlarmPermission = exactAlarmPermission,
            exactAlarmSchedule = exactAlarmSchedule,
            workerSchedule = workerSchedule,
            alarmActivityTime = alarmActivityTime,
            popupResult = popupResult,
            alarmStartTime = alarmStartTime,
            alarmDismissTime = alarmDismissTime,
            lockRemaining = lockRemaining,
            tempReminderSchedule = tempReminderSchedule,
            tempReminderFire = tempReminderFire,
            fullScreenPermission = fullScreenPermission,
            overlayPermission = overlayPermission,
            capabilityStatus = capabilityStatus,
            followUpSchedule = followUpSchedule
        )
    }
}
