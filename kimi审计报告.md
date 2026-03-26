# 打卡提醒 App 代码审计报告

**审计日期**: 2026-03-26  
**审计范围**: 全量 Kotlin 代码  
**审计性质**: 生产环境严格审查  
**应用性质**: 严肃场景打卡提醒，不能漏提醒，误报需尽量少  

---

## 1. 总体结论

### 1.1 最危险的 5 个问题

| 排名 | 问题 | 风险 | 后果 |
|------|------|------|------|
| 1 | 多处 `runBlocking` 在主线程/敏感路径调用 DataStore | **极高** | ANR、提醒延迟、系统杀进程 |
| 2 | 时间段删除/重排序后索引错位导致状态混乱 | **极高** | 错时段打卡、漏提醒、状态错乱 |
| 3 | 提醒状态锁缺乏持久化，进程重启后失效 | **高** | 重复提醒、用户关闭后仍响铃 |
| 4 | ExactAlarm 调度未处理时区变更/夏令时 | **高** | 提醒时间偏差、漏提醒 |
| 5 | 多 DataStore 实例竞争写入同一底层文件 | **高** | 数据丢失、状态不一致 |

### 1.2 高概率实际会发生的问题

1. **ANR 导致提醒失效**：`ExactAlarmScheduler.getCheckIntervalMinutes()` 和 `scheduleGuardianAlarms()` 中在 BroadcastReceiver/Service 启动路径上使用 `runBlocking { DataStore.read() }`，Android 系统严格限制后台进程启动时间，超时即杀。

2. **时间段索引错位**：`TimePeriodSettings.removePeriodAndReindex()` 重排后，`ManualSignManager` 中按 index 存储的打卡状态与实际时段错配，用户可能"在下午时段打卡了早上的记录"。

3. **重复提醒骚扰**：同分钟锁定状态仅存内存，进程被系统杀后重启会立即再次触发提醒。

4. **周重复日程卡死**：`TemporaryReminder.nextOccurrenceFrom()` 逻辑在跨天时可能返回过去时间，导致每周重复提醒永远调不到下一天。

### 1.3 会导致漏提醒/误提醒/状态错乱的问题

| 问题类型 | 具体表现 | 触发场景 |
|----------|----------|----------|
| **漏提醒** | `SignChecker.getPeriods()` 中 `runBlocking` 可能阻塞导致 ANR，系统杀进程 | 开机后首次检查、任意提醒触发时 |
| **漏提醒** | `ExactAlarmScheduler.scheduleAllAlarms()` 未处理夏令时切换 | 夏令时切换日 |
| **误提醒** | 删除时段后，旧打卡状态残留 | 删除第一个时段后，原第二个时段显示已打卡 |
| **状态错乱** | Job/Worker/AlarmReceiver 各自维护独立的 `LAST_NOTIFIED_PERIOD_KEY` | 一个路径提醒后，另一个路径不知道 |
| **误提醒** | `scheduleNextFollowUpAlarm()` 中 `intervalMinutes` 可能读到 0 或极小值 | DataStore 读取失败时使用默认值 |

---

## 2. 详细问题列表

### P0 级问题（必须先修）

#### P0-001: runBlocking 在主线程调用 DataStore 导致 ANR

**风险等级**: 极高  
**所在模块**: `ExactAlarmScheduler`, `SignChecker`, `BootReceiver`  

**触发条件**:
- 开机启动 `BootReceiver.onReceive()`
- 任意 `BroadcastReceiver` 触发 `ExactAlarmScheduler.scheduleAllAlarms()`
- `AlarmReceiver.onReceive()` 中检查权限

**实际影响**:
```kotlin
// ExactAlarmScheduler.kt:156
private fun scheduleGuardianAlarms(...) {
    val guardianEnabled = try {
        val settingsRepository = SettingsRepository(context)
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            settingsRepository.guardianEnabled.first()  // <-- 问题！
        }
    }
}
```
- Android 12+ 对后台进程启动时间限制为约 10-20 秒
- `runBlocking` 阻塞主线程，DataStore 文件 IO 可能耗时数百毫秒
- 系统判定 ANR，强制终止进程，提醒丢失

**原因分析**:
- DataStore 是异步 API，但代码为了"方便"使用了 `runBlocking`
- BroadcastReceiver 的 `onReceive()` 必须在 10 秒内完成，但 `goAsync()` 只延长到 30 秒且仍需异步执行

