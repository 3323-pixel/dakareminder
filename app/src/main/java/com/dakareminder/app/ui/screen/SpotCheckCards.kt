package com.dakareminder.app.ui.screen

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.SpotCheckManager
import com.dakareminder.app.data.SpotCheckTask
import com.dakareminder.app.util.SpotCheckConfig
import com.dakareminder.app.util.SpotCheckSmsParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 首页通用权限引导提示卡（全品牌通用）：当尚未开启「通知栏监听」或「短信读取权限」时提供一键直达按钮，
 * 两项均开启后自动隐藏。
 */
@Composable
fun SpotCheckSetupBanner(
    notificationListenerGranted: Boolean,
    smsPermissionGranted: Boolean,
    smsForegroundOnly: Boolean = false,
    onRequestNotificationListener: () -> Unit,
    onRequestSmsPermission: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onDismissSession: () -> Unit
) {
    if (notificationListenerGranted && smsPermissionGranted && !smsForegroundOnly) return

    val isDark = isSystemInDarkTheme()
    val cardBg = if (isDark) Color(0xFF3B2106) else Color(0xFFFFFBEB)
    val accent = if (isDark) Color(0xFFF59E0B) else Color(0xFFB45309)
    val textPrimary = if (isDark) Color(0xFFFEF3C7) else Color(0xFF78350F)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        colors = CardDefaults.cardColors(containerColor = cardBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "短信限时提醒 · 开启权限后生效",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = textPrimary,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismissSession,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "暂不提示",
                        tint = textPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Text(
                text = "标准安卓通用双保险：开启下方权限后，收到核查/签到短信将立即破除静音弹出琥珀色「打卡提醒」（安卓 13+ 若开关呈灰色提示“受限设置”，请先点底部「应用详情」允许受限设置；权限请选「允许」勿选空白通行证）：",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = textPrimary.copy(alpha = 0.88f)
            )

            if (!notificationListenerGranted) {
                Button(
                    onClick = onRequestNotificationListener,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD97706), contentColor = Color.White)
                ) {
                    Text("1. 开启「通知使用权」（锁屏/桌面捕获通知）", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (!smsPermissionGranted) {
                Button(
                    onClick = onRequestSmsPermission,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD97706), contentColor = Color.White)
                ) {
                    Text("2. 授权「读取与接收短信」（请选始终允许）", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            } else if (smsForegroundOnly) {
                Button(
                    onClick = onOpenAppDetails,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD97706), contentColor = Color.White)
                ) {
                    Text("⚠️ 短信当前为「仅使用中允许」→ 点此改为「始终允许」", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            TextButton(
                onClick = onOpenAppDetails,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
            ) {
                Text(
                    text = "打开应用系统详情页（解除受限设置 / 检查短信权限） →",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent
                )
            }
        }
    }
}

/**
 * 首页置顶琥珀暖橙色「限时打卡提醒」卡片（与日常蓝色卡片清晰区分，默认隐藏短信原文，兼顾防漏与隐私）
 */
@Composable
fun ActiveSpotCheckHomeCard(
    task: SpotCheckTask,
    nowMillis: Long,
    signAppTarget: String,
    chaseIntervalMinutes: Int,
    onLaunchPlatform: () -> Unit,
    onConfirmComplete: () -> Unit,
    onDismissTestOrExpired: () -> Unit
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    var showRawDetail by remember(task.id) { mutableStateOf(false) }

    val cardBg = if (isDark) Color(0xFF3B2106) else Color(0xFFFFFBEB)
    val barBg = if (isDark) Color(0xFF542F09) else Color(0xFFFEF3C7)
    val amberAccent = if (isDark) Color(0xFFF59E0B) else Color(0xFFB45309)
    val amberButtonBg = Color(0xFFD97706)
    val textPrimary = if (isDark) Color(0xFFFEF3C7) else Color(0xFF78350F)

    val remainMs = task.deadlineMillis - nowMillis
    val isExpired = remainMs <= 0L
    val deadlineText = SpotCheckSmsParser.formatDeadlineHm(task.deadlineMillis, nowMillis)
    val countdownText = remember(remainMs) {
        if (remainMs <= 0L) {
            "已超过截止时间 $deadlineText"
        } else {
            val totalSec = remainMs / 1000L
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            if (h > 0L) {
                String.format("剩余 %d小时%02d分%02d秒", h, m, s)
            } else {
                String.format("剩余 %02d分%02d秒", m, s)
            }
        }
    }

    val isManualOnly = SettingsRepository.isManualOnly(signAppTarget)
    val platformButtonText = "去打卡"

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, amberAccent.copy(alpha = 0.38f)),
        colors = CardDefaults.cardColors(
            containerColor = cardBg
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (isExpired) "限时打卡已超时" else "限时打卡提醒",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = amberButtonBg
                    ) {
                        Text(
                            text = if (task.isSimulatedTest) "测试" else "限时",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }

                if (task.isSimulatedTest) {
                    TextButton(
                        onClick = onDismissTestOrExpired,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = "结束测试",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                    }
                }
            }

            // 琥珀色倒计时条
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = barBg
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = countdownText,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = amberAccent
                    )
                    Text(
                        text = "截止 $deadlineText",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary
                    )
                }
            }

            // 默认隐藏短信原文，仅在用户主动点开时展示，防止旁人瞥见敏感字样
            val nextChaseMillis = remember(task.receivedAtMillis, task.lastRemindedAtMillis, task.deadlineMillis, chaseIntervalMinutes) {
                SpotCheckSmsParser.computeNextChaseTriggerMillis(
                    receivedAtMillis = task.receivedAtMillis,
                    lastRemindedAtMillis = task.lastRemindedAtMillis,
                    deadlineMillis = task.deadlineMillis,
                    chaseIntervalMinutes = chaseIntervalMinutes
                )
            }
            val nextChaseText = remember(nextChaseMillis, nowMillis) {
                nextChaseMillis?.let { SpotCheckSmsParser.formatDeadlineHm(it, nowMillis) }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showRawDetail = !showRawDetail },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isExpired) {
                        "截止时刻已过；如您实际已完成，可点击下方按钮关闭此提醒。"
                    } else if (nextChaseText != null) {
                        "下次提醒 $nextChaseText · 未确认前每 ${chaseIntervalMinutes} 分钟（最后15分钟每3分钟）持续提醒"
                    } else {
                        "即将到达截止时刻，请立即完成并点击下方按钮确认"
                    },
                    fontSize = 11.sp,
                    color = textPrimary.copy(alpha = 0.85f),
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (showRawDetail) "隐藏详情 ▴" else "查看详情 ▾",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = amberAccent
                )
            }

            if (showRawDetail) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = barBg.copy(alpha = 0.7f)
                ) {
                    Text(
                        text = task.rawBody,
                        modifier = Modifier.padding(10.dp),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = textPrimary
                    )
                }
            }

            if (isExpired) {
                Button(
                    onClick = onDismissTestOrExpired,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = amberButtonBg,
                        contentColor = Color.White
                    )
                ) {
                    Text("知道了，关闭此提醒", fontWeight = FontWeight.Bold)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!isManualOnly) {
                        OutlinedButton(
                            onClick = onLaunchPlatform,
                            modifier = Modifier.weight(1f),
                            border = BorderStroke(1.dp, amberAccent.copy(alpha = 0.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = textPrimary
                            )
                        ) {
                            Text(platformButtonText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }

                    Button(
                        onClick = onConfirmComplete,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = amberButtonBg,
                            contentColor = Color.White
                        )
                    ) {
                        Text("已完成，去确认", fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * 设置页「短信触发限时提醒」配置卡（全品牌通用标准安卓三通道监听 + 自检扫描 + 关键词管理 + 一键模拟测试）
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpotCheckSettingsCard(
    config: SpotCheckConfig,
    remindersEnabled: Boolean,
    notificationListenerGranted: Boolean,
    smsPermissionGranted: Boolean,
    lastEventSummary: String,
    onSaveConfig: (SpotCheckConfig) -> Unit,
    onRequestNotificationListener: () -> Unit,
    onRequestSmsPermission: () -> Unit,
    onSimulateSpotCheck: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    var smsForegroundOnly by remember { mutableStateOf(SpotCheckManager.isSmsForegroundOnly(context)) }
    var newKeyword by remember { mutableStateOf("") }
    var showUniversalGuide by remember { mutableStateOf(false) }
    var showKeywordEditor by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                smsForegroundOnly = SpotCheckManager.isSmsForegroundOnly(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val smsBgReady = smsPermissionGranted && !smsForegroundOnly
    val anyChannelReady = notificationListenerGranted || smsBgReady

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "短信触发限时提醒",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (config.enabled && anyChannelReady) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            }
                        ) {
                            Text(
                                text = when {
                                    !config.enabled -> "已关闭"
                                    notificationListenerGranted && smsBgReady -> "三通道守护中"
                                    smsForegroundOnly -> "短信仅前台允许(需改始终允许)"
                                    anyChannelReady -> "单类通道已开"
                                    else -> "需开启监听权限"
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (config.enabled && anyChannelReady) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onErrorContainer
                                }
                            )
                        }
                    }
                    Text(
                        text = "收到 1068 核查/签到短信立即破除静音响铃；隐私保护已开启：弹窗、锁屏与首页统一低调显示为「打卡提醒」（琥珀暖橙色区分），不外露短信原文",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Switch(
                    checked = config.enabled,
                    onCheckedChange = { enabled ->
                        onSaveConfig(config.copy(enabled = enabled))
                    },
                    enabled = remindersEnabled
                )
            }

            if (config.enabled) {
                HorizontalDivider()

                // 标准安卓通用三通道权限状态与一键授权
                Text(
                    text = "标准安卓通用三通道（建议两项全开，互为保险 · 全机型兼容）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                PermissionStatusRow(
                    title = "通道1：系统通知栏监听（锁屏/桌面收到短信通知即触发）",
                    isReady = notificationListenerGranted,
                    enabled = remindersEnabled,
                    onClick = onRequestNotificationListener
                )

                PermissionStatusRow(
                    title = if (smsForegroundOnly) {
                        "通道2&3：当前为「仅使用中允许」(后台不弹窗！点此改始终允许)"
                    } else {
                        "通道2&3：短信广播 + 收件箱后台监听（需设为始终允许）"
                    },
                    isReady = smsBgReady,
                    enabled = remindersEnabled,
                    onClick = {
                        if (smsForegroundOnly) {
                            runCatching { context.startActivity(SpotCheckManager.createAppDetailsSettingsIntent(context)) }
                        } else {
                            onRequestSmsPermission()
                        }
                    }
                )

                // 全品牌通用防拦截检查清单（vivo / OPPO / 华为荣耀 / 小米 / 三星通用）
                OutlinedButton(
                    onClick = { SpotCheckManager.openBackgroundPopupAndAutostartSettings(context) },
                    enabled = remindersEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("开启「自启动 + 后台弹出界面」（防后台被杀不弹窗必开） →", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showUniversalGuide = !showUniversalGuide }
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "💡 为什么有时后台不自动弹窗、打开 App 才弹？（必看 3 项设置）",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showUniversalGuide) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        if (showUniversalGuide) {
                            Text(
                                text = "1. 开启「自启动」与「后台弹出界面 / 锁屏显示」：国产系统（如 vivo / OPPO / 小米 / 荣耀）默认在隔天深度休眠时强杀无自启动应用，并拦截后台弹全屏页。请点上方按钮（或进系统设置 → 应用 → 打卡提醒 → 权限）将「自启动」「后台弹出界面」「锁屏显示」「悬浮窗」全部设为允许。\n" +
                                    "2. 电池设为「允许后台高耗电 / 不限制」+ 多任务卡片加锁🔒：在系统设置 → 电池 → 后台耗电管理中将「打卡提醒」设为允许后台高耗电（不受限制），并在上滑最近任务列表中把本应用卡片下拉加锁。\n" +
                                    "3. 短信权限设为「允许」（勿选空白通行证）：若遇到安卓 13+ 开关呈灰色提示“受限设置”，先在应用详情页右上角「⋮」点「允许受限设置」。",
                                fontSize = 11.sp,
                                lineHeight = 17.sp,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            TextButton(
                                onClick = {
                                    runCatching { context.startActivity(SpotCheckManager.createAppDetailsSettingsIntent(context)) }
                                },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                            ) {
                                Text("打开本应用系统详情与权限页 →", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // 未确认追呼间隔档位
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("收到短信未确认提醒频率", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "每 ${config.chaseIntervalMinutes} 分钟",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(3, 5, 10).forEach { mins ->
                        FilterChip(
                            selected = config.chaseIntervalMinutes == mins,
                            onClick = {
                                onSaveConfig(config.copy(chaseIntervalMinutes = mins))
                                Toast.makeText(context, "未确认提醒间隔已设为每 ${mins} 分钟", Toast.LENGTH_SHORT).show()
                            },
                            label = {
                                Text(if (mins == 5) "${mins}分钟*" else "${mins}分钟", fontSize = 12.sp)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // 关键词展开编辑
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showKeywordEditor = !showKeywordEditor }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "触发关键词（已设 ${config.keywords.size} 个 · 纯本地匹配）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = config.keywords.take(4).joinToString("、") +
                                if (config.keywords.size > 4) " 等" else "",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = if (showKeywordEditor) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (showKeywordEditor) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        config.keywords.forEach { kw ->
                            InputChip(
                                selected = true,
                                onClick = {
                                    if (config.keywords.size <= 1) {
                                        Toast.makeText(context, "至少保留 1 个触发关键词", Toast.LENGTH_SHORT).show()
                                    } else {
                                        onSaveConfig(config.copy(keywords = config.keywords.filterNot { it == kw }))
                                    }
                                },
                                label = { Text(kw, fontSize = 11.sp) },
                                trailingIcon = {
                                    Icon(Icons.Default.Close, contentDescription = "删除", modifier = Modifier.size(14.dp))
                                }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = newKeyword,
                            onValueChange = { if (it.length <= 20) newKeyword = it },
                            label = { Text("新增地方平台关键词（如：粤省事核查）", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
                        )
                        Button(
                            onClick = {
                                val clean = newKeyword.trim()
                                if (clean.length < 2) {
                                    Toast.makeText(context, "关键词至少输入 2 个字", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                onSaveConfig(config.copy(keywords = (config.keywords + clean).distinct()))
                                newKeyword = ""
                            }
                        ) {
                            Text("添加")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Checkbox(
                                checked = config.monitorOtherAppNotifications,
                                onCheckedChange = { checked ->
                                    onSaveConfig(config.copy(monitorOtherAppNotifications = checked))
                                }
                            )
                            Text(
                                text = "同时监听非短信 App 通知（默认仅监听系统短信防误报）",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        TextButton(
                            onClick = {
                                onSaveConfig(config.copy(keywords = SpotCheckConfig.DEFAULT_KEYWORDS))
                                Toast.makeText(context, "已恢复默认核查关键词", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("恢复默认", fontSize = 11.sp)
                        }
                    }
                }

                if (lastEventSummary.isNotBlank()) {
                    Text(
                        text = "最近触发：$lastEventSummary",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                // 真机连通自检：立即扫描最近 45 分钟标准安卓收件箱短信
                OutlinedButton(
                    onClick = {
                        if (!SpotCheckManager.isReadSmsGranted(context)) {
                            onRequestSmsPermission()
                            return@OutlinedButton
                        }
                        coroutineScope.launch {
                            val report = withContext(Dispatchers.IO) {
                                SpotCheckManager.scanRecentInboxSms(context, "手动收件箱自检")
                            }
                            val msg = when {
                                report.matchedSpotCheck ->
                                    "已在收件箱捕获未过期的限时打卡短信并触发提醒！"
                                report.totalRecentSmsCount == 0 ->
                                    "近45分钟收件箱读到 0 条短信。若您刚收到短信仍为0，请在应用权限页确认「短信」设为「允许」（勿选空白通行证），并检查系统信息 App 是否开启了验证码/信息保护拦截。"
                                else ->
                                    "收件箱通道正常！近45分钟共读到 ${report.totalRecentSmsCount} 条短信（含 ${report.bracketNoticeSmsCount} 条通知类短信，当前无新的未过期未处理待办）"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    },
                    enabled = remindersEnabled,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("真机自检：扫描最近 45 分钟收到的真实短信", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }

                // 一键模拟收到核查短信测试（展示琥珀暖橙色低调隐私弹窗）
                Button(
                    onClick = onSimulateSpotCheck,
                    enabled = remindersEnabled,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFD97706),
                        contentColor = Color.White
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Notifications,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("一键模拟收到短信提醒测试（琥珀色低调弹窗）", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
