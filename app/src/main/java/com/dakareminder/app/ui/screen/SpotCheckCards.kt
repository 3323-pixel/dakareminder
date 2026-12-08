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
 * 首页权限引导提示卡：当用户尚未开启通知栏监听 / 短信读取 / 小米专属「通知类短信」时直接显示一键直达按钮，
 * 全部就绪后自动隐藏，彻底避免用户升级后漏开权限导致真机收不到提醒。
 */
@Composable
fun SpotCheckSetupBanner(
    notificationListenerGranted: Boolean,
    smsPermissionGranted: Boolean,
    xiaomiServiceSmsState: SpotCheckManager.XiaomiServiceSmsState,
    onRequestNotificationListener: () -> Unit,
    onRequestSmsPermission: () -> Unit,
    onOpenXiaomiServiceSms: () -> Unit,
    onDismissSession: () -> Unit
) {
    val isXiaomi = SpotCheckManager.isXiaomiDevice()
    val needXiaomiServiceSms = isXiaomi && xiaomiServiceSmsState != SpotCheckManager.XiaomiServiceSmsState.ALLOWED
    if (notificationListenerGranted && smsPermissionGranted && !needXiaomiServiceSms) return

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
                    text = "短信限时提醒 · 需开启以下权限生效",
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
                text = if (isXiaomi) {
                    "小米澎湃 OS 会将【…平台】开头的通知短信（含本机双卡互发测试）归为「通知类短信」，请完成下方一键授权："
                } else {
                    "开启通知栏与短信读取权限后，收到核查/签到短信将立即破除静音弹出琥珀色「打卡提醒」："
                },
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
                    Text("1. 一键开启「通知栏监听」（锁屏/后台捕获）", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (!smsPermissionGranted) {
                Button(
                    onClick = onRequestSmsPermission,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD97706), contentColor = Color.White)
                ) {
                    Text("2. 一键授权「读取与接收短信」（支持本机双卡互发）", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (needXiaomiServiceSms) {
                OutlinedButton(
                    onClick = onOpenXiaomiServiceSms,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, accent)
                ) {
                    Text(
                        text = "小米必开：直达权限页将「通知类短信」设为始终允许 →",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )
                }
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
    val platformButtonText = when {
        isManualOnly -> "去官方平台打卡"
        SettingsRepository.isWebUrl(signAppTarget) -> "打开网页打卡"
        else -> "去「${SettingsRepository.resolveShortPlatformName(context, signAppTarget)}」打卡"
    }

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
                    } else {
                        "未回本应用确认前，将每 ${chaseIntervalMinutes} 分钟（最后20分钟每5分钟）继续提醒"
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
 * 设置页「突击核查短信强提醒」配置卡（双通道授权状态 + 小米澎湃OS指引 + 关键词管理 + 一键模拟测试）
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
    val isXiaomi = remember { SpotCheckManager.isXiaomiDevice() }
    var xiaomiServiceSmsState by remember { mutableStateOf(SpotCheckManager.getXiaomiServiceSmsState(context)) }
    var newKeyword by remember { mutableStateOf("") }
    var showXiaomiGuide by remember { mutableStateOf(isXiaomi) }
    var showKeywordEditor by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                xiaomiServiceSmsState = SpotCheckManager.getXiaomiServiceSmsState(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val xiaomiReady = !isXiaomi || xiaomiServiceSmsState == SpotCheckManager.XiaomiServiceSmsState.ALLOWED
    val anyChannelReady = notificationListenerGranted || (smsPermissionGranted && xiaomiReady)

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
                                    notificationListenerGranted && smsPermissionGranted && xiaomiReady -> "三通道守护中"
                                    anyChannelReady -> "部分通道已开"
                                    isXiaomi && smsPermissionGranted && !xiaomiReady -> "缺小米通知短信权限"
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

                // 三通道权限状态与一键授权
                Text(
                    text = "监听通道授权（建议全部点亮，本机双卡互发与 1068 平台全兼容）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                PermissionStatusRow(
                    title = "通道1：通知栏监听（后台/熄屏捕获状态栏短信）",
                    isReady = notificationListenerGranted,
                    enabled = remindersEnabled,
                    onClick = onRequestNotificationListener
                )

                PermissionStatusRow(
                    title = "通道2&3：短信广播 + 收件箱实时监听（前台双卡互发必开）",
                    isReady = smsPermissionGranted,
                    enabled = remindersEnabled,
                    onClick = onRequestSmsPermission
                )

                if (isXiaomi) {
                    PermissionStatusRow(
                        title = "小米专属：允许「通知类短信」（捕获【…平台】短信必开）",
                        isReady = xiaomiServiceSmsState == SpotCheckManager.XiaomiServiceSmsState.ALLOWED,
                        enabled = remindersEnabled,
                        onClick = { SpotCheckManager.openXiaomiPermissionEditor(context) }
                    )
                }

                // 小米 MIUI / HyperOS 侧载与 1068 通知类短信专项提示
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showXiaomiGuide = !showXiaomiGuide }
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
                                text = "💡 小米澎湃OS / 安卓13+ 开启权限必看（受限设置 & 1068通知短信）",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showXiaomiGuide) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        if (showXiaomiGuide) {
                            Text(
                                text = "1. 为什么本机双卡互发【…平台】短信没响？\n" +
                                    "因为停留在短信对话页发消息时系统不会弹状态栏通知，且小米会把任何带【…】通知字样的短信归为「通知类短信」默认隐藏。只需点上方「小米专属：允许通知类短信」，在权限页把「短信」和「通知类短信」都设为始终允许即可立即读到！\n" +
                                    "2. 若开启「通知栏监听」时开关呈灰色提示“受限设置”：\n" +
                                    "请先点下方打开应用系统详情页 → 右上角「⋮」（或滑到最底部）→ 选择「允许受限设置」，返回即可开启。",
                                fontSize = 11.sp,
                                lineHeight = 17.sp,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = { SpotCheckManager.openXiaomiPermissionEditor(context) },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                ) {
                                    Text("直达小米权限页（开通知类短信） →", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                TextButton(
                                    onClick = {
                                        val detailIntent = Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                        runCatching { context.startActivity(detailIntent) }
                                    },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                ) {
                                    Text("应用详情（解受限设置） →", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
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
                    listOf(5, 10, 15).forEach { mins ->
                        FilterChip(
                            selected = config.chaseIntervalMinutes == mins,
                            onClick = {
                                onSaveConfig(config.copy(chaseIntervalMinutes = mins))
                                Toast.makeText(context, "核查追呼间隔已设为每 ${mins} 分钟", Toast.LENGTH_SHORT).show()
                            },
                            label = {
                                Text(if (mins == 10) "${mins}分钟*" else "${mins}分钟", fontSize = 12.sp)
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

                // 真机连通自检：立即扫描最近 45 分钟系统收件箱短信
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
                            xiaomiServiceSmsState = SpotCheckManager.getXiaomiServiceSmsState(context)
                            val msg = when {
                                report.matchedSpotCheck ->
                                    "已在收件箱捕获未过期的限时打卡短信并触发提醒！"
                                isXiaomi && report.bracketNoticeSmsCount == 0 ->
                                    "近45分钟读到 ${report.totalRecentSmsCount} 条普通短信、0 条【…】通知短信。若刚发过测试短信仍为0，请点上方「小米专属：允许通知类短信」设为始终允许！"
                                else ->
                                    "收件箱通道正常！近45分钟共读到 ${report.totalRecentSmsCount} 条短信（含 ${report.bracketNoticeSmsCount} 条【…】通知短信，当前无新的未处理待办）"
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
