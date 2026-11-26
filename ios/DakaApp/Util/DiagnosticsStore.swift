import Foundation

/// 运行诊断信息持久化（1:1 复刻 Android DiagnosticsStore）
final class DiagnosticsStore {
    static let shared = DiagnosticsStore()

    struct Snapshot: Equatable {
        let alarmReceiverTime: String
        let alarmReceiverPeriod: String
        let alarmDecision: String
        let alarmServiceStart: String
        let alarmServiceStop: String
        let jobCheckTime: String
        let jobDecision: String
        let workerCheckTime: String
        let workerDecision: String
        let selfTestTime: String
        let selfTestNote: String
        let exactAlarmPermission: String
        let exactAlarmSchedule: String
        let workerSchedule: String
        let alarmActivityTime: String
        let popupResult: String
        let alarmStartTime: String
        let alarmDismissTime: String
        let lockRemaining: String
        let tempReminderSchedule: String
        let tempReminderFire: String
        let fullScreenPermission: String
        let overlayPermission: String
        let capabilityStatus: String
        let followUpSchedule: String
    }

    private enum Keys {
        static let receiverTime = "diag_alarm_receiver_time"
        static let receiverPeriod = "diag_alarm_receiver_period"
        static let alarmDecision = "diag_alarm_decision"
        static let alarmServiceStart = "diag_alarm_service_start"
        static let alarmServiceStop = "diag_alarm_service_stop"
        static let jobCheck = "diag_job_check"
        static let jobDecision = "diag_job_decision"
        static let workerCheck = "diag_worker_check"
        static let workerDecision = "diag_worker_decision"
        static let selfTestTime = "diag_self_test_time"
        static let selfTestNote = "diag_self_test_note"
        static let exactAlarmPermission = "diag_exact_alarm_permission"
        static let exactAlarmSchedule = "diag_exact_alarm_schedule"
        static let workerSchedule = "diag_worker_schedule"
        static let alarmActivityTime = "diag_alarm_activity_time"
        static let popupResult = "diag_popup_result"
        static let alarmStartTime = "diag_alarm_start_time"
        static let alarmDismissTime = "diag_alarm_dismiss_time"
        static let lockRemaining = "diag_lock_remaining"
        static let tempReminderSchedule = "diag_temp_reminder_schedule"
        static let tempReminderFire = "diag_temp_reminder_fire"
        static let fullScreenPermission = "diag_full_screen_permission"
        static let overlayPermission = "diag_overlay_permission"
        static let capabilityStatus = "diag_capability_status"
        static let followUpSchedule = "diag_follow_up_schedule"
    }

    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    private func nowString() -> String {
        DateUtils.nowDateTimeString()
    }

    func recordAlarmReceiver(periodIndex: Int) {
        defaults.set(nowString(), forKey: Keys.receiverTime)
        defaults.set(periodIndex, forKey: Keys.receiverPeriod)
    }

    func recordAlarmDecision(_ decision: String) {
        defaults.set("\(nowString()) · \(decision)", forKey: Keys.alarmDecision)
    }

    func recordAlarmServiceStart() {
        defaults.set(nowString(), forKey: Keys.alarmServiceStart)
    }

    func recordAlarmServiceStop() {
        defaults.set(nowString(), forKey: Keys.alarmServiceStop)
    }

    func recordAlarmStartTime() {
        defaults.set(nowString(), forKey: Keys.alarmStartTime)
        defaults.set("无", forKey: Keys.alarmActivityTime)
        defaults.set("无", forKey: Keys.popupResult)
    }

    func recordAlarmActivityShown() {
        defaults.set(nowString(), forKey: Keys.alarmActivityTime)
    }

    func recordPopupResult(_ result: String) {
        defaults.set("\(nowString()) · \(result)", forKey: Keys.popupResult)
    }

    func recordAlarmDismissTime() {
        defaults.set(nowString(), forKey: Keys.alarmDismissTime)
    }

    func recordLockRemaining(_ text: String) {
        defaults.set(text, forKey: Keys.lockRemaining)
    }

    func recordTempReminderSchedule(_ text: String) {
        defaults.set("\(nowString()) · \(text)", forKey: Keys.tempReminderSchedule)
    }

    func recordTempReminderFire(_ text: String) {
        defaults.set("\(nowString()) · \(text)", forKey: Keys.tempReminderFire)
    }

