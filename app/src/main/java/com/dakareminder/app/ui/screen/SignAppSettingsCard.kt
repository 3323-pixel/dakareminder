package com.dakareminder.app.ui.screen

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dakareminder.app.data.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SignApp(val packageName: String, val label: String)

@Composable
fun SignAppSettingsCard(embedded: Boolean = false) {
    val context = LocalContext.current
    val repository = remember(context) { SettingsRepository(context) }
    val selected by repository.signAppPackage.collectAsState(SettingsRepository.DEFAULT_SIGN_APP_PACKAGE)
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<SignApp>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var expandWebInput by remember { mutableStateOf(false) }
    var webUrlInput by remember { mutableStateOf("") }
    var webUrlError by remember { mutableStateOf<String?>(null) }

    val selectedName = remember(selected, apps) {
        SettingsRepository.resolveDisplayName(context, selected)
    }

    LaunchedEffect(choosing) {
        if (!choosing) return@LaunchedEffect
        loading = true
        error = null
        search = ""
        expandWebInput = false
        webUrlError = null
        webUrlInput = SettingsRepository.extractWebUrl(selected)
        try {
            apps = withContext(Dispatchers.IO) {
                context.packageManager.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
                ).map { SignApp(it.activityInfo.packageName, it.loadLabel(context.packageManager).toString()) }
                    .filter { it.packageName != context.packageName }
                    .distinctBy { it.packageName }
                    .sortedBy { it.label }
            }
        } catch (e: Exception) {
            error = "无法读取应用列表，请稍后重试"
        } finally {
            loading = false
        }
    }

    if (embedded) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "打卡跳转平台",
                    fontSize = 14.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
                )
                Text(
                    text = selectedName,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilledTonalButton(
                onClick = { choosing = true },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text("更换", fontSize = 12.sp)
            }
        }
    } else {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("打卡应用", style = MaterialTheme.typography.titleMedium)
                Text("当前：$selectedName")
                Text("提醒页或首页点击“去打卡”时打开所选平台（支持本机任意已装应用、网页链接或仅提醒不跳转），完成后仍需返回本应用确认。")
                OutlinedButton(onClick = { choosing = true }) { Text("选择打卡应用") }
            }
        }
    }

    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("选择打卡应用") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(search, { search = it }, label = { Text("搜索应用") }, singleLine = true)
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    val filtered = apps.filter { it.label.contains(search, true) || it.packageName.contains(search, true) }
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        if (search.isBlank()) {
                            item(key = "__manual_only__") {
                                ListItem(
                                    headlineContent = { Text("仅提醒，不自动跳转") },
                                    supportingContent = { Text("适合独立监管机或习惯手动切桌面 App", fontSize = 11.sp) },
                                    trailingContent = {
                                        if (SettingsRepository.isManualOnly(selected)) {
                                            Text("已选", color = MaterialTheme.colorScheme.primary)
                                        }
                                    },
                                    modifier = Modifier.clickable {
                                        scope.launch {
                                            repository.setSignAppPackage(SettingsRepository.SIGN_MODE_MANUAL_ONLY)
                                            choosing = false
                                        }
                                    }
                                )
                                HorizontalDivider()
                            }
                            item(key = "__custom_web__") {
                                Column {
                                    ListItem(
                                        headlineContent = { Text("自定义打卡网页链接", color = MaterialTheme.colorScheme.primary) },
                                        supportingContent = { Text("适合各地 H5 / 浏览器网页打卡平台", fontSize = 11.sp) },
                                        trailingContent = {
                                            Text(
                                                if (SettingsRepository.isWebUrl(selected)) "已选" else if (expandWebInput) "收起" else "配置",
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        },
                                        modifier = Modifier.clickable { expandWebInput = !expandWebInput }
                                    )
                                    if (expandWebInput) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            OutlinedTextField(
                                                value = webUrlInput,
                                                onValueChange = { webUrlInput = it; webUrlError = null },
                                                label = { Text("网页地址 (https://...)") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            webUrlError?.let {
                                                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                            }
                                            Button(
                                                onClick = {
                                                    val target = SettingsRepository.buildWebTarget(webUrlInput)
                                                    if (target == null) {
                                                        webUrlError = "请输入有效的 http/https 网址"
                                                    } else {
                                                        scope.launch {
                                                            repository.setSignAppPackage(target)
                                                            choosing = false
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text("保存打卡网页")
                                            }
                                        }
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                        if (!loading && error == null && filtered.isEmpty()) {
                            item(key = "__empty__") {
                                Text("没有找到可打开的应用", modifier = Modifier.padding(vertical = 8.dp))
                            }
                        }
                        items(filtered, key = { it.packageName }) { app ->
                            ListItem(
                                headlineContent = { Text(app.label) },
                                supportingContent = { Text(app.packageName) },
                                trailingContent = {
                                    if (selected == app.packageName) {
                                        Text("已选", color = MaterialTheme.colorScheme.primary)
                                    }
                                },
                                modifier = Modifier.clickable {
                                    scope.launch {
                                        try {
                                            repository.setSignAppPackage(app.packageName)
                                            choosing = false
                                        } catch (e: Exception) {
                                            error = "保存失败，请重试"
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("取消") } }
        )
    }
}
