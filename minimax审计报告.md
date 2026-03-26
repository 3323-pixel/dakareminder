# 打卡提醒 App 代码审计报告

> 审计时间：2026-03-26
> 审计范围：Android Kotlin 打卡提醒 App
> 审计标准：事故风险审计（生产环境可靠性）

---

## 一、总体结论

### 这个项目当前最危险的 5 个问题

| 排名 | 问题 | 风险等级 | 事故可能性 |
|------|------|----------|------------|
| 1 | **多链路提醒同时触发导致重复弹窗** | 极高 | 高 |
| 2 | **时间段删除后索引错位导致打卡状态错乱** | 极高 | 高 |
| 3 | **Worker/Job/ExactAlarm 三链路状态不一致** | 高 | 中高 |
| 4 | **每日重置逻辑存在竞态条件导致漏提醒** | 高 | 中 |
| 5 | **每周重复日程提前推进逻辑错误** | 高 | 中 |

### 哪些问题会导致真实事故

1. **多链路提醒同时触发**：用户可能在短时间内收到多次打卡提醒弹窗，极其影响体验，严重时导致用户卸载
2. **时间段索引错位**：用户删除时间段后，原有的打卡记录可能被错误匹配到新时段，导致"已打卡仍提醒"或"未打卡不提醒"
3. **三链路状态不一致**：Worker、JobService、ExactAlarmScheduler 三条链路独立检查状态，可能出现 ExactAlarm 判断需要提醒，但 Worker 判断不需要的冲突

### 哪些问题是高概率出现的

1. **多链路同时触发**：每次时段开始时，ExactAlarm 触发提醒后，Worker 和 JobService 也会在后台独立检查，容易重复
2. **时间段修改后的状态残留**：用户修改或删除时间段后，旧打卡记录和缓存未完全清理
3. **手动打卡后仍提醒**：打卡状态写入与提醒门控检查存在时间窗口

---

## 二、详细问题清单

### 2.1 提醒链路可靠性问题

#### 问题 1：多链路提醒同时触发导致重复弹窗

- **风险等级**：极高
- **所属模块**：提醒链路（ExactAlarmScheduler + DakaWorker + DakaJobService）
- **触发条件**：任意一个打卡时段开始时
- **问题表现**：
  - 用户可能在 1-2 分钟内收到多次打卡提醒弹窗
  - 弹窗关闭后立即再次弹出
- **根因分析**：
  1. `ExactAlarmScheduler.scheduleAllAlarms()` 在时段开始时触发精确闹钟
  2. `DakaWorker` 每 15 分钟独立检查一次（`AppConstants.CHECK_INTERVAL_MINUTES = 15`）
  3. `DakaJobService` 也以相同间隔独立检查
  4. 三条链路各自调用 `AlarmService.startAlarm()`，没有互斥机制
  5. `ReminderGate` 的 60 秒锁定窗口在多条链路间可能不同步（`SignCacheManager` 和 `workerDataStore` 两个不同存储）
- **修复建议**：
  1. 建立统一的提醒触发器，只允许一条链路触发实际提醒
  2. 使用单一 `DataStore` 存储提醒状态，确保跨链路同步
  3. 在 `AlarmReceiver` 触发后，立即设置锁定标记，阻止 Worker/Job 重复触发

---

#### 问题 2：Worker 和 Job 重复实现相同的检查逻辑

- **风险等级**：高
- **所属模块**：提醒链路（DakaWorker + DakaJobService）
- **触发条件**：任意一个打卡时段内
- **问题表现**：
  - 两套独立的检查逻辑，行为可能不一致
  - 维护成本高，容易出现逻辑分歧
- **根因分析**：
  1. `DakaWorker.kt` 和 `DakaJobService.kt` 都实现了 `checkManualMode()` 方法
  2. 两者的锁定逻辑、记录检查逻辑几乎相同但有细微差异
  3. `Worker` 使用 `workerDataStore`，`Job` 使用 `jobDataStore`，状态不互通