    func recordJobCheck(_ decision: String) {
        defaults.set(nowString(), forKey: Keys.jobCheck)
        defaults.set(decision, forKey: Keys.jobDecision)
    }

    func recordWorkerCheck(_ decision: String) {
        defaults.set(nowString(), forKey: Keys.workerCheck)
        defaults.set(decision, forKey: Keys.workerDecision)
    }

    func recordSelfTest(_ note: String) {
        defaults.set(nowString(), forKey: Keys.selfTestTime)
        defaults.set(note, forKey: Keys.selfTestNote)
    }

    func recordExactAlarmPermission(_ note: String) {
        defaults.set("\(nowString()) · \(note)", forKey: Keys.exactAlarmPermission)
    }

    func recordExactAlarmSchedule(_ note: String) {
        defaults.set("\(nowString()) · \(note)", forKey: Keys.exactAlarmSchedule)
    }

    func recordWorkerSchedule(_ note: String) {
        defaults.set("\(nowString()) · \(note)", forKey: Keys.workerSchedule)
    }

    func recordFullScreenPermission(_ note: String) {
        defaults.set("\(nowString()) · \(note)", forKey: Keys.fullScreenPermission)
    }

    func recordOverlayPermission(_ note: String) {
        defaults.set("\(nowString()) · \(note)", forKey: Keys.overlayPermission)
    }

    func recordCapabilityStatus(_ note: String) {
        defaults.set("\(nowString()) · \(note)", forKey: Keys.capabilityStatus)
    }

    func recordFollowUpSchedule(_ note: String) {
        defaults.set("\(nowString()) · \(note)", forKey: Keys.followUpSchedule)
    }

    func getSnapshot() -> Snapshot {
        let periodVal = defaults.object(forKey: Keys.receiverPeriod) as? Int ?? -1
        return Snapshot(
            alarmReceiverTime: defaults.string(forKey: Keys.receiverTime) ?? "无",
            alarmReceiverPeriod: periodVal >= 0 ? "\(periodVal)" : "无",
            alarmDecision: defaults.string(forKey: Keys.alarmDecision) ?? "无",
            alarmServiceStart: defaults.string(forKey: Keys.alarmServiceStart) ?? "无",
            alarmServiceStop: defaults.string(forKey: Keys.alarmServiceStop) ?? "无",
            jobCheckTime: defaults.string(forKey: Keys.jobCheck) ?? "无",
            jobDecision: defaults.string(forKey: Keys.jobDecision) ?? "无",
            workerCheckTime: defaults.string(forKey: Keys.workerCheck) ?? "无",
            workerDecision: defaults.string(forKey: Keys.workerDecision) ?? "无",
            selfTestTime: defaults.string(forKey: Keys.selfTestTime) ?? "无",
            selfTestNote: defaults.string(forKey: Keys.selfTestNote) ?? "无",
            exactAlarmPermission: defaults.string(forKey: Keys.exactAlarmPermission) ?? "无",
            exactAlarmSchedule: defaults.string(forKey: Keys.exactAlarmSchedule) ?? "无",
            workerSchedule: defaults.string(forKey: Keys.workerSchedule) ?? "无",
            alarmActivityTime: defaults.string(forKey: Keys.alarmActivityTime) ?? "无",
            popupResult: defaults.string(forKey: Keys.popupResult) ?? "无",
            alarmStartTime: defaults.string(forKey: Keys.alarmStartTime) ?? "无",
            alarmDismissTime: defaults.string(forKey: Keys.alarmDismissTime) ?? "无",
            lockRemaining: defaults.string(forKey: Keys.lockRemaining) ?? "无",
            tempReminderSchedule: defaults.string(forKey: Keys.tempReminderSchedule) ?? "无",
            tempReminderFire: defaults.string(forKey: Keys.tempReminderFire) ?? "无",
            fullScreenPermission: defaults.string(forKey: Keys.fullScreenPermission) ?? "无",
            overlayPermission: defaults.string(forKey: Keys.overlayPermission) ?? "无",
            capabilityStatus: defaults.string(forKey: Keys.capabilityStatus) ?? "无",
            followUpSchedule: defaults.string(forKey: Keys.followUpSchedule) ?? "无"
        )
    }
}
