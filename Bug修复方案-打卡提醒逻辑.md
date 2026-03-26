# Bug修复方案：打卡提醒逻辑问题

## 问题描述

当前逻辑存在严重bug：
- 9-11点检查 `signCount < 1`
- 14-17点检查 `signCount < 2`
- 20-23点检查 `signCount < 3`

**问题**：如果错过早上9-11点的打卡，后面即使打了卡，也会一直提醒。

**示例**：
1. 早上9-11点忘记打卡（signCount=0）→ 会提醒 ✓
2. 下午14点打卡（signCount=1）→ 但14-17点要求≥2次 → 仍会提醒 ✗
3. 晚上20点打卡（signCount=2）→ 但20-23点要求≥3次 → 仍会提醒 ✗
4. **结果：错过一次后永远会提醒**

## 正确逻辑

应该检查**每个时段是否已完成**，而不是总次数：
- 9-11点 → 检查 `index0Submit` 是否为 true
- 14-17点 → 检查 `index1Submit` 是否为 true
- 20-23点 → 检查 `index2Submit` 是否为 true

这样即使错过早上，下午打了卡就不会在下午提醒了。

## 修复方案

### 方案选择

**方案A**（激进）：重构整个SignChecker，所有方法改为接收`BooleanArray`
- ✗ 影响面太大，需要修改20+处代码
- ✗ 破坏向后兼容性
- ✗ 风险高

**方案B**（推荐）：在后台服务层面使用`indexXSubmit`判断
- ✓ 只需修改 DakaWorker
- ✓ 保持API兼容
- ✓ 风险可控

### 实施方案B

修改 `DakaWorker.kt` 的判断逻辑：

```kotlin
// 旧逻辑（有bug）
if (SignChecker.shouldNotify(currentTime, signCount)) {
    // 提醒
}

// 新逻辑（正确）
val currentPeriod = findCurrentPeriod(currentTime)
val isPeriodCompleted = when(currentPeriod?.signIndex) {
    0 -> signStatus.data.index0Submit
    1 -> signStatus.data.index1Submit
    2 -> signStatus.data.index2Submit
    else -> true
}

if (currentPeriod != null && !isPeriodCompleted) {
    // 提醒
}
```

### 验证场景

**场景1：正常打卡**
- 9:30打卡 → index0Submit=true → 9-11点不提醒 ✓
- 14:30打卡 → index1Submit=true → 14-17点不提醒 ✓
- 20:30打卡 → index2Submit=true → 20-23点不提醒 ✓

**场景2：错过一次**
- 早上未打卡 → index0Submit=false
- 14:30打卡 → index1Submit=true
- **14-17点**：检查index1Submit=true → 不提醒 ✓（修复了bug！）
- 20:30打卡 → index2Submit=true
- **20-23点**：检查index2Submit=true → 不提醒 ✓

**场景3：错过多次**
- 早上未打卡 → index0Submit=false
- 下午未打卡 → index1Submit=false
- **14-17点**：检查index1Submit=false → 提醒 ✓
- **20-23点**：检查index2Submit=false → 提醒 ✓

## 后续计划

1. 先实施简单修复（方案B）
2. 测试验证
3. 如有需要再考虑重构

## 注意事项

- 手动打卡模式已经使用正确逻辑（检查时段完成状态）
- 自动模式需要修复
