# 打卡提醒

一款 Android 本地打卡提醒应用。所有数据都存在设备本地，不上传、不联网同步。

适合需要在固定时段内完成某件事、又容易忘记的场景 —— 比如按时签到、按时服药、按时汇报。

## 功能

- **自定义时段** — 最多 5 个打卡时段，可自由设置名称和起止时间，时段之间自动校验不重叠
- **手动打卡** — 在时段内点击打卡，完成一道算术验证码后记录，每天 0 点自动重置
- **多重提醒** — 时段开始时触发闹钟级全屏提醒；时段内未完成会按设定间隔（最短 15 分钟）反复提醒
- **临时日程** — 支持一次性和每周重复的日程提醒，可设置提前量、稍后提醒
- **家属通知** — 时段结束前 15 分钟仍未打卡时，通过 [Server酱](https://sct.ftqq.com/) 向指定微信推送提醒
- **运行诊断** — 内置诊断卡片，可查看权限状态、闹钟调度记录和最近的提醒决策日志

## 关于后台保活

提醒要准时，就得让进程在后台活着。本应用叠加了前台服务、JobScheduler、WorkManager 和 AccountSync 四条链路互为兜底，并使用精确闹钟（`SCHEDULE_EXACT_ALARM`）触发提醒。

这套做法对电池不友好，也依赖若干敏感权限。如果你只需要宽松的提醒，直接用系统闹钟或日历会更省电。

## 权限说明

| 权限 | 用途 |
|---|---|
| `POST_NOTIFICATIONS` | 显示提醒通知 |
| `SCHEDULE_EXACT_ALARM` | 在精确的时间点触发提醒 |
| `USE_FULL_SCREEN_INTENT` | 息屏/锁屏时弹出全屏提醒 |
| `FOREGROUND_SERVICE_SPECIAL_USE` | 保持提醒链路在后台存活 |
| `RECEIVE_BOOT_COMPLETED` | 开机后恢复已设置的提醒 |
| `SYSTEM_ALERT_WINDOW` | 悬浮窗兜底提醒 |
| `INTERNET` | 仅用于家属通知（Server酱），不启用该功能则不会联网 |
| `VIBRATE` / `WAKE_LOCK` | 提醒时震动、唤醒屏幕 |
| `FOREGROUND_SERVICE` | 前台服务基础权限 |
| `GET_ACCOUNTS` / `AUTHENTICATE_ACCOUNTS`<br>`READ_SYNC_STATS` / `READ_SYNC_SETTINGS`<br>`WRITE_SYNC_SETTINGS` | 注册一个本地账号，借系统同步框架周期性唤醒进程（保活链路之一）。不会读取你的任何真实账号，也不会同步任何数据到服务器 |

除家属通知外，应用不会发起任何网络请求，也不收集任何数据。

## 技术栈

- Kotlin + Jetpack Compose (Material 3)
- DataStore (Preferences) — 本地存储
- AlarmManager — 精确闹钟
- JobScheduler / WorkManager — 周期性检查
- OkHttp — 仅用于调用 Server酱 推送接口

## 构建

```bash
./gradlew assembleDebug
```

APK 输出：`app/build/outputs/apk/debug/app-debug.apk`

要求 Android 14 (API 34) 及以上。

## License

[MIT](LICENSE)