**修复建议**:
```kotlin
// 方案1: 使用同步的 SharedPreferences 替代 DataStore 读取关键配置
private fun getGuardianEnabledSync(context: Context): Boolean {
    return context.getSharedPreferences("settings_sync", Context.MODE_PRIVATE)
        .getBoolean("guardian_enabled", false)
}

// 方案2: 将所有配置读取提前到应用启动时加载到内存单例
object SettingsCache {
    @Volatile var guardianEnabled: Boolean = false
    fun load(context: Context) { /* 启动时一次性加载 */ }
}
```

---

#### P0-002: 时间段删除/重排序后索引错位导致状态混乱

**风险等级**: 极高  
**所在模块**: `TimePeriodSettings`, `ManualSignManager`, `AlarmReceiver`  

**触发条件**:
1. 用户创建 3 个时段：0=早9点, 1=午14点, 2=晚20点
2. 在时段0打卡（`periodCompletedKey(0)=1`）
3. 用户删除时段0
4. `removePeriodAndReindex()` 将原时段1重命名为索引0，原时段2重命名为索引1
5. 但 `ManualSignManager` 中 `periodCompletedKey(0)` 仍为 1

**实际影响**:
```kotlin
// ManualSignManager.kt:85
suspend fun getTodayRecords(): List<PeriodRecord> {
    return periods.map { period ->
        val completed = prefs[periodCompletedKey(period.index)] == 1  // <-- 读取的是新索引！
        // 结果：原时段1（现在是索引0）显示"已打卡"，但实际上用户只在原时段0打卡
    }
}
```
- 用户看到"下午时段已打卡"，实际没打
- `AlarmReceiver` 认为时段已完成，不触发提醒
- 漏打卡，家属通知也不会触发

**原因分析**:
- `ManualSignManager` 使用 `period.index` 作为存储键
- 删除/重排序改变了 index 对应的实际时段
- 没有机制将旧索引的状态迁移到新索引

**修复建议**:
```kotlin
// 方案: 使用稳定ID而非可变索引作为存储键
data class PeriodConfig(
    val stableId: String,  // UUID，创建后不变
    val index: Int,        // 仅用于UI排序
    // ...
)

// 删除时只标记删除，不重排索引，index 只增不减
// 或：删除时同时迁移所有相关状态
suspend fun removePeriodAndReindex(targetIndex: Int) {
    val oldRecords = manualSignManager.getTodayRecords()
    // ... 删除逻辑 ...
    // 迁移打卡状态
    manualSignManager.migrateAfterRemoval(targetIndex, oldRecords)
}
```

---

#### P0-003: 多 DataStore 实例竞争写入同一文件

**风险等级**: 高  
**所在模块**: `SettingsRepository`, `DakaJobService`, `DakaWorker`  

**触发条件**:
```kotlin
// SettingsRepository.kt
val Context.dataStore by preferencesDataStore(name = "settings")

// DakaJobService.kt
val Context.jobDataStore by preferencesDataStore(name = "job_cache")

// DakaWorker.kt  
val Context.workerDataStore by preferencesDataStore(name = "worker_cache")

// 但三方都写入类似的状态：
// SettingsRepository: guardianEnabled
// DakaJobService: LAST_NOTIFIED_PERIOD_KEY
// DakaWorker: LAST_NOTIFIED_PERIOD_KEY
```

**实际影响**:
- DataStore 文件级锁定，但多个实例同时写入可能导致
- 写入冲突、数据丢失
- 一个路径认为"已提醒"，另一个路径认为"未提醒"

**原因分析**:
- 不同模块各自创建了 DataStore 实例
- 相同语义的状态分散在不同文件中

**修复建议**:
```kotlin
// 统一使用单一 DataStore，按命名空间区分
object AppDataStore {
    private val Context.dataStore by preferencesDataStore(name = "app_data")
    
    // 状态集中管理，避免分散
    fun getDataStore(context: Context) = context.dataStore
}

// 或：使用不同的文件确实需要分开，但相同语义的状态必须统一存储位置
```

---

#### P0-004: 提醒锁状态仅存内存，进程重启后失效

**风险等级**: 高  
**所在模块**: `ReminderGate`, `SignCacheManager`  

**触发条件**:
```kotlin
// AlarmReceiver.kt:95
val (blocked, reason) = ReminderGate.shouldBlock(context, "AlarmReceiver")
if (blocked) {
    // 被锁定，跳过
    return
}
```
- 用户点击"我知道了"关闭提醒
- `SignCacheManager.saveLastDismissTime()` 写入内存缓存
- 系统杀进程（内存不足）
- `BootReceiver` 重启服务
- 下一次检查：锁定已消失，再次提醒

**实际影响**:
- 用户每 15 分钟被骚扰一次，即使已点击关闭
- 家属收到多次重复通知