- **修复建议**：
  1. 抽取公共的检查逻辑到独立工具类
  2. 统一使用一个 `DataStore` 存储状态
  3. 只保留一条后台检查链路（推荐保留 JobScheduler，Worker 作为备份）

---

#### 问题 3：时段内补提醒调度存在边界条件错误

- **风险等级**：中
- **所属模块**：ExactAlarmScheduler
- **触发条件**：时段中间的某个时间点
- **问题表现**：
  - 时段中间的重复提醒可能不触发
  - 或在时段结束后仍然触发
- **根因分析**：
  1. `scheduleNextFollowUpAlarm()` 方法检查 `periodEnd` 时使用的是 `LocalDateTime.of(LocalDate.now(), ...)`
  2. 如果当前时间已经是第二天（如凌晨 1 点检查前一天晚间的时段），会错误计算
  3. 没有处理跨天的情况
- **修复建议**：
  1. 使用 `LocalDate.now()` 获取当前日期，但要与 `LocalTime.now()` 的日期一致
  2. 增加对跨天时段的特殊处理逻辑

---

#### 问题 4：ReminderGate 门控逻辑分散且不一致

- **风险等级**：高
- **所属模块**：ReminderGate, SignCacheManager, AlarmReceiver
- **触发条件**：每次提醒触发前
- **问题表现**：
  - 同一分钟内可能触发多次提醒
  - 关闭弹窗后立即再次弹出
- **根因分析**：
  1. `ReminderGate` 使用 `SignCacheManager` (SharedPreferences) 存储锁定状态
  2. `AlarmReceiver` 和 `DakaWorker` 分别使用不同的 DataStore (`jobDataStore` vs `workerDataStore`)
  3. `last_notified_period` 和 `last_notified_time` 在多处重复存储，容易出现不一致
- **修复建议**：
  1. 统一使用一个存储位置（推荐 `SettingsRepository` 关联的 `dataStore`）
  2. 门控逻辑应该原子性检查和设置

---

### 2.2 手动打卡流程问题

#### 问题 5：时间段删除后索引错位导致打卡状态错乱

- **风险等级**：极高
- **所属模块**：TimePeriodSettings, ManualSignManager
- **触发条件**：用户删除某个时间段后
- **问题表现**：
  - 原有时段 1 的打卡记录，可能被错误匹配到新的时段 1
  - 已完成的打卡被错误地标记为未完成
  - 时段顺序变化后，`periodIndex` 对应关系完全改变
- **根因分析**：
  1. `TimePeriodSettings.removePeriodAndReindex()` 删除时段后重新分配 index
  2. `ManualSignManager` 使用固定 key (`period_${index}_completed`) 存储打卡状态
  3. 删除时段后，新时段复用旧 index，导致状态混淆
  4. `SignCacheManager` 也使用固定 index 存储，存在同样问题
- **修复建议**：
  1. 使用唯一标识符（如 UUID 或时段名称）而非索引来关联打卡记录
  2. 删除时段时，联动清理相关的打卡记录和缓存
  3. 或在删除时段时，将旧打卡记录标记为"已失效"

---

#### 问题 6：手动打卡后仍提醒（状态同步延迟）

- **风险等级**：高
- **所属模块**：ManualSignManager, AlarmReceiver, ReminderGate
- **触发条件**：用户点击打卡后短时间内
- **问题表现**：
  - 用户已完成打卡，但提醒仍然弹出
- **根因分析**：
  1. `ManualSignManager.recordSign()` 是 suspend 函数，在协程中执行
  2. 打卡状态写入 `manualSignDataStore`
  3. 但 `AlarmReceiver` 检查时可能使用的是另一个数据源（如缓存）
  4. `AlarmReceiver` 调用 `manualSignManager.getTodayRecords()` 检查状态
  5. 但在 `AlarmReceiver` 触发后立即执行 `ExactAlarmScheduler.scheduleNextFollowUpAlarm()`
  6. 时段内补提醒的调度发生在状态检查之前，导致即使当前检查通过，后续补提醒仍会触发
- **修复建议**：
  1. 打卡完成后立即更新所有相关缓存（SignCacheManager + DataStore）
  2. 考虑增加"刚打卡完成"的临时锁定窗口期
  3. 在调度补提醒前再次确认状态

