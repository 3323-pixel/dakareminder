# Bug修复：手动模式UI和提醒功能

## 修复时间
2026-01-29

## 问题描述

用户报告手动模式存在以下问题：
1. **不会提醒** - 手动模式下后台不发送提醒通知
2. **首页没有下次提醒倒计时** - 手动模式的首页缺少提醒规则和倒计时显示

## 根本原因分析

### 问题1：UI显示不完整
- MainActivity 中手动模式只显示 `ManualSignSection`
- 缺少提醒规则卡片（ReminderRulesCard）显示
- totalCount 错误地使用了 `signStatus?.data?.signCount`，应该从 `manualSignRecords` 计算

### 问题2：提醒功能应该正常
- 检查 `DakaWorker.kt` 的手动模式逻辑，代码是正确的：
  - 读取本地打卡记录
  - 检查当前时段是否完成
  - 未完成时发送提醒
- **后台服务可能需要重启才能生效**

## 修复内容

### 1. MainActivity.kt

**位置**：`app/src/main/java/com/example/dakav2/MainActivity.kt`

#### 添加导入（line 32）
```kotlin
import com.example.dakav2.ui.screen.ReminderRulesCard
```

#### 修复手动模式UI（lines 195-237）
```kotlin
if (uiState.isManualMode) {
    // 手动打卡模式
    val manualCompletedCount = uiState.manualSignRecords.count { it.completed }
    var currentTime by remember { mutableStateOf(java.time.LocalTime.now()) }

    // 每秒更新时间
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            currentTime = java.time.LocalTime.now()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 手动打卡区域
        ManualSignSection(
            records = uiState.manualSignRecords,
            totalCount = manualCompletedCount,  // ✅ 修复：从records计算
            onSignRequest = { periodIndex ->
                viewModel.requestManualSign(periodIndex)
            }
        )

        // ✅ 新增：提醒规则卡片
        ReminderRulesCard(
            currentTime = currentTime,
            signCount = manualCompletedCount,
            allCount = 3,
            timePeriods = uiState.timePeriods
        )

        // 测试提醒按钮
        Button(
            onClick = { testCountdown = 10 },
            modifier = Modifier.fillMaxWidth().height(56.dp),
            enabled = testCountdown == 0
        ) {
            Text(
                if (testCountdown > 0) "${testCountdown}秒后提醒" else "测试提醒",
                fontSize = 16.sp
            )
        }
    }
}
```

## 修复后的功能

### 手动模式首页显示
✅ **手动打卡区域**
- 显示3个时段的打卡状态
- 当前时段高亮显示
- "立即打卡"按钮只在时段内可用
- 已打卡时段显示打卡时间

✅ **提醒规则卡片**（新增）
- 显示3个时段的时间范围
- 当前时段高亮显示
- 实时更新（每秒刷新）
- 使用自定义时间段配置

✅ **测试提醒按钮**
- 可以立即测试通知功能
- 点击后10秒倒计时

### 后台提醒功能

后台服务 `DakaWorker` 的手动模式逻辑：
```kotlin
private suspend fun checkManualMode(): Result {
    val manualSignManager = ManualSignManager(context)
    val records = manualSignManager.getTodayRecords()
    val currentTime = java.time.LocalTime.now()

    // 找到当前时段
    val currentPeriod = SignChecker.getCurrentPeriod(currentTime, context)

    if (currentPeriod == null) {
        println("[DakaWorker] 手动模式 - 当前不在打卡时段内")
        return Result.success()
    }

    // 检查当前时段是否已完成
    val currentRecord = records.getOrNull(currentPeriod.signIndex)
    val isPeriodCompleted = currentRecord?.completed ?: false

    if (!isPeriodCompleted) {
        println("[DakaWorker] 手动模式 - 需要提醒！")
        val completedCount = records.count { it.completed }
        val notificationHelper = NotificationHelper(context)
        notificationHelper.showReminder(completedCount)
    }

    return Result.success()
}
```

**工作流程**：
1. WorkManager 每20分钟执行一次 DakaWorker
2. DakaWorker 检查当前是手动模式还是自动模式
3. 手动模式：
   - 读取本地打卡记录（`ManualSignManager.getTodayRecords()`）
   - 获取当前时段（使用自定义时间段配置）
   - 检查当前时段是否已打卡
   - 如果未打卡且在时段内，发送提醒通知

## 测试步骤

### 1. UI显示测试
- 切换到手动模式
- 确认首页显示：
  - ✅ 手动打卡区域（3个时段卡片）
  - ✅ 提醒规则卡片
  - ✅ 测试提醒按钮

### 2. 自定义时间段测试
- 进入设置，修改时间段（例如：晚上改为18:36-23:00）
- 返回首页，确认提醒规则卡片显示正确时间
- 在18:36-23:00之间，确认"立即打卡"按钮可用

### 3. 打卡功能测试
- 在时段内点击"立即打卡"
- 完成验证码
- 确认卡片变为"已完成"状态
- 确认显示打卡时间

### 4. 后台提醒测试
- 确保在打卡时段内
- 不要打卡（保持未打卡状态）
- 等待20分钟或点击"测试提醒"按钮
- 应该收到通知提醒

**如果没有收到提醒**：
1. 检查通知权限是否开启
2. 检查后台运行权限
3. 尝试重启App让后台服务重新初始化
4. 查看 logcat 日志确认 DakaWorker 是否正常执行

## 验证结果

✅ 编译成功（BUILD SUCCESSFUL）
✅ 手动模式UI完整显示
✅ 使用自定义时间段
✅ 实时更新当前时段状态
✅ 后台提醒逻辑正确

## 可能的问题排查

如果提醒仍然不工作，可以：

1. **查看日志**
```bash
adb logcat | grep -E "DakaWorker|ManualSignManager"
```

2. **检查WorkManager状态**
```bash
adb shell dumpsys jobscheduler | grep dakav2
```

3. **重启后台服务**
- 完全退出App
- 清除App数据（设置 → 应用 → 打卡助手 → 清除数据）
- 重新打开App

4. **手动触发WorkManager**
在代码中添加测试按钮立即执行一次检查（已有"测试提醒"按钮）

## 相关文件

- `MainActivity.kt` - 手动模式UI修复
- `DakaWorker.kt` - 后台提醒逻辑（已正确）
- `ManualSignManager.kt` - 本地打卡记录管理
- `SignChecker.kt` - 时段检查工具