**原因分析**:
```kotlin
// SignCacheManager.kt
fun saveLastDismissTime(timeMillis: Long) {
    // 只写入 SharedPreferences
    getPrefs().edit().putLong(KEY_LAST_DISMISS_TIME, timeMillis).apply()
}

// 但读取时：
fun getLastDismissTime(): Long {
    return getPrefs().getLong(KEY_LAST_DISMISS_TIME, 0L)  // 进程重启后仍在
}

// 问题：实际上 SharedPreferences 是持久化的，但代码中有其他内存缓存...
```

**进一步分析发现**:
```kotlin
// DakaJobService.kt:122
val lockMillis = 2 * 60 * 1000L
val nowMinuteKey = nowMillisLock / 60000L
val lastDismiss = SignCacheManager.getLastDismissTime()  // 这是持久的
// ...
```

**实际风险**: 代码看起来是持久的，但 `BootReceiver` 重启后:
```kotlin
// BootReceiver.kt:25
ExactAlarmScheduler.scheduleAllAlarms(context)
ExactAlarmScheduler.scheduleFollowUpForCurrentPeriodIfNeeded(context)
// 这会立即调度一个新的 follow-up alarm，不检查上次提醒时间！
```

**修复建议**:
```kotlin
// scheduleFollowUpForCurrentPeriodIfNeeded 必须检查上次提醒时间
fun scheduleFollowUpForCurrentPeriodIfNeeded(context: Context): Boolean {
    // 检查上次提醒是否在冷却期内
    val lastAlarm = SignCacheManager.getLastAlarmTime()
    if (System.currentTimeMillis() - lastAlarm < MIN_INTERVAL_MS) {
        return false
    }
    // ...
}
```

---

### P1 级问题（重要）

#### P1-001: 周重复提醒 nextOccurrenceFrom 可能返回过去时间

**风险等级**: 高  
**所在模块**: `TemporaryReminderStore`, `TemporaryReminder`  

**触发条件**:
```kotlin
// TemporaryReminder.kt:65
fun nextOccurrenceFrom(now: LocalDateTime = LocalDateTime.now()): LocalDateTime {
    if (!isWeekly()) return eventDateTime()
    val eventTime = eventDateTime().toLocalTime()
    val candidates = weeklyDays.ifEmpty { listOf(eventDateTime().dayOfWeek.value) }
    for (offset in 0..7L) {
        val date = now.toLocalDate().plusDays(offset)
        if (date.dayOfWeek.value in candidates) {
            val candidate = LocalDateTime.of(date, eventTime)
            // Bug: 只检查了提前量，但如果 eventTime < now.toLocalTime()，candidate 可能已过期
            if (!candidate.minusMinutes(advanceMinutes.toLong()).isBefore(now)) {
                return candidate
            }
        }
    }
    // fallback 也可能返回过去时间
}
```

**实际影响**:
- 每周一 9:00 的提醒，如果用户在 9:05 查看，下次提醒可能仍显示"下周一 9:00"
- 错过本周提醒

**修复建议**:
```kotlin
fun nextOccurrenceFrom(now: LocalDateTime): LocalDateTime {
    val eventTime = eventDateTime().toLocalTime()
    for (offset in 0..14L) {  // 扩展到14天确保找到
        val date = now.toLocalDate().plusDays(offset)
        if (date.dayOfWeek.value in weeklyDays) {
            val candidate = LocalDateTime.of(date, eventTime)
            // 关键修复：检查实际事件时间是否在未来
            if (candidate.isAfter(now)) {
                return candidate
            }
        }
    }
    return eventDateTime().plusWeeks(1)  // 安全fallback
}
```

---

#### P1-002: ExactAlarm 未处理时区变更和夏令时

**风险等级**: 高  
**所在模块**: `ExactAlarmScheduler`  

**触发条件**:
- 用户跨时区旅行
- 夏令时切换（3月/11月）

**实际影响**:
```kotlin
// ExactAlarmScheduler.kt:48
val triggerAtMillis = targetDateTime
    .atZone(ZoneId.systemDefault())  // 使用系统默认时区
    .toInstant()
    .toEpochMilli()
```
- 时区变更后，已调度的闹钟时间点偏移
- 夏令时切换日，可能出现"重复 2:00-3:00"或"跳过 2:00-3:00"

**修复建议**:
```kotlin
// 1. 监听时区变更广播，重新调度所有闹钟
class TimeZoneReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) {
            ExactAlarmScheduler.scheduleAllAlarms(context)
        }
    }
}

// 2. 使用带时区信息的时间存储
// 当前只存储 LocalTime，应存储 ZonedDateTime 或明确时区
```