---

#### 问题 7：打卡按钮时段判断与实际提醒时段不一致

- **风险等级**：中
- **所属模块**：ManualSignSection, TimePeriodUtils
- **触发条件**：用户在时段边界附近操作
- **问题表现**：
  - UI 显示"未到时段"但实际已到达打卡时间
  - 或 UI 显示"当前时段"但实际已过时段
- **根因分析**：
  1. `ManualSignSection` 使用 `TimePeriodUtils.isInTimeRange()` 判断
  2. 该方法解析 `record.timeRange` 字符串（如 "09:30-11:00"）
  3. 与 `SignChecker.getCurrentPeriod()` 的判断逻辑不完全一致
  4. `TimePeriodUtils` 使用字符串解析，`SignChecker` 使用时间对象比较
- **修复建议**：
  1. 统一使用 `SignChecker.TimePeriod.isActive()` 方法
  2. UI 层和业务层共用同一套时段判断逻辑

---

#### 问题 8：手动打卡验证码流程存在竞态

- **风险等级**：中
- **所属模块**：ManualSignSection, DakaViewModel
- **触发条件**：用户快速连续点击打卡
- **问题表现**：
  - 可能出现重复打卡
  - 状态显示异常
- **根因分析**：
  1. `requestManualSign()` 先显示确认弹窗，再在 `confirmManualSign()` 执行实际打卡
  2. 但 `confirmManualSign()` 之前虽然检查了 `isSubmittingSign` 标志
  3. 多线程场景下可能绕过检查
- **修复建议**：
  1. 在 `recordSign()` 方法内部再次检查是否已打卡
  2. 使用数据库事务保证原子性

---

### 2.3 时间段配置模块问题

#### 问题 9：时间段数量扩展后调度可能失效

- **风险等级**：中
- **所属模块**：TimePeriodSettings, ExactAlarmScheduler
- **触发条件**：用户添加第 4 或第 5 个时间段
- **问题表现**：
  - 新增时段可能不会触发提醒
  - 闹钟调度出现异常
- **根因分析**：
  1. `TimePeriodSettings` 支持最多 5 个时段（`MAX_PERIODS = 5`）
  2. `ExactAlarmScheduler` 的 requestCode 计算基于 `REQUEST_CODE_BASE + periodIndex`
  3. `SignChecker.getAllPeriods()` 返回的时段已经排序，但排序后 index 可能改变
  4. 默认时间段只有 3 个，自定义添加时 index 逻辑需要验证
- **修复建议**：
  1. 确保 index 与实际调度位置一致
  2. 增加边界测试用例

---

#### 问题 10：修改时间段后旧提醒未清理

- **风险等级**：中
- **所属模块**：TimePeriodSettings, ExactAlarmScheduler
- **触发条件**：用户修改时间段配置后
- **问题表现**：
  - 可能触发基于旧配置的提醒
  - 提醒时间与实际时段不匹配
- **根因分析**：
  1. `DakaViewModel.savePeriod()` 调用 `ExactAlarmScheduler.scheduleAllAlarms()`
  2. `scheduleAllAlarms()` 会先 `cancelAllAlarms()` 再重新调度
  3. 看起来已处理，但需要确认是否有残留
- **修复建议**：
  1. 在调度新闹钟前，确保完全取消旧闹钟
  2. 增加清理验证日志

---

### 2.4 日程提醒模块问题

#### 问题 11：每周重复日程提前推进逻辑错误

- **风险等级**：高
- **所属模块**：TemporaryReminderStore
- **触发条件**：每周重复日程触发后
- **问题表现**：
  - 可能提前推进到下一次，导致漏提醒
  - 或推进逻辑错误导致同一天多次提醒
- **根因分析**：
  1. `TemporaryReminder.advanceToNextWeekly()` 方法实现
  2. `nextOccurrenceFrom()` 的计算逻辑可能在边界日期出错
  3. 特别是跨月、跨年时，`plusWeeks(1)` 可能产生不符合预期的结果
