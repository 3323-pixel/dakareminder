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
import com.dakareminder.app.data.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SignApp(val packageName: String, val label: String)

@Composable
fun SignAppSettingsCard() {
    val context = LocalContext.current
    val repository = remember(context) { SettingsRepository(context) }
    val selected by repository.signAppPackage.collectAsState(SettingsRepository.DEFAULT_SIGN_APP_PACKAGE)
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<SignApp>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val selectedName = remember(selected, apps) {
        runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(selected, 0)).toString() }
            .getOrElse { if (selected == SettingsRepository.DEFAULT_SIGN_APP_PACKAGE) "微信（未安装）" else "$selected（未安装）" }
    }

    LaunchedEffect(choosing) {
        if (!choosing) return@LaunchedEffect
        loading = true
        error = null
        search = ""
        try {
            apps = withContext(Dispatchers.IO) {
                context.packageManager.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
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

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("打卡应用", style = MaterialTheme.typography.titleMedium)
            Text("当前：$selectedName")
            Text("提醒页点击“去打卡”时打开所选应用，打卡完成后仍需返回本应用确认。")
            OutlinedButton(onClick = { choosing = true }) { Text("选择打卡应用") }
        }
    }

    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("选择打卡应用") },
            text = {
                Column {
                    OutlinedTextField(search, { search = it }, label = { Text("搜索应用") }, singleLine = true)
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    val filtered = apps.filter { it.label.contains(search, true) || it.packageName.contains(search, true) }
                    if (!loading && error == null && filtered.isEmpty()) Text("没有找到可打开的应用")
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(filtered, key = { it.packageName }) { app ->
                            ListItem(
                                headlineContent = { Text(app.label) },
                                supportingContent = { Text(app.packageName) },
                                trailingContent = { if (selected == app.packageName) Text("已选") },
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
