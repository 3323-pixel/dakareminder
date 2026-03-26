# Codex 审计报告

项目：打卡提醒 App  
审计日期：2026-03-26  
审计方式：静态代码审查（未运行真机、未执行自动化测试）  
审计目标：全面、严格、偏生产环境，重点关注漏提醒、误提醒、状态错乱、生命周期和系统限制

## 1. 总体结论

当前项目**不适合直接按“严肃提醒、不能漏”标准进入生产强依赖场景**。核心问题不是单点实现错误，而是：

- 提醒链路同时依赖 `ExactAlarm + AlarmReceiver + JobScheduler + WorkManager + SyncAdapter + 前台服务 + 双进程守护`，但没有统一的提醒状态机和统一幂等层。
- 状态同时散落在 `DataStore`、`SharedPreferences`、`ViewModel`、内存变量、系统闹钟里，很多地方不是“同一事实源”。
- 动态时间段功能只在手动模式的一部分链路里完成了适配，自动模式和部分提醒链路仍然写死 3 个时段。
- 日程提醒模块存在“提醒一触发就先写状态”的设计，属于典型的**状态提前消费**，非常容易卡死在某一次。
- 几乎没有有效测试。`app/src/test` 和 `app/src/androidTest` 只有示例文件，无法证明提醒链路在重启、锁屏、权限缺失、修改时段、重复日程等场景下是稳定的。

### 当前项目最危险的 5 个问题

1. **多提醒源并发，没有统一去重/幂等策略**，高概率出现重复提醒、时序错乱、状态覆盖。
2. **日程提醒在触发瞬间就写入 `lastTriggeredAt`**，用户还没处理，状态已经被消费，导致周重复提醒卡死或丢下一次。
3. **自动模式和动态时段数量不兼容**，多个核心代码路径仍然只支持 `index0/1/2` 三个时段。
4. **`DakaJobService` 和 ViewModel 逻辑硬编码“始终手动模式”**，功能状态与用户配置可能不一致，生产行为不可预测。
5. **兜底悬浮窗服务通过 `startForegroundService()` 启动却没有 `startForeground()`**，在 Android 8+ 上可能直接因前台服务时限崩溃，正好发生在提醒失败兜底路径。

### 高概率实际会发生的问题

- 重复提醒：`AlarmReceiver`、`DakaJobService`、`DakaWorker`、`DakaSyncAdapter` 可在同一时段各自触发。
- 时间段变更后的逻辑错位：新增/删除/超过 3 个时段后，自动模式链路和部分 UI/缓存读取不再可信。
- 周重复日程卡死：提醒触发后用户未点击“完成本次/稍后”，该提醒可能长期停留在旧 occurrence。
- 用户关闭弹窗后临近时段结束，因 2 分钟锁定导致**最后一次提醒被吃掉**。
- Android 12+/13+/14+ 权限不满足时，Exact Alarm 和全屏提醒能力下降，但代码没有构建“可靠降级”。

### 直接导致漏提醒 / 误提醒 / 状态错乱的问题

- 漏提醒：
  - 动态时段 >3 后自动模式无法正确判断完成状态。
  - 周重复提醒被 `lastTriggeredAt` 卡死。
  - 关闭提醒弹窗后 2 分钟内强锁定，时段快结束时可能不再提醒。
  - Exact Alarm 权限缺失时没有强约束降级策略，只剩周期任务，无法保证准点。
- 误提醒：
  - 多链路并发触发，且去重窗口只有 60 秒，不能覆盖真实业务间隔。
  - 自动模式网络失败时直接用缓存兜底，缓存不是强一致来源。
- 状态错乱：
  - `job_cache`、`worker_cache`、`sync_cache`、`sign_cache`、`manual_sign`、`settings` 多套状态并存。
  - 日程提醒状态在“触发时”而不是“用户确认后”推进。

## 2. 详细问题列表

### 问题 1：提醒链路多源并发，没有统一状态机和统一幂等层

