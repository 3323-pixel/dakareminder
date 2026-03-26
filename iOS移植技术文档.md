# 打卡提醒 App — iOS 移植技术文档

> 基于 Android 版本全部功能的完整技术规格，供 iOS 开发参考。

---

## 一、功能总览

| 模块 | 功能 | 优先级 |
|------|------|--------|
| 手动打卡 | 按时段手动记录打卡，验证码防误触，每日自动重置 | P0 |
| 时间段管理 | 自定义打卡时段（最多5个），支持增删改，时间校验 | P0 |
| 定时提醒 | 后台定时检查是否漏打，弹出全屏提醒+闹铃 | P0 |
| 精确闹钟 | 每个时段开始时精确触发提醒 | P0 |
| 家属通知 | 时段结束前15分钟，若未打卡则通过 Server酱 推送微信通知给家属 | P1 |
| 临时日程提醒 | 一次性定时提醒（支持提前N分钟） | P1 |
| 后台保活 | 多重机制确保后台不被杀 | P0 |
| 诊断面板 | 显示闹钟/通知/后台任务状态，便于排查问题 | P2 |

---

## 二、数据模型

### 2.1 打卡记录 (ManualSignManager)

```
PeriodRecord {
    periodIndex: Int        // 时段索引 (0, 1, 2, ...)
    periodName: String      // 时段名称 ("早上", "下午", "晚上")
    timeRange: String       // 时间范围 ("09:30-11:00")
    completed: Bool         // 是否已打卡
    signTime: Long?         // 打卡时间戳 (毫秒, nil=未打卡)
}

SignRecord {
    periodIndex: Int        // 打卡时段
    timestamp: Long         // 打卡时间戳
    totalCount: Int         // 今日累计打卡次数
}
```

**存储 Key（UserDefaults / CoreData）：**
- `sign_count` (Int) — 今日打卡次数
- `last_reset_date` (String) — 上次重置日期 "yyyy-MM-dd"
- `period_{i}_time` (Long) — 第i时段打卡时间戳
- `period_{i}_completed` (Int) — 第i时段是否完成 (0/1)

**重置逻辑：** 每次读取时检查日期，跨天则清零所有记录。

### 2.2 时间段配置 (TimePeriodSettings)

```
PeriodConfig {
    index: Int              // 时段索引
    name: String            // 时段名称
    startHour: Int          // 开始小时 (0-23)
    startMinute: Int        // 开始分钟 (0-59)
    endHour: Int            // 结束小时 (0-23)
    endMinute: Int          // 结束分钟 (0-59)
}
```

**默认时段（3个）：**
| 索引 | 名称 | 时间 |
|------|------|------|
| 0 | 早上 | 09:30 - 11:00 |
| 1 | 下午 | 14:20 - 17:00 |
| 2 | 晚上 | 20:20 - 23:00 |

**约束规则：**
- 最多 5 个时段 (`MAX_PERIODS = 5`)
- 小时 0-23，分钟 0-59
- 开始时间 < 结束时间（不支持跨天）
- 时段名称不能为空
- 时段之间不能重叠

**存储 Key：**
- `period_count` (Int) — 时段数量
- 每个时段：`period_{i}_name`, `period_{i}_start_hour`, `period_{i}_start_minute`, `period_{i}_end_hour`, `period_{i}_end_minute`

### 2.3 应用设置 (SettingsRepository)

| Key | 类型 | 默认值 | 说明 |
|-----|------|--------|------|
| `manual_mode` | Bool | true | 打卡模式（固定为手动） |
| `check_interval_minutes` | Int | 15 | 检查间隔（分钟，最小15） |
| `guardian_enabled` | Bool | false | 家属通知开关 |
| `guardian_send_key` | String | "" | 家属的 Server酱 SendKey |
| `guardian_name` | String | "" | 被监护人称呼 |

### 2.4 临时提醒 (TemporaryReminder)

```
TemporaryReminder {
    id: String                  // UUID
    title: String               // 提醒标题（默认"集中教育/当面报告"）
    content: String             // 提醒内容（默认"请按通知到指定地点"）
    dateTime: String            // 事件时间 "yyyy-MM-ddTHH:mm"
    advanceMinutes: Int         // 提前提醒分钟数（默认60，范围0-1440）
}
```

**触发时间 = dateTime - advanceMinutes**

存储方式：JSON 序列化为字符串存入 UserDefaults。

### 2.5 诊断快照 (DiagnosticsSnapshot)

