# 打卡提醒 App

一款 Android 打卡提醒应用，帮助用户按时完成每日打卡任务。

## 功能

- **手动打卡** — 在对应时段内点击"立即打卡"，完成验证码即可记录，每天 0 点自动重置
- **自定义时间段** — 支持添加、编辑、删除打卡时段（最多 10 个），可自由设置名称和起止时间
- **定时提醒** — 可配置检查间隔（最小 15 分钟），未打卡时段内自动弹出提醒
- **精确闹钟** — 在每个时段结束前触发闹钟级提醒，确保不漏打
- **家属通知** — 通过 Server酱 向家属微信推送未打卡提醒
- **临时日程提醒** — 支持添加一次性定时提醒
- **后台保活** — 前台服务 + JobScheduler + WorkManager + AccountSync 四重保活

## 技术栈

- Kotlin + Jetpack Compose (Material 3)
- DataStore (Preferences)
- JobScheduler / WorkManager
- AlarmManager (精确闹钟)
- OkHttp (Server酱 API)

## 构建

```bash
./gradlew assembleDebug
```

APK 输出路径：`app/build/outputs/apk/debug/app-debug.apk`

## 项目结构

```
app/src/main/java/com/example/dakav2/
├── api/              # 网络请求（DakaApi、ServerChanApi）
├── auth/             # AccountSync 保活
├── data/             # 数据层（ManualSignManager、SettingsRepository、TimePeriodSettings）
├── model/            # 数据模型
├── receiver/         # 广播接收器（闹钟、开机、守护）
├── service/          # 后台服务（Job、Worker、保活、通知、闹钟）
├── ui/screen/        # Compose UI 页面
├── ui/theme/         # 主题
├── util/             # 工具类
└── viewmodel/        # ViewModel
```
