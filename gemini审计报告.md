# Gemini 代码审计与稳定性报告

## 一、 总体结论

这个项目当前最危险的 5 个问题：
1. **时段索引位移导致打卡状态错乱（P0）：** 删除或重新排序时间段后，已打卡的标记会错误地应用到新索引对应的时段，导致用户看到完全错误的状态。
2. **主线程 `runBlocking` 导致的 ANR 风险（P0）：** `SignChecker` 在获取时段时使用了 `runBlocking(Dispatchers.IO)`，这在 `MainActivity` 启动或闹钟触发时极易导致界面卡死或被系统强杀。
3. **Android 14+ 前台服务类型声明风险（P1）：** 使用 `specialUse` 类型可能会在应用市场审核时被拒绝，且全屏意图（Full-Screen Intent）的权限管理在不同系统上存在巨大差异，可能导致提醒弹窗无法弹出。
4. **闹钟调度与索引耦合过紧（P1）：** `ExactAlarmScheduler` 使用物理索引作为 `requestCode`，当索引因重排变化时，旧闹钟可能无法被准确取消，导致重复提醒或在错误的时间提醒。
5. **异步状态写入的竞态条件（P2）：** 在 `AlarmReceiver` 中使用 `goAsync` 配合 `CoroutineScope(Dispatchers.IO)`，若在数据保存完成前进程被杀，会导致“提醒已触发但状态未记录”，从而引发重复提醒。

---

## 二、 详细问题清单

### 1. 时段索引重排导致的状态“漂移”
*   **风险等级：** 高 (P0)
*   **所属模块：** `TimePeriodSettings` / `ManualSignManager`
*   **触发条件：** 用户拥有多个时间段，并删除其中一个非末尾的时间段。
*   **问题表现：** 删除操作后，后续所有时间段的“已打卡/未打卡”状态会发生错位。
*   **根因分析：** `TimePeriodSettings.removePeriodAndReindex` 物理地改变了 `index`，而 `ManualSignManager` 使用 `period_${index}_completed` 作为 Key。
*   **修复建议：** 为每个 `PeriodConfig` 分配一个永久的 `UUID`（或创建时间戳），打卡记录必须绑定该 `ID` 而非数组索引。

### 2. 核心逻辑中的同步阻塞 (ANR 风险)
*   **风险等级：** 高 (P0)
*   **所属模块：** `SignChecker.kt`
*   **触发条件：** 应用启动或闹钟触发。
*   **问题表现：** 在某些性能较弱或 IO 繁忙的设备上，应用启动直接黑屏或闹钟触发时无响应（ANR）。
*   **根因分析：** `SignChecker.getPeriods` 函数内部调用了 `runBlocking(Dispatchers.IO)` 来读取 DataStore。
*   **修复建议：** 移除 `runBlocking`。UI 层应使用 `Flow` 观察数据；闹钟触发层应在 `onReceive` 的异步作用域中等待数据。

### 3. 闹钟调度标识符 (RequestCode) 冲突
*   **风险等级：** 中 (P1)
*   **所属模块：** `ExactAlarmScheduler.kt`
*   **触发条件：** 用户修改时段并触发 `scheduleAllAlarms`。
*   **问题表现：** 出现“幽灵闹钟”，即明明已经删除或修改了时段，旧的闹钟时间点依然会响。
*   **根因分析：** `cancelAllAlarms` 通过循环 0-9 来取消闹钟，但如果索引重排，`requestCode` 的对应关系就乱了。
*   **修复建议：** 取消和调度闹钟时应使用唯一的 `ID`。

### 4. Android 14 前台服务合规性与弹窗可靠性
*   **风险等级：** 中 (P1)
*   **所属模块：** `AlarmService.kt`
*   **触发条件：** 应用在后台/锁屏状态下，打卡时间点到达。
*   **问题表现：** 提醒只有声音/震动，但没有全屏弹窗。
*   **根因分析：** `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` 属于兜底类型。国内 OEM 系统（小米、华为等）默认禁用了应用的“后台弹出界面”权限。
*   **修复建议：** 在“诊断卡片”中增加“后台弹出界面”权限的引导。

### 5. 日程提醒（TemporaryReminder）状态机不完整
*   **风险等级：** 低 (P2)
*   **所属模块：** `TemporaryReminderStore.kt`
*   **触发条件：** 临时提醒触发时，用户点击“稍后提醒”。
*   **问题表现：** 状态可能停留在“已触发”或“稍后提醒”的中间态，若此时手机重启，逻辑恢复不清晰。
*   **根因分析：** `normalizeAndFilter` 会过滤掉过期提醒。如果关机错过了提醒点，该提醒会直接消失。
*   **修复建议：** 引入一个 `EXPIRED` 或 `MISSED` 状态，在开机恢复时检测补提醒。

---

## 三、 优先级排序

*   **P0 (立即修复):**
    1.  `SignChecker` 中的 `runBlocking` 移除。
    2.  `TimePeriodSettings` 引入唯一 ID 机制。
*   **P1 (尽快修复):**
    3.  `ExactAlarmScheduler` 的 `requestCode` 逻辑重构。
    4.  完善 Android 14 前台服务类型及全屏弹窗的权限引导。
*   **P2 (持续优化):**
    5.  `TemporaryReminder` 错过提醒后的补触发逻辑。

---

## 四、 代码级落地建议

1.  **数据层重构 (`PeriodConfig`):**
    ```kotlin
    data class PeriodConfig(
        val id: String = UUID.randomUUID().toString(),
        val index: Int,
        // ... 其他字段
    )
    ```
    `ManualSignManager` 的 Key 修改为：`"period_${config.id}_completed"`。

2.  **异步化建议 (`SignChecker`):**
    移除 `runBlocking`，将 `getAllPeriods` 改为 `suspend` 函数。