```
DiagnosticsSnapshot {
    alarmReceiverTime: String?      // 闹钟接收时间
    alarmReceiverPeriod: String?    // 闹钟触发时段
    alarmDecision: String?          // 提醒决策（触发/跳过/锁定）
    alarmServiceStart: String?      // 闹钟服务启动时间
    alarmServiceStop: String?       // 闹钟服务停止时间
    jobCheckTime: String?           // Job检查时间
    jobCheckDecision: String?       // Job检查结论
    workerCheckTime: String?        // Worker检查时间
    workerCheckDecision: String?    // Worker检查结论
    exactAlarmPermission: String?   // 精确闹钟权限状态
    exactAlarmSchedule: String?     // 闹钟调度状态
    workerSchedule: String?         // Worker调度状态
    selfTestTime: String?           // 自测时间
    selfTestNote: String?           // 自测结果
    popupDetection: String?         // 弹窗检测结果
    activityPopupTime: String?      // Activity弹窗时间
    lockRemaining: String?          // 锁定剩余时间
    guardianNotify: String?         // 家属通知记录
    tempReminderSchedule: String?   // 临时提醒调度
    tempReminderFire: String?       // 临时提醒触发
}
```

---

## 三、核心业务逻辑

### 3.1 手动打卡流程

```
用户点击"立即打卡"
    ↓
检查当前时间是否在该时段范围内
    ├─ 不在 → 显示错误"当前不在XX打卡时段内"
    └─ 在 → 继续
    ↓
检查该时段是否已打过卡
    ├─ 已打 → 显示错误"该时段已经打过卡了"
    └─ 未打 → 继续
    ↓
弹出温馨提示："确认去官方平台打卡了吗？"
    ├─ "没有打卡" → 关闭
    └─ "已经打卡" → 继续
    ↓
弹出验证码对话框（简单加法：如 "3 + 5 = ?"）
    ├─ 答错 → 提示"验证码错误"
    └─ 答对 → 记录打卡
    ↓
写入本地存储 + 更新缓存 + 刷新UI
```

**验证码规则：**
- 两个随机数 1-20 相加
- 用户输入结果，匹配即通过

### 3.2 定时检查逻辑 (后台Job)

```
后台定时任务触发（每 checkIntervalMinutes 分钟）
    ↓
读取检查间隔设置（最小15分钟）
    ↓
获取当前时间，判断是否在某个时段内
    ├─ 不在任何时段 → 跳过，记录日志
    └─ 在时段内 → 继续
    ↓
检查锁定状态（三级锁）
    ├─ 同分钟锁定（关闭弹窗后同一分钟内） → 跳过
    ├─ 2分钟锁定（关闭弹窗后2分钟内） → 跳过
    └─ 间隔锁定（同时段 checkInterval 内已提醒） → 跳过
    ↓
检查 ReminderGate（60秒全局锁）
    ├─ 被锁 → 跳过
    └─ 未锁 → 继续
    ↓
读取本地打卡记录，检查当前时段是否已完成
    ├─ 已完成 → 跳过
    └─ 未完成 → 触发提醒
    ↓
弹出全屏提醒（闹铃+振动+全屏弹窗）
记录提醒时间和时段，更新锁状态
```

**三级防重复锁：**

| 锁 | 条件 | 持续时间 |
|----|------|----------|
| 同分钟锁 | 用户关闭弹窗后 | 到当前分钟结束 |
| 2分钟锁 | 用户关闭弹窗后 | 2分钟 |
| 间隔锁 | 同时段已提醒过 | checkIntervalMinutes |
| 全局锁 | 任何提醒触发后 | 60秒 |

### 3.3 精确闹钟逻辑

```
每个时段开始时 → 触发精确闹钟
    ↓
AlarmReceiver 接收
    ↓
立即重新调度明天的闹钟（确保循环）
    ↓
检查当前时段是否已打卡
    ├─ 已打 → 记录"已完成→不提醒"
    └─ 未打 → 检查 ReminderGate
        ├─ 被锁 → 跳过
        └─ 未锁 → 启动 AlarmService
            ├─ 播放 alarm.mp3（音量50%，循环）
            ├─ 振动（每3秒振200ms）
            └─ 弹出全屏 Activity
                ├─ "去打卡" → 打开微信
                └─ "我知道了" → 停止闹铃
```

**闹钟调度参数：**
- 请求码：`1000 + periodIndex`（常规闹钟），`2000 + periodIndex`（家属闹钟）
- 如果当天时间已过，调度到明天
- 每次触发后自动调度下一天

