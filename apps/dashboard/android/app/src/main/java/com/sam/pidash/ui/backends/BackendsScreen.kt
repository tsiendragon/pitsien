package com.sam.pidash.ui.backends

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.sam.pidash.PiDashApp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.remote.DashboardClient
import com.sam.pidash.data.repo.PiDashRepository
import com.sam.pidash.data.local.CodeFontScale
import com.sam.pidash.data.local.SettingsPrefs
import com.sam.pidash.data.local.VoiceHand
import com.sam.pidash.domain.model.AppFontScale
import com.sam.pidash.domain.model.AppTheme
import com.sam.pidash.domain.model.Backend
import com.sam.pidash.domain.model.ConnectionState
import com.sam.pidash.ui.common.AppVersionLabel
import com.sam.pidash.ui.common.CompactPageHeader
import com.sam.pidash.ui.common.PiTextField
import com.sam.pidash.ui.common.PrimaryCreateAction
import com.sam.pidash.ui.common.SegmentedTabs
import com.sam.pidash.ui.common.GroupedCard
import com.sam.pidash.ui.common.MetaText
import com.sam.pidash.ui.common.SectionLabel
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.common.backendOriginLabel
import com.sam.pidash.ui.common.liveConnectionLabel
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Tints
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Radii
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BackendsScreen(repo: PiDashRepository, onBack: () -> Unit) {
    val backends by repo.backends.collectAsState()
    val connection by repo.connection.collectAsState()
    val liveStates by repo.live.backendStates.collectAsState()
    val scope = rememberCoroutineScope()
    var showAdd by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val notifier = remember { (context.applicationContext as PiDashApp).notifier }
    val displayPrefs = remember { (context.applicationContext as PiDashApp).displayPrefs }
    val settingsPrefs = remember { (context.applicationContext as PiDashApp).settingsPrefs }
    val cache = remember { (context.applicationContext as PiDashApp).liveDetailCache }
    val fontScale by displayPrefs.fontScale.collectAsState()
    val theme by displayPrefs.theme.collectAsState()
    val codeScale by settingsPrefs.codeScale.collectAsState()
    val collapseKeyboard by settingsPrefs.collapseKeyboard.collectAsState()
    val voiceHand by settingsPrefs.voiceHand.collectAsState()
    val voiceFabPosition by settingsPrefs.voiceFabPosition.collectAsState()
    val voicePolish by settingsPrefs.voicePolish.collectAsState()
    val voicePolishContext by settingsPrefs.voicePolishContext.collectAsState()
    val voiceAsrContextEnabled by settingsPrefs.voiceAsrContext.collectAsState()
    var editing by remember { mutableStateOf<Backend?>(null) }
    var deleting by remember { mutableStateOf<Backend?>(null) }
    var alertsEnabled by remember { mutableStateOf(notifier.prefs.enabled) }
    var showModelProviders by remember { mutableStateOf(false) }
    var alertsNeedsPermission by remember { mutableStateOf(false) }
    // Android 13+: ask once, after saying why. The system dialog is a one-shot; a user who
    // says no can still turn it on from system settings, so we link there instead of
    // re-prompting in a loop.
    var alertsRationale by remember { mutableStateOf(false) }
    // Android 13+: enabling alerts asks for the runtime permission instead of failing silently.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        alertsNeedsPermission = !granted
        if (granted) { notifier.prefs.enabled = true; alertsEnabled = true }
    }

    if (showModelProviders) {
        ModelProvidersScreen(
            repo = repo,
            backends = backends,
            initialBackendId = backends.firstOrNull()?.id.orEmpty(),
            onBack = { showModelProviders = false },
        )
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            CompactPageHeader(
                title = "设置",
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", modifier = Modifier.size(20.dp))
                    }
                },
                actions = { AppVersionLabel() },
            )
        },
        floatingActionButton = {
            PrimaryCreateAction("添加服务器") { showAdd = true }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = Spacing.md),
            contentPadding = PaddingValues(top = Spacing.sm, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            item { SectionLabel("显示") }
            item {
                GroupedCard {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        Text("外观", style = PiType.callout, maxLines = 1)
                        Text(
                            "默认跟随系统的深浅色设置；也可以只让本 App 固定一种，页面与状态栏会一起切换。",
                            style = PiType.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SegmentedTabs(
                            options = AppTheme.entries.map { it.storageValue to it.label },
                            selected = theme.storageValue,
                            onSelect = { value -> AppTheme.fromStorage(value).let(displayPrefs::setTheme) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline))
                        Text("字体大小", style = PiType.callout, maxLines = 1)
                        Text(
                            "默认跟随系统字号，可再整体缩小或放大；仅影响本 App，重启后保留。",
                            style = PiType.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SegmentedTabs(
                            options = AppFontScale.entries.map { it.storageValue to it.label },
                            selected = fontScale.storageValue,
                            onSelect = { value -> AppFontScale.fromStorage(value).let(displayPrefs::setFontScale) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline))
                        Text("代码字号", style = PiType.callout, maxLines = 1)
                        Text(
                            "只影响代码块、工具输出和运行页；正文仍跟随上面的字体大小。",
                            style = PiType.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SegmentedTabs(
                            options = CodeFontScale.entries.map { it.storageValue to it.label },
                            selected = codeScale.storageValue,
                            onSelect = { value -> CodeFontScale.fromStorage(value).let(settingsPrefs::setCodeScale) },
                        )
                    }
                }
            }
            item { SectionLabel("输入") }
            item {
                GroupedCard {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            Text("发送后收起键盘", style = PiType.callout, maxLines = 1)
                            Text(
                                "只在消息成功交给服务器后收起；失败时保留输入和键盘，方便重试。",
                                style = PiType.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = collapseKeyboard, onCheckedChange = settingsPrefs::setCollapseKeyboard)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            Text("识别后润色", style = PiType.callout, maxLines = 1)
                            Text(
                                "用服务器配置的小模型修正同音字、断句和标点；失败或超时会保留原始识别。",
                                style = PiType.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = voicePolish, onCheckedChange = settingsPrefs::setVoicePolish)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            Text("润色参考最近对话", style = PiType.callout, maxLines = 1)
                            Text(
                                "只发送最近几条消息的片段、当前草稿和会话目录；关闭后仍润色，但不带上下文。",
                                style = PiType.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = voicePolishContext && voicePolish,
                            enabled = voicePolish,
                            onCheckedChange = settingsPrefs::setVoicePolishContext,
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            Text("语音识别参考技术上下文", style = PiType.callout, maxLines = 1)
                            Text(
                                "把少量会话术语、当前草稿和最近几条对话随音频发给识别模型，帮助区分 API、session、路径等技术词；关闭后只发送音频。",
                                style = PiType.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = voiceAsrContextEnabled, onCheckedChange = settingsPrefs::setVoiceAsrContext)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline))
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        Text("单手语音", style = PiType.callout, maxLines = 1)
                        Text(
                            "开启后语音入口变成输入区上方的悬浮按钮：点击开始/再点结束，按住说话松手结束，上滑免提，左滑取消。按钮半透明，可拖动到合适位置。关闭时仍是输入框里的麦克风按钮。",
                            style = PiType.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SegmentedTabs(
                            options = VoiceHand.entries.map { it.storageValue to it.label },
                            selected = voiceHand.storageValue,
                            onSelect = { value -> VoiceHand.fromStorage(value).let(settingsPrefs::setVoiceHand) },
                        )
                        if (voiceFabPosition != null) {
                            TextButton(onClick = { settingsPrefs.setVoiceFabPosition(null) }) {
                                Text("重置位置")
                            }
                        }
                    }
                    Text(
                        "识别音频会发送给语音识别服务；可选的技术上下文只用于提高识别准确率。识别后的润色文本和可选上下文会发送给已配置的润色模型服务（DashScope / Anthropic API / OpenAI Codex 订阅）；录音本身仍不写入本机或服务器。",
                        modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                        style = PiType.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item { SectionLabel("新会话默认") }
            item { SessionDefaultsCard(settingsPrefs) }
            item { SectionLabel("模型与服务商") }
            item {
                GroupedCard {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        Text("服务商、API Key 与自定义模型", style = PiType.callout, maxLines = 1)
                        Text(
                            "在 App 内添加 OpenAI、Anthropic、DashScope、OpenRouter、OpenCode Go、DeepSeek、MiniMax、Gemini、Kimi、GLM 或自定义模型。Key 只写入 Dashboard 主机；订阅登录仍由 pi 管理。",
                            style = PiType.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { showModelProviders = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("打开模型与服务商") }
                    }
                }
            }
            item { SectionLabel("本地缓存") }
            item { CacheCard(settingsPrefs, cache, repo) }
            item { SectionLabel("服务器") }
            if (backends.isNotEmpty()) item {
                Text(
                    "点一行可编辑名称、地址与凭据；删除会同时清除本机授权与缓存。",
                    style = PiType.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.xs),
                )
            }
            if (backends.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(vertical = Spacing.xl)) {
                        Text(
                            "还没有服务器\n点右下角 + 添加一台",
                            modifier = Modifier.align(Alignment.Center),
                            style = PiType.footnote,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            items(backends, key = { it.id }) { backend ->
                GroupedCard {
                    Row(
                        Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.xs, top = Spacing.md, bottom = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            Modifier.weight(1f).clickable { editing = backend },
                            verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
                        ) {
                            Text(
                                backend.name,
                                style = PiType.rowTitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                backendOriginLabel(backend.baseUrl),
                                style = PiType.monoMicro,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                            ) {
                                ConnectionDot(connection[backend.id] ?: ConnectionState.Disconnected)
                                Text(
                                    "Chat：" + connectionLabel(connection[backend.id]),
                                    style = PiType.caption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            MetaText(liveConnectionLabel(liveStates[backend.id]), maxLines = 1)
                        }
                        IconButton(onClick = { deleting = backend }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "删除",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            item { SectionLabel("通知") }
            item {
                GroupedCard {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            Text("后台会话提醒", style = PiType.callout, maxLines = 1)
                            Text(
                                "会话完成或等你回答时发系统通知。仅在 App 仍在运行且退到后台时生效，" +
                                    "不含消息正文、命令或路径；进程被系统回收后不再提醒。",
                                style = PiType.caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = alertsEnabled, onCheckedChange = { want ->
                            if (!want) {
                                notifier.prefs.enabled = false
                                alertsEnabled = false
                                alertsNeedsPermission = false
                                return@Switch
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                alertsRationale = true
                            } else {
                                notifier.prefs.enabled = true
                                alertsEnabled = true
                            }
                        })
                    }
                    if (alertsNeedsPermission) Row(
                        Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.sm, bottom = Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "系统未授予通知权限，提醒不会出现。",
                            style = PiType.caption,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            runCatching { context.startActivity(intent) }
                        }) { Text("打开设置", style = PiType.caption) }
                    }
                }
            }
            if (alertsEnabled) {
                item { NotificationDetailsCard(notifier.prefs) }
            }
            item { SectionLabel("关于") }
            item { AboutCard(backends, connection, liveStates, cache, notifier.prefs) }
        }
    }

    if (alertsRationale) {
        AlertDialog(shape = Radii.sheet,
            onDismissRequest = { alertsRationale = false },
            title = { Text("允许本应用发送通知？", style = PiType.pageTitle) },
            text = {
                Text(
                    "开启后，会话跑完或 Agent 等你回答时会发一条系统通知。通知只包含会话标题与状态，" +
                        "不含消息正文、命令或路径；仅在 App 仍存活并退到后台时生效。",
                    style = PiType.footnote,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    alertsRationale = false
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }) { Text("继续") }
            },
            dismissButton = { TextButton(onClick = { alertsRationale = false }) { Text("暂不") } },
        )
    }

    if (showAdd) {
        BackendDialog(
            initial = null,
            onDismiss = { showAdd = false },
            onSave = { name, url, token ->
                scope.launch {
                    repo.addBackend(name, url, token)
                    showAdd = false
                }
            },
        )
    }
    editing?.let { backend ->
        BackendDialog(
            initial = backend,
            onDismiss = { editing = null },
            onSave = { name, url, token ->
                scope.launch {
                    repo.updateBackend(
                        backend.copy(
                            name = name.trim().ifBlank { url.trim().trimEnd('/') },
                            baseUrl = url.trim().trimEnd('/'),
                            token = token.trim(),
                        ),
                    )
                    editing = null
                }
            },
            onOpenInBrowser = {
                val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(backend.baseUrl))
                runCatching { context.startActivity(intent) }
            },
        )
    }
    deleting?.let { backend ->
        AlertDialog(shape = Radii.sheet,
            onDismissRequest = { deleting = null },
            title = { Text("删除这台服务器？", style = PiType.pageTitle) },
            text = {
                Text(
                    "将删除「${backend.name}」的本机配置、授权与缓存；服务器上的会话不会被删除。重新添加需要再配对一次。",
                    style = PiType.footnote,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch { repo.removeBackend(backend.id) }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ConnectionDot(state: ConnectionState) {
    val color = when (state) {
        ConnectionState.Connected -> MaterialTheme.colorScheme.secondary
        ConnectionState.Connecting -> MaterialTheme.colorScheme.primary
        ConnectionState.Error -> MaterialTheme.colorScheme.error
        ConnectionState.Disconnected -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
    }
    StatusDot(color, size = 7.dp)
}

private fun connectionLabel(state: ConnectionState?): String = when (state) {
    ConnectionState.Connected -> "已连接"
    ConnectionState.Connecting -> "连接中…"
    ConnectionState.Error -> "连接失败（自动重试中）"
    ConnectionState.Disconnected -> "未连接"
    null -> "未连接"
}

@Composable
private fun BackendDialog(
    initial: Backend?,
    onDismiss: () -> Unit,
    onSave: (name: String, url: String, token: String) -> Unit,
    onOpenInBrowser: (() -> Unit)? = null,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember(initial) { mutableStateOf(initial?.baseUrl ?: "https://") }
    var token by remember(initial) { mutableStateOf(initial?.token.orEmpty()) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(shape = Radii.sheet,
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加服务器" else "编辑服务器", style = PiType.pageTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                PiTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "名称（可留空）",
                    modifier = Modifier.fillMaxWidth(),
                )
                PiTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = "地址",
                    placeholder = "https://pi.example.com",
                    modifier = Modifier.fillMaxWidth(),
                )
                PiTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = "凭据（可留空）",
                    modifier = Modifier.fillMaxWidth(),
                )
                if (onOpenInBrowser != null) TextButton(onClick = onOpenInBrowser) { Text("在浏览器打开") }
                testResult?.let {
                    Text(it, style = PiType.footnote)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = url.isNotBlank() && !testing,
                onClick = { onSave(name, url, token) },
            ) { Text("保存") }
        },
        dismissButton = {
            Row {
                TextButton(
                    enabled = !testing && url.isNotBlank(),
                    onClick = {
                        testing = true
                        testResult = null
                        scope.launch {
                            testResult = DashboardClient.testConnection(url, token)
                                .getOrElse { "失败：${it.message ?: it::class.simpleName}" }
                            testing = false
                        }
                    },
                ) { Text(if (testing) "测试中…" else "测试") }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}