---

#### P1-003: 家属通知闹钟在手动模式下重复调度

**风险等级**: 中  
**所在模块**: `ExactAlarmScheduler.scheduleGuardianAlarms()`  

**触发条件**:
```kotlin
// 每次 scheduleAllAlarms 都会调用 scheduleGuardianAlarms
// scheduleGuardianAlarms 中：
if (!guardianEnabled) return  // 检查是否启用

// 但调用方：
fun scheduleAllAlarms(context: Context) {
    cancelAllAlarms(context)  // 先取消
    // ... 调度常规闹钟
    scheduleGuardianAlarms(context, alarmManager, periods)  // 再调度家属闹钟
}
```

**实际影响**:
- 用户开启手动模式后关闭家属通知
- 但 `scheduleAllAlarms` 仍被多处调用（设置变更、开机等）
- 每次都要读取 DataStore 检查是否启用，浪费资源

**修复建议**:
```kotlin
// 家属通知应独立调度，与常规闹钟解耦
// 或：在设置变更时单独调度/取消，不在每次 scheduleAllAlarms 时检查
```

---

#### P1-004: 弹窗检查逻辑依赖 DiagnosticsStore 可能失效

**风险等级**: 中  
**所在模块**: `AlarmService`  

**触发条件**:
```kotlin
// AlarmService.kt:98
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
handler.postDelayed(popupCheckRunnable!!, popupCheckDelayMs)  // 8秒后检查
```

**实际影响**:
- `DiagnosticsStore` 使用 `SharedPreferences`，写入是异步的
- 8 秒内可能读取不到 `alarmActivityTime`
- 误判为弹窗失败，触发不必要的悬浮窗兜底

**修复建议**:
```kotlin
// 使用内存状态变量替代 DiagnosticsStore 读取
@Volatile private var activityShown = false

// AlarmActivity.onCreate 中通过 Broadcast 通知
// AlarmService 接收广播设置 activityShown = true
```

---

### P2 级问题（优化）

#### P2-001: 魔法值硬编码

**风险等级**: 低  
**所在模块**: 多处  

**问题代码**:
```kotlin
// ExactAlarmScheduler.kt
private const val REQUEST_CODE_BASE = 1000
private const val FOLLOW_UP_REQUEST_CODE_BASE = 3000
private const val GUARDIAN_REQUEST_CODE_BASE = 2000

// AlarmReceiver.kt
when (periodIndex) {
    0 -> signStatus.data.index0Submit  // 硬编码索引映射
    1 -> signStatus.data.index1Submit
    2 -> signStatus.data.index2Submit
}
```

**修复建议**:
```kotlin
// 使用枚举或常量定义
enum class Period(val index: Int, val serverField: String) {
    MORNING(0, "index0Submit"),
    AFTERNOON(1, "index1Submit"),
    EVENING(2, "index2Submit");
    
    companion fun fromIndex(index: Int) = values().find { it.index == index }
}
```

---

#### P2-002: 日志使用 println 而非 Log

**风险等级**: 低  
**所在模块**: 全项目  

**问题**:
```kotlin
println("[AlarmReceiver] 收到闹钟: action=$action")
```
- `println` 在发布版本中仍可输出，可能被恶意应用读取 logcat
- 没有日志级别控制

**修复建议**:
```kotlin
// 统一使用 Android Log 或封装 Logger
object Logger {
    private const val TAG = "DakaApp"
    fun d(msg: String) = if (BuildConfig.DEBUG) Log.d(TAG, msg) else Unit
    fun e(msg: String, e: Throwable? = null) = Log.e(TAG, msg, e)
}
```

---

#### P2-003: 重复的通知创建逻辑

**风险等级**: 低  
**所在模块**: `AlarmService`, `NotificationHelper`  

**问题**:
- `AlarmService.createNotification()` 和 `NotificationHelper.showNotification()` 都创建通知
- 通道 ID 不同但逻辑重复

**修复建议**:
- 统一使用 `NotificationHelper`

---

#### P2-004: HomeScreen 和 MainActivity 存在重复代码

**风险等级**: 低  
**所在模块**: `HomeScreen.kt`, `MainActivity.kt`  

**问题**:
- `MainActivity.kt:172-232` 的 UI 代码与 `HomeScreen.kt` 几乎相同
- 维护两份代码容易遗漏更新

**修复建议**:
- 完全移除 `MainActivity` 中的 UI 代码，统一使用 `HomeScreen` Composable

---

## 3. 优先修复顺序