### 3.4 家属通知逻辑

```
时段结束前15分钟 → 触发 Guardian 闹钟
    ↓
检查 guardian_enabled && guardian_send_key 非空
    ├─ 未启用 → 跳过
    └─ 已启用 → 继续
    ↓
检查当前时段是否已打卡
    ├─ 已打 → 跳过
    └─ 未打 → 发送 Server酱 通知
        ↓
HTTP GET: https://sctapi.ftqq.com/{sendKey}.send
    ?title={name}的{periodName}还未打卡
    &desp=即将结束（剩余15分钟），请提醒{name}尽快完成打卡。
```

**Server酱 API：**
- 端点：`https://sctapi.ftqq.com/{sendKey}.send`
- 方法：GET
- 参数：`title`（最长32字符），`desp`（正文，支持Markdown）
- 超时：连接15秒，读取15秒
- 成功：HTTP 2xx

### 3.5 临时提醒逻辑

```
用户添加提醒（标题、内容、事件时间、提前分钟数）
    ↓
计算触发时间 = 事件时间 - 提前分钟数
    ↓
校验：
    - 事件时间 > 当前时间
    - 触发时间 > 当前时间
    - 提前分钟数 0-1440
    ↓
保存到本地（JSON列表）+ 调度精确闹钟
    ↓
触发时 → 弹出全屏提醒（同打卡提醒）
    → 自动从列表中删除该提醒
```

### 3.6 下次提醒倒计时

```
if 全部已打卡:
    显示 "已完成"
elif 当前在某时段内 且 该时段未打卡:
    显示 "X分Y秒后检查"  (= checkIntervalMinutes 后)
elif 当前在某时段内 且 该时段已打卡:
    显示 "X分Y秒后开始"  (= 下一个未完成时段开始时间)
else (不在任何时段):
    显示 "X分Y秒后开始"  (= 下一个时段开始时间)
```

---

## 四、UI 页面规格

### 4.1 首页（Tab 0）

**顶部区域：**
- 左：标题"打卡提醒" + 副标题"备份提醒·每X分钟检查"
- 右上：实时时钟 HH:mm:ss（每秒更新）
- 右下：下次提醒倒计时（按 3.6 逻辑）

**打卡进度：**
- 显示 "已完成 X / Y"（X=已打卡数, Y=总时段数）
- 进度条颜色：全部完成=primary, 部分=tertiary, 未开始=error

**时段卡片列表（ManualSignSection）：**
每个时段一张卡片：
- 左侧：时段名称 + 时间范围
- 右侧：
  - 未到时段 → 灰色按钮"未到时段"（禁用）
  - 在时段内未打卡 → 绿色按钮"立即打卡"（可点击）
  - 已打卡 → 绿色勾 + 打卡时间 "HH:mm"
- 当前时段标记：蓝色徽章"当前时段"
- 卡片背景色：已完成=primaryContainer, 进行中=tertiaryContainer, 待打卡=surfaceVariant

**底部区域：**
- 诊断面板（可展开/折叠）
- 提醒规则卡片（显示各时段状态）
- 测试提醒按钮（10秒倒计时后触发闹铃）

### 4.2 设置页（Tab 1）

**提醒设置卡片：**
- 检查间隔输入框（数字键盘，最大3位）
- 保存按钮
- 校验：最小15分钟

**时间段设置卡片：**
- 时段列表（显示名称+时间范围）
- 每个时段：点击编辑，右侧删除按钮
- 底部：添加时段按钮 + 恢复默认按钮
- 编辑弹窗：名称、开始时间(HH:MM)、结束时间(HH:MM)

**临时日程提醒卡片：**
- 提醒列表（标题+时间+提前量）
- 添加按钮 → 弹窗输入
- 删除按钮

**家属通知卡片：**
- 开关（启用/禁用）
- 被监护人称呼输入框
- SendKey 输入框
- "如何获取SendKey？"链接 → https://sct.ftqq.com/r/20419
- 保存按钮 + 测试发送按钮
- 使用说明卡片

### 4.3 全屏提醒页（AlarmActivity）

**显示条件：** 后台检测到未打卡时弹出

**页面内容：**
- 全屏蓝紫渐变背景
- 铃铛图标（呼吸动画：缩放1.0→1.05，透明度0.7→1.0）
- 标题（默认"打卡提醒"）
- 当前打卡次数
- 提示文字（默认"请及时完成今日打卡"）
- "去打卡"绿色按钮 → 跳转微信
- "我知道了"半透明按钮 → 关闭提醒

