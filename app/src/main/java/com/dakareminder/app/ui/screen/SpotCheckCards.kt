package com.dakareminder.app.ui.screen

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.SpotCheckTask
import com.dakareminder.app.util.SpotCheckConfig
import com.dakareminder.app.util.SpotCheckSmsParser

/**
 * 首页置顶红色高优先级「紧急突击核查倒计时」卡片（秒级实时倒计时 + 直达官方平台 + 算术验证确认）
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
    val remainMs = task.deadlineMillis - nowMillis
    val isExpired = remainMs <= 0L
    val deadlineText = SpotCheckSmsParser.formatDeadlineHms(task.deadlineMillis, nowMillis)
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
        isManualOnly -> "去官方平台"
        SettingsRepository.isWebUrl(signAppTarget) -> "打开核查网页"
        else -> "去「${SettingsRepository.resolveShortPlatformName(context, signAppTarget)}」"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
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
                        text = if (isExpired) "⚠️ 突击核查已超时" else "🚨 紧急突击核查待办",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.error
                    ) {
                        Text(
                            text = if (task.isSimulatedTest) "模拟测试" else task.sourceChannel,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onError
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
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            // 醒目倒计时条
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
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
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = "截止 $deadlineText",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            // 完整短信原文展示
            Text(
                text = task.rawBody,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            Text(
                text = if (isExpired) {
                    "本次核查截止时刻已过；如您实际已在截止前完成签到，可点击下方按钮解除此提醒卡片。"
                } else {
                    "未回本应用确认前，系统将每 ${chaseIntervalMinutes} 分钟（最后20分钟加密为每5分钟）及截止前 30/15/5/2 分钟破除静音持续追呼。"
                },
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
            )

            if (isExpired) {
                Button(
                    onClick = onDismissTestOrExpired,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("知道了，关闭此核查提示", fontWeight = FontWeight.Bold)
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
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            Text(platformButtonText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }

                    Button(
                        onClick = onConfirmComplete,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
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
    var newKeyword by remember { mutableStateOf("") }
    var showXiaomiGuide by remember { mutableStateOf(false) }
    var showKeywordEditor by remember { mutableStateOf(false) }

    val anyChannelReady = notificationListenerGranted || smsPermissionGranted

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
                            text = "突击核查短信强提醒",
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
                                    notificationListenerGranted && smsPermissionGranted -> "双通道守护中"
                                    anyChannelReady -> "单通道已就绪"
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
                        text = "收到「信息化核查 / 人脸签到」等 106 突击短信立即破除静音响铃，并自动提取截止时间每 ${config.chaseIntervalMinutes} 分钟追呼",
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

                // 双通道权限状态与一键授权
                Text(
                    text = "监听通道授权（建议两项全开，互为双保险）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                PermissionStatusRow(
                    title = "通道1：通知栏读取（推荐 · 破小米1068拦截）",
                    isReady = notificationListenerGranted,
                    enabled = remindersEnabled,
                    onClick = onRequestNotificationListener
                )

                PermissionStatusRow(
                    title = "通道2：原生短信广播（熄屏兜底双保险）",
                    isReady = smsPermissionGranted,
                    enabled = remindersEnabled,
                    onClick = onRequestSmsPermission
                )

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
                                text = "1. 若开启「通知栏读取」时开关呈灰色提示“受限设置”：\n" +
                                    "请点下方「打开本应用系统详情页」，点右上角「⋮」（或滑到最底部）选择「允许受限设置」，返回即可正常开启。\n" +
                                    "2. 小米手机会把 1068 开头的平台短信归为「通知类短信」：\n" +
                                    "开启「通道1 通知栏读取」即可直接捕获（请确保系统短信 App 未关闭新消息通知）；若同时用通道2，请在应用权限页额外把「通知类短信」设为允许。",
                                fontSize = 11.sp,
                                lineHeight = 17.sp,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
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
                                Text("打开本应用系统详情页（解除受限设置 / 开启通知类短信） →", fontSize = 11.sp, fontWeight = FontWeight.Bold)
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
                    Text("收到核查后未确认追呼频率", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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

                // 一键模拟收到核查短信测试
                Button(
                    onClick = onSimulateSpotCheck,
                    enabled = remindersEnabled,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Notifications,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("一键模拟收到「1小时人脸核查短信」强提醒测试", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