- **修复建议**：
  1. 重写 `nextOccurrenceFrom()` 方法，增加完整的边界测试
  2. 确保推进后的时间在当前时间之后

---

#### 问题 12：完成本次功能未真正生效

- **风险等级**：高
- **所属模块**：TemporaryReminderStore, AlarmActivity
- **触发条件**：用户在日程提醒弹窗点击"完成本次"
- **问题表现**：
  - 点击后弹窗关闭，但可能再次触发提醒
- **根因分析**：
  1. `completeReminder()` 调用 `cancelReminder(id)` 取消闹钟
  2. 但如果是每周重复，应该推进到下一次而非直接移除
  3. 当前实现存在问题：`isWeekly()` 判断后的逻辑可能不完整
- **修复建议**：
  1. 明确"完成本次"的语义：对于单次是删除，对于每周是推进到下一周
  2. 确保推进后重新调度闹钟

---

#### 问题 13：稍后提醒状态管理混乱

- **风险等级**：中
- **所属模块**：TemporaryReminderStore
- **触发条件**：用户点击"稍后提醒"
- **问题表现**：
  - 稍后提醒的时间点可能不正确
  - 可能出现重复提醒
- **根因分析**：
  1. `snoozeReminder()` 设置 `snoozeUntil` 时间
  2. `getTriggerDateTime()` 优先返回 `snoozeUntil`
  3. 但 `onReminderTriggered()` 会清空 `snoozeUntil`
  4. 状态流转逻辑复杂，可能出现不一致
- **修复建议**：
  1. 简化状态机：只保留 `snoozeUntil`，触发后推进到下一个正常时间点
  2. 增加状态转换日志

---

### 2.5 状态管理一致性问题

#### 问题 14：多处 DataStore 和 SharedPreferences 混用

- **风险等级**：高
- **所属模块**：全局架构
- **触发条件**：任何状态读写场景
- **问题表现**：
  - 同一状态在多处存储，容易出现不一致
  - 排查问题困难
- **根因分析**：
  1. `SettingsRepository` 使用 `dataStore`
  2. `ManualSignManager` 使用 `manualSignDataStore`
  3. `SignCacheManager` 使用 `SharedPreferences`
  4. `TemporaryReminderStore` 使用 `tempReminderStore`
  5. `AlarmReceiver` 又使用 `jobDataStore`
- **修复建议**：
  1. 统一使用 DataStore，按功能模块划分 Store
  2. 避免使用 SharedPreferences

---

#### 问题 15：先修改状态后弹窗的顺序问题

- **风险等级**：中
- **所属模块**：AlarmReceiver
- **触发条件**：提醒触发时
- **问题表现**：
  - 状态已修改但弹窗失败，导致不一致
- **根因分析**：
  1. `AlarmReceiver.checkAndNotify()` 中：
     - 先调用 `ReminderGate.markTriggered()` 记录触发状态
     - 再调用 `AlarmService.startAlarm()` 启动服务
  2. 如果 `startAlarm()` 失败，状态已被修改
- **修复建议**：
  1. 使用事务性操作，确保状态修改和弹窗都成功
  2. 增加失败回滚机制

---

#### 问题 16：SignCacheManager 初始化可能遗漏

- **风险等级**：中
- **所属模块**：SignCacheManager
- **触发条件**：应用冷启动
- **问题表现**：
  - 某些路径可能未调用 `init(context)`
  - 导致 `IllegalStateException`
- **根因分析**：
  1. `SignCacheManager.init()` 需要手动调用
  2. `DakaViewModel.init()` 中有调用
  3. 但 `AlarmReceiver`、`DakaWorker` 等也需要调用
  4. 如果某些路径遗漏，会抛出异常
- **修复建议**：
  1. 改为惰性初始化或单例模式
  2. 在工具类方法入口增加空检查

---

### 2.6 Android 生命周期和系统兼容性问题

#### 问题 17：runBlocking 在主线程使用

- **风险等级**：中
- **所属模块**：多处
- **触发条件**：特定代码路径
- **问题表现**：
  - 可能导致 UI 卡顿
  - 严重时 ANR
