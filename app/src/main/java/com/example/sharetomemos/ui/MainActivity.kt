package com.example.sharetomemos.ui

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.sharetomemos.data.MemosApiProfile
import com.example.sharetomemos.data.MemosPrefs
import com.example.sharetomemos.network.MemosClient
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = MemosPrefs(this)
        val versionLabel = runCatching {
            val info = packageManager.getPackageInfo(packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
            "v${info.versionName} (Build $code)"
        }.getOrDefault("v2.0")

        setContent {
            MaterialTheme {
                MainConfigScreen(prefs = prefs, versionLabel = versionLabel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainConfigScreen(prefs: MemosPrefs, versionLabel: String) {
    var serverUrl by remember { mutableStateOf(prefs.serverUrl) }
    var accessToken by remember { mutableStateOf(prefs.accessToken) }
    var defaultTags by remember { mutableStateOf(prefs.defaultTags) }
    var visibility by remember { mutableStateOf(prefs.defaultVisibility) }
    var apiProfile by remember { mutableStateOf(prefs.apiProfile) }
    var autoExpandXPost by remember { mutableStateOf(prefs.autoExpandXPost) }
    var autoUnrollXThread by remember { mutableStateOf(prefs.autoUnrollXThread) }
    var autoTranslateXPost by remember { mutableStateOf(prefs.autoTranslateXPost) }
    var autoAttachXImages by remember { mutableStateOf(prefs.autoAttachXImages) }
    var inlineImagesInBody by remember { mutableStateOf(prefs.inlineImagesInBody) }
    var maxAttachImagesText by remember { mutableStateOf(prefs.maxAttachImages.toString()) }
    var quickNote by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun savePrefs() {
        prefs.serverUrl = serverUrl
        prefs.accessToken = accessToken
        prefs.defaultTags = defaultTags
        prefs.defaultVisibility = visibility
        prefs.apiProfile = apiProfile
        prefs.autoExpandXPost = autoExpandXPost
        prefs.autoUnrollXThread = autoUnrollXThread
        prefs.autoTranslateXPost = autoTranslateXPost
        prefs.autoAttachXImages = autoAttachXImages
        prefs.inlineImagesInBody = inlineImagesInBody
        prefs.maxAttachImages = maxAttachImagesText.toIntOrNull()?.coerceIn(1, 30) ?: 4
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Memos 速享设置")
                        Text(
                            text = versionLabel.substringBefore(" "),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("Memos 服务器地址") },
                placeholder = { Text("https://memos.example.com") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = accessToken,
                onValueChange = { accessToken = it },
                label = { Text("Access Token / PAT (或旧版 openId)") },
                placeholder = { Text("memos_pat_...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = defaultTags,
                onValueChange = { defaultTags = it },
                label = { Text("分享时自动追加标签（可留空）") },
                placeholder = { Text("#X #收藏") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text("默认可见性", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("PRIVATE" to "仅自己", "PROTECTED" to "登录可见", "PUBLIC" to "公开").forEach { (key, label) ->
                    FilterChip(
                        selected = visibility == key,
                        onClick = { visibility = key },
                        label = { Text(label) }
                    )
                }
            }

            SettingSwitchRow(
                title = "默认自动抓取 X 推文全文",
                subtitle = "从 X 分享链接时自动拉取完整正文并排版",
                checked = autoExpandXPost,
                onCheckedChange = {
                    autoExpandXPost = it
                    prefs.autoExpandXPost = it
                }
            )

            SettingSwitchRow(
                title = "自动合并 X 连载 (Thread)",
                subtitle = "遇到作者长串连载时自动按顺序合并为一条完整笔记",
                checked = autoUnrollXThread,
                onCheckedChange = {
                    autoUnrollXThread = it
                    prefs.autoUnrollXThread = it
                }
            )

            SettingSwitchRow(
                title = "外文推文自动翻译为中文",
                subtitle = "抓取时优先获取中文翻译结果（无翻译时保留原文）",
                checked = autoTranslateXPost,
                onCheckedChange = {
                    autoTranslateXPost = it
                    prefs.autoTranslateXPost = it
                }
            )

            SettingSwitchRow(
                title = "默认附带推文图片为附件",
                subtitle = "检测到推文配图时，发送时自动上传至 Memos 附件",
                checked = autoAttachXImages,
                onCheckedChange = {
                    autoAttachXImages = it
                    prefs.autoAttachXImages = it
                }
            )

            if (autoAttachXImages) {
                SettingSwitchRow(
                    title = "图文混排（插回原文位置）",
                    subtitle = "上传附件后自动替换正文中的 [[IMG_N]] 占位符为内嵌图片",
                    checked = inlineImagesInBody,
                    onCheckedChange = {
                        inlineImagesInBody = it
                        prefs.inlineImagesInBody = it
                    }
                )

                OutlinedTextField(
                    value = maxAttachImagesText,
                    onValueChange = { input ->
                        val digits = input.filter { it.isDigit() }.take(2)
                        maxAttachImagesText = digits
                        digits.toIntOrNull()?.let { prefs.maxAttachImages = it }
                    },
                    label = { Text("最多提取配图张数（1 ~ 30，默认 4 张）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2 to "2 张", 4 to "4 张 (推荐)", 8 to "8 张", 12 to "12 张", 20 to "20 张").forEach { (count, label) ->
                        FilterChip(
                            selected = maxAttachImagesText.toIntOrNull() == count,
                            onClick = {
                                maxAttachImagesText = count.toString()
                                prefs.maxAttachImages = count
                            },
                            label = { Text(label) }
                        )
                    }
                }
            }

            Text("API 兼容模式", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MemosApiProfile.entries.forEach { profile ->
                    FilterChip(
                        selected = apiProfile == profile,
                        onClick = { apiProfile = profile },
                        label = { Text(profile.label) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        savePrefs()
                        scope.launch { snackbarHostState.showSnackbar("配置已保存") }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("保存配置")
                }

                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        savePrefs()
                        busy = true
                        scope.launch {
                            val res = MemosClient.testConnection(prefs)
                            busy = false
                            snackbarHostState.showSnackbar(res.message)
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (busy) "探测中..." else "测试并探测版本")
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text("快速测试发送", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = quickNote,
                onValueChange = { quickNote = it },
                label = { Text("输入测试内容") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = !busy && quickNote.isNotBlank(),
                onClick = {
                    savePrefs()
                    busy = true
                    scope.launch {
                        val res = MemosClient.createMemo(prefs, quickNote.trim())
                        busy = false
                        if (res.success) quickNote = ""
                        snackbarHostState.showSnackbar(res.message)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("立即发送到 Memos")
            }

            Text(
                text = "提示：在 X (Twitter) 或浏览器中点击“分享 -> 发送到 Memos”即可悬浮弹窗快速保存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )

            Text(
                text = "Memos 速享 $versionLabel",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 24.dp)
            )
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}