- 风险等级：高
- 所在模块：提醒链路 / 后台调度
- 代码位置：
  - [AlarmReceiver.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/receiver/AlarmReceiver.kt#L94)
  - [DakaJobService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaJobService.kt#L142)
  - [DakaWorker.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaWorker.kt#L68)
  - [DakaSyncAdapter.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/auth/DakaSyncAdapter.kt#L39)
  - [MainActivity.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/MainActivity.kt#L81)
  - [BootReceiver.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/receiver/BootReceiver.kt#L37)
- 触发条件：
  - 同一时段内，Exact Alarm 触发；
  - 同时 JobScheduler/WorkManager 周期检查命中；
  - 自动模式下 SyncAdapter 也命中；
  - 应用启动或开机后又立即补调度。
- 实际影响：
  - 重复弹窗、重复响铃、重复振动；
  - 不同链路对“是否已提醒”写入时序不同，可能互相覆盖；
  - 一条链路认为该提醒已处理，另一条链路又继续提醒，出现提醒时序错乱。
- 原因分析：
  - 代码里至少有四条提醒执行路径，都能直接调用 `AlarmService.startAlarm()` 或 `NotificationHelper.showReminder()`。
  - 真正跨链路共享的“闸门”只有 `ReminderGate` 的 60 秒锁定，见 [ReminderGate.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/util/ReminderGate.kt#L5)，这只能防极短时间内重复，不能表达“本时段已经提醒过一次、用户刚关闭、待下次补提醒”的完整业务状态。
  - `DakaSyncAdapter` 甚至没有接入 `ReminderGate` 和统一的 `last_notified_period` 写入。
- 修复建议：
  - 建立一个统一的 `ReminderOrchestrator` / `ReminderStateMachine`，所有入口只负责上报“检查结果”，由一个地方决策是否提醒。
  - 统一状态源，至少统一这些字段：`current_period_id`、`last_reminded_at`、`last_dismissed_at`、`active_alarm_session_id`、`next_follow_up_at`。
  - 明确链路优先级：`ExactAlarm` 为主，`Job/Worker` 为兜底，`SyncAdapter` 如保留只能做“刷新状态”，不能直接触发弹窗。

### 问题 2：`DakaJobService` 硬编码“始终使用手动模式”，与真实配置不一致

- 风险等级：高
- 所在模块：周期检查 / 模式切换
- 代码位置：
  - [DakaJobService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaJobService.kt#L124)
  - [DakaViewModel.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/viewmodel/DakaViewModel.kt#L87)
- 触发条件：
  - 用户切到自动模式；
  - 或代码未来恢复自动模式入口但忘了同步改周期链路。
- 实际影响：
  - 周期检查链路和 UI 对模式的理解不一致；
  - 自动模式场景下，后台兜底逻辑可能实际仍按手动模式检查；
  - 问题一旦扩散，会出现“界面是 A 模式，后台是 B 模式”的事故。
- 原因分析：
  - `DakaJobService.doWork()` 直接写死“始终使用手动模式”，没有读取 `isManualMode`。
  - `DakaViewModel.loadSettings()` 也直接只加载手动记录，没有建立真实模式驱动的 UI 状态。
- 修复建议：
  - 删除所有“始终使用手动模式”分支，统一以 `SettingsRepository.isManualMode` 为准。
  - UI 层、周期检查层、精确提醒层都要共享同一个模式来源。
  - 如果产品已经废弃自动模式，就应该删干净，而不是“部分保留、部分写死”。

### 问题 3：动态时间段只适配了一半，自动模式和多处状态读取仍然写死 3 个时段

- 风险等级：高
- 所在模块：时间段配置 / 自动模式 / 家属通知 / UI 状态
- 代码位置：
  - [AlarmReceiver.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/receiver/AlarmReceiver.kt#L153)
  - [AlarmReceiver.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/receiver/AlarmReceiver.kt#L255)
  - [DakaWorker.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaWorker.kt#L199)
  - [DakaSyncAdapter.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/auth/DakaSyncAdapter.kt#L91)
  - [DakaViewModel.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/viewmodel/DakaViewModel.kt#L190)
- 触发条件：
  - 新增第 4/5 个时间段；
  - 删除/重排后索引不再语义上对应“早上/下午/晚上”；
  - 自动模式继续使用服务端 `index0/1/2` 字段。
- 实际影响：
  - 第 4/5 个时间段在自动模式下无法正确判断完成状态；
  - 家属通知可能针对不存在或错误的时段发；
  - UI 显示的完成状态只覆盖前三个索引，后续时段不可见或误判。
- 原因分析：
  - 项目引入了 `TimePeriodSettings.MAX_PERIODS = 5`，但服务端状态模型仍只有 `index0Submit/index1Submit/index2Submit`。
  - 代码没有明确区分“手动模式支持动态时段”和“自动模式只能支持固定三段”的能力边界。
- 修复建议：
  - 明确产品约束：如果自动模式只支持 3 个固定时段，设置页必须在自动模式下禁止新增/删除动态时段。
  - 如果要全量支持动态时段，服务端状态模型和本地状态映射必须一起改，不是只改本地 UI。
  - 不允许继续保留“手动模式 5 段、自动模式 3 段但共用大量代码”的半兼容状态。

### 问题 4：日程提醒在“触发时”就写入 `lastTriggeredAt`，存在状态提前消费

- 风险等级：高
- 所在模块：日程提醒
- 代码位置：
  - [TemporaryReminderReceiver.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/receiver/TemporaryReminderReceiver.kt#L27)
  - [TemporaryReminderStore.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/TemporaryReminderStore.kt#L216)
- 触发条件：
  - 日程提醒一触发，用户还没点击“完成本次”或“稍后提醒”；
  - 用户直接锁屏、系统回收、弹窗被系统打断、进程重启。
- 实际影响：
  - 周重复提醒可能停在本次 occurrence，不再调度后续；
  - 单次提醒可能处于“已经触发过但用户其实没处理”的中间态；
  - 属于典型“提醒状态被提前消费”。
- 原因分析：
  - `TemporaryReminderReceiver` 一收到广播就调用 `TemporaryReminderStore.onReminderTriggered(reminderId)`。
  - `onReminderTriggered()` 立刻写 `lastTriggeredAt = now`，但这不是“用户完成”，只是“系统开始提醒”。
  - 后续 `normalizeReminder()` 对 weekly 场景看到 `lastTriggeredAt` 非空时，直接保留当前值，不再自动推进到下一次。
- 修复建议：
  - 把状态拆成三态：`SCHEDULED`、`ALERTING`、`COMPLETED/SNOOZED`。
  - “收到广播”只能把状态改成 `ALERTING`，不能直接消费 occurrence。
  - 只有用户点击“完成本次”时才推进到下一次；点击“稍后提醒”才改 `snoozeUntil`；用户无动作则保持当前 occurrence 可恢复。

### 问题 5：周重复提醒可能卡死在某一次，不会自动进入下一周

- 风险等级：高
- 所在模块：日程提醒 / 周重复
- 代码位置：
  - [TemporaryReminderStore.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/TemporaryReminderStore.kt#L246)
  - [TemporaryReminderStore.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/TemporaryReminderStore.kt#L260)
  - [AlarmActivity.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/ui/AlarmActivity.kt#L99)
- 触发条件：
  - 周重复提醒触发后，用户没有点击“完成本次”；
  - 直接杀进程、切后台、系统回收、屏幕关闭后 activity 被销毁。
- 实际影响：
  - 下周不会再提醒；
  - 月历和列表仍显示旧 occurrence；
  - 形成“卡死在某一次”的真实事故。
- 原因分析：
  - 周重复推进完全依赖 `completeReminder()`；
  - `onReminderTriggered()` 只写 `lastTriggeredAt`，不推进；
  - `rescheduleAll()` 重新调度时，如果 `getTriggerDateTime()` 已经过期，会直接“未调度”，见 [TemporaryReminderStore.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/TemporaryReminderStore.kt#L280)。
- 修复建议：
  - 周重复提醒需要独立的 occurrence 模型，不要直接拿主记录上的 `dateTime` 当唯一事实。
  - 开机重调度时，如果发现 weekly reminder 当前 occurrence 已过且状态是 `ALERTING/EXPIRED`，应根据规则推进到下一次，而不是静默跳过。

### 问题 6：`我知道了`/关闭提醒会触发 2 分钟强锁定，时段尾部会直接漏掉最后提醒

- 风险等级：高
- 所在模块：提醒去重 / 关闭弹窗
- 代码位置：
  - [AlarmActivity.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/ui/AlarmActivity.kt#L149)
  - [DakaJobService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaJobService.kt#L172)
  - [DakaWorker.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaWorker.kt#L78)
- 触发条件：
  - 用户点“我知道了”但并未真的去打卡；
  - 当前时段只剩 1-2 分钟；
  - 下一次兜底提醒本来应该在临近结束前触发。
- 实际影响：
  - 用户最后一次补救提醒被锁掉；
  - 造成真实漏提醒。
- 原因分析：
  - `stopAlarmAndFinish()` 不区分“已完成打卡”“只是关闭提醒”“弹窗被系统销毁”，全部写入 `lastDismissTime`。
  - `DakaJobService` 和 `DakaWorker` 都把最近 2 分钟视为强锁定窗口。
  - 这不是“提醒节流”，而是“用户操作立即吞掉后续提醒”。
- 修复建议：
  - 区分关闭原因：`DISMISSED` 不应等同于 `COMPLETED`。
  - 把锁定策略改成“本分钟不重复弹同一个 session”，而不是绝对 2 分钟。
  - 时段结束前应允许更高优先级补提醒，不应被普通 dismiss 锁死。

### 问题 7：悬浮窗兜底服务启动方式错误，Android 8+ 上可能直接崩溃

- 风险等级：高
- 所在模块：生命周期 / 提醒兜底
- 代码位置：
  - [AlarmService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/AlarmService.kt#L137)
  - [OverlayAlertService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/OverlayAlertService.kt#L21)
  - [AndroidManifest.xml](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/AndroidManifest.xml#L82)
- 触发条件：
  - 全屏 Activity 未成功拉起；
  - `AlarmService` 8 秒后触发 `OverlayAlertService.show()`；
  - Android 8+ 设备。
- 实际影响：
  - 兜底提醒路径崩溃；
  - 恰好发生在本来主提醒就失败的情况下，等于最后一道保险也没了。
- 原因分析：
  - `OverlayAlertService.show()` 使用 `context.startForegroundService(intent)`。
  - 但 `OverlayAlertService` 内部从未调用 `startForeground()`，这会触发系统前台服务超时异常。
- 修复建议：
  - 如果只是短时 overlay，改为 `startService()` + 普通 service；
  - 或者真的做成前台服务，必须在 `onCreate/onStartCommand` 中立即 `startForeground()`。
  - 这条兜底链路必须单独做真机回归。

### 问题 8：Exact Alarm 权限缺失时没有可靠降级策略，无法保证“准点 + 时段内补提醒”

- 风险等级：高
- 所在模块：系统限制 / 提醒可靠性
- 代码位置：
  - [MainActivity.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/MainActivity.kt#L458)
  - [BootReceiver.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/receiver/BootReceiver.kt#L37)
  - [ExactAlarmScheduler.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/util/ExactAlarmScheduler.kt#L42)
  - [ExactAlarmScheduler.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/util/ExactAlarmScheduler.kt#L135)
- 触发条件：
  - Android 12+ 未授权 `SCHEDULE_EXACT_ALARM`；
  - 用户拒绝或系统回收权限；
  - 厂商系统限制精确闹钟。
- 实际影响：
  - 时段开始的准点提醒消失；
  - 时段中的 follow-up exact alarm 也无法建立；
  - 只能依赖 Job/Worker 的 15 分钟周期，无法保证“快结束前再提醒一次”。
- 原因分析：
  - 代码只是提示/记录“没有权限”，但没有构建明确的 degrade 策略，例如“每分钟短期 one-off worker”或“时段内更密集 fallback”。
  - 对“严肃提醒”来说，权限缺失不是信息提示问题，而是功能不可达问题。
- 修复建议：
  - 明确把 Exact Alarm 权限作为关键前置条件，首页和设置页需要持续红色告警，不应静默退化。
  - 无权限时进入专门的降级模式，至少对当前时段建立更密的 one-off 检查，而不是只用普通周期任务。

### 问题 9：多个状态存储并存，且字段语义重叠，极易发生旧值覆盖新值

- 风险等级：高
- 所在模块：状态管理 / 数据一致性
- 代码位置：
  - [SettingsRepository.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/SettingsRepository.kt#L13)
  - [ManualSignManager.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/ManualSignManager.kt#L23)
  - [SignCacheManager.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/util/SignCacheManager.kt#L9)
  - [DakaJobService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaJobService.kt#L30)
  - [DakaWorker.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaWorker.kt#L25)
  - [DakaSyncAdapter.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/auth/DakaSyncAdapter.kt#L20)
- 触发条件：
  - 应用重启；
  - 开机后重调度；
  - 同一时段内多链路先后运行；
  - 用户修改时间段、关闭弹窗、完成打卡。
- 实际影响：
  - 某处认为“今天已打卡/已提醒”，另一处仍然按旧值继续提醒；
  - 排查事故时很难知道哪个存储是权威；
  - 典型表现是“明明已经打了卡/关了提醒，怎么还在提醒”或反过来“怎么不提醒了”。
- 原因分析：
  - 当前至少存在 `settings`、`manual_sign`、`job_cache`、`worker_cache`、`sync_cache`、`sign_cache` 六套持久状态。
  - 相同语义被多个地方重复维护，比如“最后提醒时段”“最后关闭时间”“打卡次数”“时段完成状态”。
- 修复建议：
  - 合并成一个持久状态仓库，或者最少定义严格边界：
    - `manual_sign`：只存业务事实；
    - `reminder_state`：只存提醒状态机；
    - `diagnostics`：只存诊断日志；
    - 删除 `worker_cache/sync_cache/job_cache` 这种功能重复缓存。

### 问题 10：`SignChecker` 和 `ExactAlarmScheduler` 在关键路径使用 `runBlocking` 读取 DataStore，存在主线程阻塞风险

- 风险等级：中
- 所在模块：性能 / 生命周期
- 代码位置：
  - [SignChecker.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/util/SignChecker.kt#L52)
  - [ExactAlarmScheduler.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/util/ExactAlarmScheduler.kt#L277)
  - [ExactAlarmScheduler.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/util/ExactAlarmScheduler.kt#L489)
- 触发条件：
  - App 冷启动；
  - 开机广播；
  - 主线程调用时间段查询；
  - 调度 exact alarms 时需要同步读配置。
- 实际影响：
  - 启动抖动、UI 卡顿；
  - 广播执行时间拉长；
  - 在系统紧张时可能靠近 ANR 边界。
- 原因分析：
  - `runBlocking` 被用于把本应异步的数据存储读取“硬同步”到调用线程。
  - 这在提醒链路里尤其危险，因为它本来就跑在 receiver/service/activity 的时间敏感路径。
- 修复建议：
  - 把 `SignChecker` 改成纯函数，接收外部传入的 `periods`。
  - 调度层预先加载配置，再传给 scheduler，不要让工具类自己同步读 DataStore。

### 问题 11：`OverlayAlertService` 与后台拉起 `AlarmActivity` 的组合在 Android 14 以后不可靠，但代码没有做能力判定分层

- 风险等级：中
- 所在模块：Android 生命周期与系统限制
- 代码位置：
  - [AlarmService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/AlarmService.kt#L118)
  - [AlarmService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/AlarmService.kt#L180)
  - [MainActivity.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/MainActivity.kt#L438)
  - [AndroidManifest.xml](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/AndroidManifest.xml#L58)
- 触发条件：
  - Android 13/14+；
  - 后台启动 Activity 受限；
  - Full-screen intent 未授权或被系统压制；
  - 悬浮窗权限未授权。
- 实际影响：
  - 表面上“调了提醒”，实际上用户看不到任何前台强提醒界面；
  - 诊断信息只能记录失败，但没有替代交互策略。
- 原因分析：
  - 代码依赖“全屏通知 + 直接 startActivity + overlay 兜底”三件套，但没有真正的 capability matrix。
  - 缺权限时只是跳设置页，不是把提醒能力降级为一个系统级可见策略。
- 修复建议：
  - 建立设备能力矩阵：
    - 有 exact + full-screen + overlay；
    - 有 exact 但无 full-screen；
    - 无 exact 仅普通通知；
  - 每种能力组合要有明确的提醒 UX，不要靠 try-catch 碰运气。

### 问题 12：时间段变更会直接清空手动打卡数据，属于高冲击操作，但没有用户确认和迁移策略

- 风险等级：中
- 所在模块：时间段配置 / 手动打卡
- 代码位置：
  - [DakaViewModel.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/viewmodel/DakaViewModel.kt#L423)
  - [DakaViewModel.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/viewmodel/DakaViewModel.kt#L439)
  - [DakaViewModel.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/viewmodel/DakaViewModel.kt#L461)
  - [ManualSignManager.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/ManualSignManager.kt#L48)
- 触发条件：
  - 用户新增时段、删除时段、重置时段。
- 实际影响：
  - 当天已打卡记录直接清空；
  - 用户会感知为“我明明打过卡，怎么没了”。
- 原因分析：
  - 代码把时间段变更与手动记录重置强绑定，没有提示，也没有迁移。
  - 从工程角度这能避免 index 错位，但从产品角度是高破坏行为。
- 修复建议：
  - 至少增加强确认文案；
  - 更稳妥的做法是把手动记录绑定到稳定 ID，而不是绑定到可重排 index。

### 问题 13：月历视图展示的是“当前存储的下一次 occurrence”，不是完整重复规则展开

- 风险等级：中
- 所在模块：日程提醒 / 月历视图
- 代码位置：
  - [TemporaryReminderCard.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/ui/screen/TemporaryReminderCard.kt#L37)
  - [TemporaryReminderCard.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/ui/screen/TemporaryReminderCard.kt#L136)
- 触发条件：
  - 周重复提醒存在；
  - 用户查看未来月份月历。
- 实际影响：
  - 月历只显示当前持久化的那一个 `dateTime`；
  - 用户会误以为某个周重复提醒只存在一次。
- 原因分析：
  - UI 直接按 `reminder.dateTime` 聚合月份和日期，没有按重复规则做 occurrence 展开。
- 修复建议：
  - 月历视图层必须做 occurrence expansion；
  - 存储层保留规则，展示层按月份展开，不要直接拿单个 `dateTime` 充当日历真相。

### 问题 14：提醒系统缺少生产级测试，当前无法证明可靠性

- 风险等级：高
- 所在模块：测试体系
- 代码位置：
  - [ExampleUnitTest.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/test/java/com/example/dakav2/ExampleUnitTest.kt)
  - [ExampleInstrumentedTest.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/androidTest/java/com/example/dakav2/ExampleInstrumentedTest.kt)
- 触发条件：
  - 任意回归、重构、兼容性变更、权限变更。
- 实际影响：
  - 任何修复都可能再把提醒链路打坏；
  - 无法对“漏提醒/误提醒/周重复卡死/时段变更清空”等关键场景建立回归保障。
- 原因分析：
  - 项目没有单元测试、集成测试、Receiver/Alarm 逻辑测试、DataStore 状态迁移测试，也没有 UI 流程测试。
- 修复建议：
  - 至少补齐：
    - `TemporaryReminderStore` 状态迁移测试；
    - `ReminderGate` / `ReminderStateMachine` 单测；
    - 时间段增删改与 reindex 测试；
    - AlarmReceiver / Job / Worker 的去重协同测试；
    - 关键 Compose 交互测试。

## 3. 优先修复顺序

### P0（必须先修）

- 建立统一提醒状态机，收拢 `AlarmReceiver`、`DakaJobService`、`DakaWorker`、`DakaSyncAdapter` 的触发逻辑。
- 修复日程提醒“状态提前消费”问题，重做 `TemporaryReminderStore` 的 weekly / snooze / complete 状态流转。
- 明确模式边界，去掉“始终手动模式”的硬编码。
- 明确动态时段能力边界：要么全量支持动态时段，要么在自动模式下严格限制为 3 段。
- 修复 `OverlayAlertService` 前台服务启动错误。

### P1（重要）

- 重构状态存储，减少重复缓存和多源写入。
- 去掉关键路径上的 `runBlocking`。
- 重做关闭弹窗后的锁定策略，避免时段尾部漏提醒。
- 补充 Exact Alarm 权限缺失时的可靠降级方案。
- 为月历视图实现重复规则展开。

### P2（优化）

- 调整保活策略，减少双进程守护带来的系统对抗和不确定性。
- 完善诊断面板，让用户能清楚看到“当前提醒能力是否降级”。
- 优化 UI 文案和危险操作确认，例如“修改时间段会清空当天记录”。

## 4. 具体代码修改方向

### 4.1 统一提醒调度与决策

- 类：
  - [AlarmReceiver.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/receiver/AlarmReceiver.kt)
  - [DakaJobService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaJobService.kt)
  - [DakaWorker.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/DakaWorker.kt)
  - [DakaSyncAdapter.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/auth/DakaSyncAdapter.kt)
- 稳妥改法：
  - 新建一个统一的 `ReminderCoordinator`。
  - 所有入口只调用：`evaluate(periodId, source, now, currentState)`。
  - 只有 coordinator 能调用 `AlarmService.startAlarm()`。

### 4.2 重做日程提醒状态模型

- 类：
  - [TemporaryReminderStore.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/TemporaryReminderStore.kt)
  - [TemporaryReminderReceiver.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/receiver/TemporaryReminderReceiver.kt)
  - [AlarmActivity.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/ui/AlarmActivity.kt)
- 稳妥改法：
  - 把 `lastTriggeredAt` 改成更明确的字段，如 `alertState`、`occurrenceAt`、`handledAt`。
  - Receiver 触发时只置为 `ALERTING`。
  - `completeReminder()` 才推进 weekly occurrence。
  - `snoozeReminder()` 只改当前 occurrence 的 `nextAlertAt`。

### 4.3 把时间段从“可变 index”改为“稳定 ID”

- 类：
  - [TimePeriodSettings.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/TimePeriodSettings.kt)
  - [ManualSignManager.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/data/ManualSignManager.kt)
- 稳妥改法：
  - `PeriodConfig` 增加稳定 `id`；
  - 手动打卡记录按 `id` 关联，不按 `index` 关联；
  - `index` 只作为展示顺序，不作为持久化主键。

### 4.4 去掉关键路径同步阻塞

- 类：
  - [SignChecker.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/util/SignChecker.kt)
  - [ExactAlarmScheduler.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/util/ExactAlarmScheduler.kt)
- 稳妥改法：
  - `SignChecker` 变成纯计算工具；
  - `periods`、`interval` 从上层提前读好后传入；
  - scheduler 不要自行 `runBlocking` 读 DataStore。

### 4.5 修复悬浮窗兜底链路

- 类：
  - [OverlayAlertService.kt](/Users/fanzhedaozhidong/AndroidStudioProjects/dakaapp/app/src/main/java/com/example/dakav2/service/OverlayAlertService.kt)
- 稳妥改法：
  - 如果坚持 `startForegroundService()`，必须立即 `startForeground()`；
  - 更推荐改成普通 service 或直接在 `AlarmService` 内处理 overlay，减少一层服务。

### 4.6 必补测试

- 优先测试文件建议：
  - `TemporaryReminderStoreTest`
  - `ReminderCoordinatorTest`
  - `TimePeriodSettingsTest`
  - `ManualSignManagerTest`
  - `AlarmReceiverTest`
- 必测场景：
  - 周重复提醒触发后未处理；
  - 稍后提醒与原提醒冲突；
  - 用户关闭提醒后时段结束前是否还有最后一次补提醒；
  - 新增/删除/重排时间段后的提醒和打卡记录一致性；
  - Exact Alarm 权限缺失后的降级行为。

## 补充说明

本次是静态审计，没有跑真机，也没有验证厂商 ROM 行为。  
但仅从代码结构和状态设计看，**当前最该先做的不是继续堆提醒通道，而是先收敛状态与幂等**。否则通道越多，事故面越大。