- **根因分析**：
  1. `ExactAlarmScheduler.getCheckIntervalMinutes()` 使用 `runBlocking`
  2. `BootReceiver` 修复了这个问题（使用 `goAsync` + coroutine）
  3. 但其他地方可能仍有
- **修复建议**：
  1. 全面搜索 `runBlocking`，改为协程方式
  2. 对于必须在主线程获取的设置，考虑缓存

---

#### 问题 18：JobScheduler 最小间隔限制

- **风险等级**：低
- **所属模块**：DakaJobService
- **触发条件**：用户设置检查间隔小于 15 分钟
- **问题表现**：
  - Android JobScheduler 要求最小间隔 15 分钟
  - 小于此值的设置会被忽略
- **根因分析**：
  1. `DakaJobService.scheduleJob()` 中有处理：
     ```kotlin
     val jobInfo = if (USE_ONE_OFF_SCHEDULING && JOB_INTERVAL_MINUTES < 15) {
         builder.setMinimumLatency(intervalMillis).setOverrideDeadline(intervalMillis).build()
     } else {
         builder.setPeriodic(intervalMillis).build()
     }
     ```
  2. 但 `USE_ONE_OFF_SCHEDULING = false`，意味着不会使用 One-off 调度
- **修复建议**：
  1. 当间隔小于 15 分钟时，强制使用 One-off 调度
  2. 或通过精确闹钟作为主要提醒手段，Job 作为备份

---

#### 问题 19：Android 12+ 精确闹钟权限处理不完整

- **风险等级**：中
- **所属模块**：ExactAlarmScheduler
- **触发条件**：Android 12+ 设备
- **问题表现**：
  - 用户未授权时，提醒完全不触发
  - 没有引导用户授权的清晰路径
- **根因分析**：
  1. `scheduleAllAlarms()` 检查了权限但只打印日志
  2. 没有引导用户跳转到系统设置授权
- **修复建议**：
  1. 增加权限检查和引导 UI
  2. 提供 fallback 方案（如使用 inexact alarm）

---

#### 问题 20：守护进程可靠性存疑

- **风险等级**：中
- **所属模块**：GuardService, KeepAliveService
- **触发条件**：系统清理内存
- **问题表现**：
  - 守护进程可能无法真正阻止系统杀进程
  - Android 8+ 后台服务限制严格
- **根因分析**：
  1. 使用 `START_STICKY` 和前台服务
  2. 但系统强杀后可能无法自动重启
  3. 双进程守护在现代 Android 版本上效果有限
- **修复建议**：
  1. 依赖系统闹钟作为主要提醒手段，而非守护进程
  2. 守护进程仅作为辅助，确保闹钟触发后能启动服务

---

### 2.7 架构和可维护性问题

#### 问题 21：提醒逻辑分散在多个类中

- **风险等级**：中
- **所属模块**：全局架构
- **触发条件**：维护和扩展时
- **问题表现**：
  - 排查问题困难
  - 容易出现逻辑不一致
- **根因分析**：
  1. 提醒触发逻辑分散在：
     - `ExactAlarmScheduler` - 调度
     - `AlarmReceiver` - 接收
     - `DakaWorker` - 备份检查
     - `DakaJobService` - 备份检查
     - `AlarmService` - 执行
  2. 每处都有类似的检查逻辑
- **修复建议**：
  1. 抽取统一的"提醒决策器"类
  2. 所有链路都通过该决策器判断是否需要提醒

---

#### 问题 22：多处重复的检查逻辑

- **风险等级**：低
- **所属模块**：多处
- **触发条件**：代码维护时
- **问题表现**：
  - 修改一处可能遗漏另一处
  - 测试成本高
- **根因分析**：
  1. `SignChecker.getCurrentPeriod()` 在多处调用
  2. 时段判断逻辑有多个版本
- **修复建议**：
  1. 使用单一的时段判断入口
  2. 增加单元测试覆盖

---

## 三、优先级排序

### P0：必须立即修复（会导致事故）

