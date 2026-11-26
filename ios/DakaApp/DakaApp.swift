import BackgroundTasks
import SwiftUI
import UIKit
import UserNotifications

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        NotificationScheduler.shared.registerCategories()
        SystemAlarmScheduler.shared.startObservingAlarmUpdates()
        registerBackgroundTasks()
        registerTimeChangeObservers()
        return true
    }

    private func registerTimeChangeObservers() {
        NotificationCenter.default.addObserver(
            forName: UIApplication.significantTimeChangeNotification,
            object: nil,
            queue: .main
        ) { _ in
            Task {
                ManualSignManager.shared.checkAndResetIfNewDay()
                await NotificationScheduler.shared.rescheduleAll()
            }
        }
        NotificationCenter.default.addObserver(
            forName: .NSSystemTimeZoneDidChange,
            object: nil,
            queue: .main
        ) { _ in
            Task {
                ManualSignManager.shared.checkAndResetIfNewDay()
                await NotificationScheduler.shared.rescheduleAll()
            }
        }
    }

    private func registerBackgroundTasks() {
        BGTaskScheduler.shared.register(
            forTaskWithIdentifier: AppConstants.BG_REFRESH_TASK_ID,
            using: nil
        ) { task in
            guard let refreshTask = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            self.handleAppRefresh(task: refreshTask)
        }

        BGTaskScheduler.shared.register(
            forTaskWithIdentifier: AppConstants.BG_GUARDIAN_TASK_ID,
            using: nil
        ) { task in
            guard let refreshTask = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            self.handleGuardianCheck(task: refreshTask)
        }
    }

    private func handleAppRefresh(task: BGAppRefreshTask) {
        let work = Task {
            let note = await NotificationScheduler.shared.performPeriodicInspection(source: "BGAppRefresh")
            DiagnosticsStore.shared.recordJobCheck(note)
            await NotificationScheduler.shared.rescheduleAll()
            task.setTaskCompleted(success: true)
        }
        task.expirationHandler = {
            work.cancel()
        }
    }

    private func handleGuardianCheck(task: BGAppRefreshTask) {
        let work = Task {
            await NotificationScheduler.shared.checkAndNotifyGuardianIfNeeded(now: Date())
            await NotificationScheduler.shared.rescheduleAll()
            task.setTaskCompleted(success: true)
        }
        task.expirationHandler = {
            work.cancel()
        }
    }

    // App 在前台收到通知时：若已由 AlarmKit 接管定时响铃，静默通知不重复弹窗；非 AlarmKit 机型直接拉起强提醒
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        let userInfo = notification.request.content.userInfo
        let type = userInfo["type"] as? String ?? ""
        let periodIndex = userInfo["period_index"] as? Int ?? -1
        let isSilentBackup = notification.request.content.sound == nil && SystemAlarmScheduler.shared.isAuthorized()

        Task { @MainActor in
            if isSilentBackup {
                completionHandler([])
                return
            }
            let alreadyRingingSame = AlarmManagerService.shared.isRinging && (
                type == "BURST_WAVE" ||
                (periodIndex >= 0 && AlarmManagerService.shared.activeAlarm?.periodIndex == periodIndex)
            )
            if alreadyRingingSame {
                completionHandler([])
                return
            }
            await handleIncomingNotificationPayload(userInfo: userInfo, fromUserTap: false)
            completionHandler(AlarmManagerService.shared.isRinging ? [] : [.banner, .list])
        }
    }

    // 用户点击锁屏/横幅通知或快捷操作按钮
    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let userInfo = response.notification.request.content.userInfo
        let actionId = response.actionIdentifier

        Task { @MainActor in
            let type = userInfo["type"] as? String ?? ""
            let periodIndex = userInfo["period_index"] as? Int ?? -1
            let reminderId = userInfo["reminder_id"] as? String ?? ""

            switch actionId {
            case NotificationScheduler.ACTION_DISMISS, UNNotificationDismissActionIdentifier:
                AlarmManagerService.shared.stopAlarm(recordDismiss: true, periodIndex: periodIndex)

            case NotificationScheduler.ACTION_GO_SIGN:
                await handleIncomingNotificationPayload(userInfo: userInfo, fromUserTap: true)
                AlarmManagerService.shared.openSignAppAndFinish(periodIndex: periodIndex) { _ in }

            case NotificationScheduler.ACTION_TEMP_COMPLETE:
                if !reminderId.isEmpty {
                    TemporaryReminderStore.shared.completeReminder(id: reminderId)
                    AlarmManagerService.shared.stopAlarm(recordDismiss: false)
                    await NotificationScheduler.shared.rescheduleAll()
                }

            case NotificationScheduler.ACTION_TEMP_SNOOZE:
                if !reminderId.isEmpty {
                    TemporaryReminderStore.shared.snoozeReminder(id: reminderId, minutes: 10)
                    AlarmManagerService.shared.stopAlarm(recordDismiss: false)
                    await NotificationScheduler.shared.rescheduleAll()
                }

            default:
                // 点击通知本体进入 App -> 直接展示全屏强提醒页（对应 Android ReminderTapActivity）
                if type == "GUARDIAN_CHECK" {
                    await NotificationScheduler.shared.checkAndNotifyGuardianIfNeeded()
                }
                await handleIncomingNotificationPayload(userInfo: userInfo, fromUserTap: true)
            }
            completionHandler()
        }
    }

    @MainActor
    private func handleIncomingNotificationPayload(userInfo: [AnyHashable: Any], fromUserTap: Bool) async {
        guard SettingsRepository.shared.isRemindersEnabled else { return }
        let type = userInfo["type"] as? String ?? ""
        let title = userInfo["title"] as? String ?? "打卡提醒"
        let message = userInfo["message"] as? String ?? "请及时完成今日打卡"
        let periodIndex = userInfo["period_index"] as? Int ?? -1
        let reminderId = userInfo["reminder_id"] as? String ?? ""

        if type == "TEMP", !reminderId.isEmpty {
            DiagnosticsStore.shared.recordTempReminderFire("触发: \(title)")
            TemporaryReminderStore.shared.onReminderTriggered(id: reminderId)
            ReminderStateRepository.shared.markScheduleTriggered(reminderId: reminderId, source: "Notification")
            AlarmManagerService.shared.startAlarm(
                title: title,
                message: message,
                reminderId: reminderId,
                canSnooze: true
            )
            return
        }

        if type == "GUARDIAN_CHECK" {
            await NotificationScheduler.shared.checkAndNotifyGuardianIfNeeded()
        }

        if periodIndex >= 0 {
            await NotificationScheduler.shared.checkAndNotifyPeriod(
                periodIndex: periodIndex,
                source: fromUserTap ? "NotificationTap" : "LocalNotification",
                bypassCooldown: fromUserTap
            )
        } else {
            AlarmManagerService.shared.startAlarm(title: title, message: message)
        }
    }
}

@main
struct DakaApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate
    @StateObject private var viewModel = DakaViewModel()
    @StateObject private var alarmService = AlarmManagerService.shared
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            ContentView(viewModel: viewModel, alarmService: alarmService)
                .onChange(of: scenePhase) { newPhase in
                    if newPhase == .active {
                        Task {
                            await viewModel.refreshCapabilityAndSchedule()
                        }
                    } else if newPhase == .background {
                        let periods = TimePeriodSettings.shared.getAllPeriods()
                        let completed = Set(ManualSignManager.shared.getTodayRecords().filter(\.completed).map(\.periodStableId))
                        NotificationScheduler.shared.scheduleBackgroundTasks(
                            periods: periods,
                            completedStableIds: completed
                        )
                    }
                }
        }
    }
}