**特殊处理：**
- 锁屏上方显示
- 点亮屏幕
- 播放 alarm.mp3（50%音量，循环）
- 柔和振动（每3秒振200ms）

### 4.4 验证码弹窗（CaptchaDialog）

- 标题：时段名称 + "打卡"
- 题目：两个 1-20 的随机数相加
- 输入框：数字键盘
- 确认按钮 + 取消按钮
- 答错提示"验证码错误"

### 4.5 编辑时段弹窗（EditPeriodDialog）

- 时段名称输入框
- 开始时间：小时(2位) + 分钟(2位) — 自动补零，自动跳转焦点
- 结束时间：小时(2位) + 分钟(2位)
- 错误提示区域
- 取消/确认按钮

---

## 五、后台保活策略 (iOS 对应方案)

Android 版使用四重保活机制，iOS 需要根据平台特性替代：

| Android 方案 | iOS 对应方案 |
|-------------|-------------|
| 前台服务 (KeepAliveService) | 不需要，iOS 有不同的生命周期管理 |
| JobScheduler (每15分钟) | BGTaskScheduler (BGAppRefreshTask) |
| WorkManager (每15分钟) | BGTaskScheduler (BGProcessingTask) |
| AccountSync | 不适用 |
| 精确闹钟 (AlarmManager) | UNNotificationRequest (时间触发) |
| 双进程守护 | 不适用，iOS 不支持多进程 |
| 开机广播 | 不需要，iOS 自动恢复通知调度 |

**iOS 推荐保活方案：**

1. **本地通知 (UNUserNotificationCenter)**
   - 为每个时段开始时间调度通知
   - 为家属检查时间（结束前15分钟）调度通知
   - 支持声音、振动、横幅

2. **后台刷新 (BGTaskScheduler)**
   - 注册 `BGAppRefreshTask`，系统自动调度（间隔不精确但够用）
   - 在回调中检查打卡状态，必要时发送本地通知

3. **静默推送 (APNs)**
   - 如果需要更可靠的后台唤醒，可用服务端发静默推送

---

## 六、iOS 技术选型建议

| 层 | 建议方案 |
|----|----------|
| UI 框架 | SwiftUI |
| 导航 | TabView (2个Tab) |
| 状态管理 | @Observable / @ObservableObject + @Published |
| 本地存储 | UserDefaults (设置) + SwiftData/CoreData (打卡记录) |
| 后台任务 | BGTaskScheduler |
| 本地通知 | UNUserNotificationCenter |
| 网络请求 | URLSession (Server酱 API) |
| 音频播放 | AVAudioPlayer (alarm.mp3) |
| 振动 | UIImpactFeedbackGenerator / AudioServicesPlaySystemSound |

---

## 七、API 接口

### Server酱推送

```
GET https://sctapi.ftqq.com/{sendKey}.send?title={title}&desp={desp}

参数：
- sendKey: 家属的推送密钥
- title: 通知标题（最长32字符）
- desp: 通知正文（支持Markdown）

响应：
- 2xx: 成功
- 其他: 失败

超时：15秒
```

---

## 八、常量配置

```swift
struct AppConstants {
    static let CHECK_INTERVAL_MINUTES = 15          // 最小检查间隔
    static let MAX_PERIODS = 5                      // 最大时段数
    static let CAPTCHA_MIN = 1                      // 验证码最小数
    static let CAPTCHA_MAX = 20                     // 验证码最大数
    static let LOCK_DURATION_MS = 2 * 60 * 1000     // 关闭弹窗后锁定2分钟
    static let REMINDER_GATE_MS = 60_000            // 全局提醒间隔60秒
    static let GUARDIAN_ADVANCE_MINUTES = 15        // 家属通知提前15分钟
    static let ALARM_VOLUME: Float = 0.5            // 闹铃音量50%
    static let VIBRATE_INTERVAL_MS = 3000           // 振动间隔3秒
    static let VIBRATE_DURATION_MS = 200            // 每次振动200ms
    static let OVERLAY_AUTO_DISMISS_SEC = 30        // 兜底弹窗30秒自动消失
    static let POPUP_CHECK_DELAY_MS = 8000          // 弹窗检测延迟8秒
    static let SERVER_CHAN_BASE_URL = "https://sctapi.ftqq.com"
    static let WECHAT_URL_SCHEME = "weixin://"      // 微信跳转
}
```

---