| 优先级 | 问题编号 | 问题描述 |
|--------|----------|----------|
| P0 | 问题 1 | 多链路提醒同时触发导致重复弹窗 |
| P0 | 问题 5 | 时间段删除后索引错位导致打卡状态错乱 |
| P0 | 问题 6 | 手动打卡后仍提醒（状态同步延迟） |

### P1：应尽快修复（高概率出现）

| 优先级 | 问题编号 | 问题描述 |
|--------|----------|----------|
| P1 | 问题 2 | Worker 和 Job 重复实现相同的检查逻辑 |
| P1 | 问题 4 | ReminderGate 门控逻辑分散且不一致 |
| P1 | 问题 11 | 每周重复日程提前推进逻辑错误 |
| P1 | 问题 12 | 完成本次功能未真正生效 |
| P1 | 问题 14 | 多处 DataStore 和 SharedPreferences 混用 |

### P2：优化建议（改进体验）

| 优先级 | 问题编号 | 问题描述 |
|--------|----------|----------|
| P2 | 问题 3 | 时段内补提醒调度存在边界条件错误 |
| P2 | 问题 7 | 打卡按钮时段判断与实际提醒时段不一致 |
| P2 | 问题 8 | 手动打卡验证码流程存在竞态 |
| P2 | 问题 9 | 时间段数量扩展后调度可能失效 |
| P2 | 问题 10 | 修改时间段后旧提醒未清理 |
| P2 | 问题 13 | 稍后提醒状态管理混乱 |
| P2 | 问题 15 | 先修改状态后弹窗的顺序问题 |
| P2 | 问题 16 | SignCacheManager 初始化可能遗漏 |
| P2 | 问题 17 | runBlocking 在主线程使用 |
| P2 | 问题 18 | JobScheduler 最小间隔限制 |
| P2 | 问题 19 | Android 12+ 精确闹钟权限处理不完整 |
| P2 | 问题 20 | 守护进程可靠性存疑 |
| P2 | 问题 21 | 提醒逻辑分散在多个类中 |
| P2 | 问题 22 | 多处重复的检查逻辑 |

---

## 四、代码级建议

### 4.1 核心类修改建议

#### 1. 建议统一入口：`ReminderDecisionMaker`

**当前问题**：检查是否需要提醒的逻辑分散在 `AlarmReceiver`、`DakaWorker`、`DakaJobService` 中。

**建议修改**：
```kotlin
// 新建 ReminderDecisionMaker.kt
object ReminderDecisionMaker {
    suspend fun shouldRemind(context: Context, source: String): RemindDecision {
        // 1. 检查当前是否在打卡时段
        // 2. 检查是否已打卡
        // 3. 检查门控锁定
        // 4. 检查是否同一天内已提醒过
        // 返回统一的决策结果
    }
    
    data class RemindDecision(
        val shouldRemind: Boolean,
        val reason: String,
        val periodIndex: Int,
        val isManualMode: Boolean
    )
}
```

#### 2. 建议统一存储：`UnifiedStateStore`

**当前问题**：状态分散在 5 个不同的存储中。

**建议修改**：
```kotlin
// 新建 UnifiedStateStore.kt
class UnifiedStateStore(private val context: Context) {
    private val dataStore = context.dataStore
    
    suspend fun recordSign(periodIndex: Int) { ... }
    suspend fun shouldBlockReminder(): Pair<Boolean, String> { ... }
    suspend fun markReminderTriggered(periodIndex: Int) { ... }
    // 所有状态操作统一入口
}
```

#### 3. 时间段索引问题修复：`TimePeriodSettings`

**位置**：`TimePeriodSettings.kt:removePeriodAndReindex()`

**建议修改**：
```kotlin
suspend fun removePeriodAndReindex(targetIndex: Int) {
    // 当前：直接删除并重排 index
    // 问题：旧打卡记录会错配到新 index
    
    // 修复方案 1：删除时同步清理相关打卡记录
    ManualSignManager(context).clearPeriodRecords(targetIndex)
    SignCacheManager.clearPeriodCache(targetIndex)
    
    // 修复方案 2：使用唯一 ID 而非 index
    // 推荐方案 2，但需要较大改动
}
```