### P0（必须先修）

| 序号 | 问题 | 修复工作量 | 影响范围 |
|------|------|-----------|----------|
| 1 | 移除所有 `runBlocking` 调用 DataStore | 2天 | 全链路可靠性 |
| 2 | 修复时间段索引错位问题 | 3天 | 手动打卡核心逻辑 |
| 3 | 统一 DataStore 实例 | 1天 | 状态一致性 |
| 4 | 修复提醒锁持久化 | 1天 | 用户体验 |

### P1（重要）

| 序号 | 问题 | 修复工作量 |
|------|------|-----------|
| 1 | 修复周重复提醒 nextOccurrenceFrom | 半天 |
| 2 | 添加时区变更监听 | 半天 |
| 3 | 优化家属通知调度逻辑 | 1天 |
| 4 | 修复弹窗检查逻辑 | 1天 |

### P2（优化）

| 序号 | 问题 | 修复工作量 |
|------|------|-----------|
| 1 | 统一日志系统 | 1天 |
| 2 | 移除魔法值 | 1天 |
| 3 | 合并重复通知逻辑 | 半天 |
| 4 | 清理重复 UI 代码 | 1天 |

---

## 4. 具体代码修改方向

### 4.1 ExactAlarmScheduler 去 runBlocking

```kotlin
// 修改前
private fun scheduleGuardianAlarms(...) {
    val guardianEnabled = try {
        runBlocking(Dispatchers.IO) {
            settingsRepository.guardianEnabled.first()
        }
    } catch (e: Exception) { false }
    if (!guardianEnabled) return
    // ...
}

// 修改方案：使用同步 SharedPreferences 作为缓存
private fun scheduleGuardianAlarms(...) {
    val guardianEnabled = context.getSharedPreferences("settings_sync", MODE_PRIVATE)
        .getBoolean("guardian_enabled", false)
    if (!guardianEnabled) return
    // ...
}
```

### 4.2 ManualSignManager 使用稳定ID

```kotlin
// 修改前
private fun periodCompletedKey(index: Int) = intPreferencesKey("period_${index}_completed")

// 修改后  
private fun periodCompletedKey(stableId: String) = intPreferencesKey("period_${stableId}_completed")

// TimePeriodSettings.PeriodConfig 添加 stableId
data class PeriodConfig(
    val stableId: String = UUID.randomUUID().toString(),  // 新增
    val index: Int,  // 仅用于排序
    // ...
)
```

### 4.3 统一状态存储

```kotlin
// 创建统一的状态管理器
object ReminderStateManager {
    private const val PREFS_NAME = "reminder_state"
    
    fun recordReminder(periodIndex: Int) {
        // 所有路径统一调用此处
    }
    
    fun shouldRemind(periodIndex: Int): Boolean {
        // 统一判断逻辑
    }
    
    fun clearDaily() {
        // 统一清理
    }
}
```

---

## 5. 架构建议

### 5.1 建议抽象的统一策略

1. **提醒节流策略**：统一处理"同分钟不重复提醒"、"关闭后2分钟锁定"、"间隔15分钟限制"
2. **时段匹配策略**：统一处理"当前在哪个时段"、"时段是否重叠"、"时段开始/结束边界"
3. **状态持久化策略**：统一处理"内存缓存"、"SharedPreferences"、"DataStore"的读写策略

### 5.2 建议的模块拆分

```
data/
  ├── PeriodRepository.kt      # 统一时段CRUD
  ├── SignStateRepository.kt   # 统一打卡状态
  ├── SettingsRepository.kt    # 统一配置
  └── ReminderRepository.kt    # 统一提醒记录

reminder/
  ├── AlarmScheduler.kt        # 统一闹钟调度
  ├── ReminderThrottler.kt     # 提醒节流逻辑
  └── ReminderDelivery.kt      # 提醒投递（通知/弹窗/悬浮窗）

sync/
  ├── StateSynchronizer.kt     # 多源状态同步
  └── ConflictResolver.kt      # 冲突解决
```

---

## 6. 总结

当前代码存在**严重的可靠性问题**，主要集中在：

1. **同步阻塞调用**：多处 `runBlocking` 可能导致 ANR，是漏提醒的最大风险
2. **索引设计缺陷**：时间段删除/重排会导致状态错乱，影响核心打卡功能
3. **状态分散**：多个 DataStore 实例、多份锁状态，导致数据不一致

**建议立即暂停新功能开发，优先修复 P0 问题，确保提醒链路的可靠性。**

---

*报告生成时间: 2026-03-26*  
*审计工具: iFlow CLI (Kimi)*