#### 4. 多链路互斥：`AlarmReceiver`

**位置**：`AlarmReceiver.kt:checkAndNotify()`

**建议修改**：
```kotlin
private suspend fun checkAndNotify(context: Context, periodIndex: Int) {
    // 当前：三条链路各自判断
    // 修复：先尝试获取"提醒锁"
    
    val lockAcquired = tryAcquireReminderLock(context, periodIndex)
    if (!lockAcquired) {
        println("[AlarmReceiver] 已有其他链路处理，跳过")
        return
    }
    
    try {
        // 执行原有逻辑
    } finally {
        // 在特定条件下释放锁
    }
}
```

### 4.2 关键函数清单

| 文件 | 函数 | 当前问题 | 建议 |
|------|------|----------|------|
| `ExactAlarmScheduler.kt` | `scheduleAlarm()` | 跨天边界问题 | 增加跨天判断 |
| `ExactAlarmScheduler.kt` | `scheduleNextFollowUpAlarm()` | periodEnd 计算错误 | 修复日期计算 |
| `AlarmReceiver.kt` | `checkAndNotify()` | 多链路无互斥 | 增加锁机制 |
| `ManualSignManager.kt` | `recordSign()` | 完成后未同步缓存 | 增加缓存同步 |
| `TimePeriodSettings.kt` | `removePeriodAndReindex()` | 索引错位 | 清理相关状态 |
| `TemporaryReminderStore.kt` | `advanceToNextWeekly()` | 跨月计算错误 | 重写算法 |
| `TemporaryReminderStore.kt` | `completeReminder()` | 每周处理不完整 | 明确语义 |
| `ReminderGate.kt` | `shouldBlock()` | 多存储不同步 | 统一存储 |

---

## 五、因果关系分析

### 问题链 1：多链路触发 → 重复弹窗 → 用户卸载

1. **根因**：`AlarmReceiver`、`DakaWorker`、`DakaJobService` 各自独立判断是否提醒
2. **触发**：任何打卡时段开始时，三条链路可能同时触发
3. **放大**：每条链路的锁定逻辑使用不同存储，互相不知道对方已触发
4. **结果**：用户在短时间内看到多次弹窗，体验极差

### 问题链 2：时间段修改 → 索引错位 → 状态混乱

1. **根因**：打卡状态用 index 关联时间段
2. **触发**：用户删除或重排时间段
3. **放大**：打卡记录和缓存未清理
4. **结果**：已打卡显示未打卡，或反之

### 问题链 3：存储分散 → 状态不一致 → 漏提醒/多提醒

1. **根因**：5 个不同的存储位置
2. **触发**：任意状态修改路径
3. **放大**：某些路径更新部分存储，某些路径不更新
4. **结果**：不同链路看到不同状态，导致不可预测行为

---

## 六、测试建议

### 6.1 关键场景测试用例

| 场景 | 预期行为 | 当前风险 |
|------|----------|----------|
| 时段开始时三条链路同时触发 | 只弹窗一次 | 可能弹窗多次 |
| 打卡完成后立即到时段结束 | 不再提醒 | 可能仍提醒 |
| 删除中间时段后查看打卡记录 | 状态正确对应 | 可能错乱 |
| 跨月第一周的每周重复日程 | 正确推进 | 可能漏提醒 |
| Android 12+ 未授权精确闹钟 | 优雅降级 | 可能完全不提醒 |

### 6.2 建议增加的测试

1. **并发测试**：模拟多条链路同时触发
2. **状态一致性测试**：各种状态修改路径后，验证所有存储一致
3. **边界测试**：时段边界、跨天、跨月、跨年
4. **权限测试**：各种权限状态下的行为

---

## 总结

这个项目的核心价值是"提醒不漏、误提醒少"，但当前实现存在多个可能导致这一目标失败的设计缺陷。最紧迫的是修复多链路同时触发和时间段索引错位问题，这两个问题会导致严重的用户体验问题。在修复这些问题后，应逐步统一状态管理，简化提醒决策逻辑，才能达到生产环境的稳定性要求。
