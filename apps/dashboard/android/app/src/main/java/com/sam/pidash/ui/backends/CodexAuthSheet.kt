package com.sam.pidash.ui.backends

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.repo.PiDashRepository
import com.sam.pidash.domain.model.CodexAuthAttempt
import com.sam.pidash.domain.model.CodexAuthStatus
import com.sam.pidash.ui.common.CopyTextAction
import com.sam.pidash.ui.common.PiTextField
import com.sam.pidash.ui.common.SegmentedTabs
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch

/** Host-side OpenAI Codex subscription login. Only public codes and URLs reach this UI. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CodexAuthSheet(
    repo: PiDashRepository,
    backendId: String,
    providerSignedIn: Boolean,
    onDismiss: () -> Unit,
    onChanged: (String) -> Unit,
) {
    var method by remember { mutableStateOf("device_code") }
    var status by remember { mutableStateOf<CodexAuthStatus?>(null) }
    var loadingStatus by remember { mutableStateOf(true) }
    var attempt by remember { mutableStateOf<CodexAuthAttempt?>(null) }
    var attemptId by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var loggingOut by remember { mutableStateOf(false) }
    var logoutConfirm by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var pollFailure by remember { mutableStateOf(false) }
    var pollGeneration by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val active = attemptId != null && attempt?.terminal != true
    val signedIn = status?.signedIn == true || providerSignedIn

    LaunchedEffect(backendId) {
        repo.live.codexAuthStatus(backendId).fold(
            onSuccess = { status = it },
            onFailure = {
                // providers/keySource remains authoritative on an older Dashboard without this route.
                if (!providerSignedIn) error = "无法读取 Codex 登录状态：${it.message ?: "请更新 Dashboard"}"
            },
        )
        loadingStatus = false
    }

    LaunchedEffect(backendId, attemptId, pollGeneration) {
        val id = attemptId ?: return@LaunchedEffect
        val result = pollCodexAuthAttempt(
            readAttempt = { repo.live.codexAuthAttempt(backendId, id) },
            readStatus = { repo.live.codexAuthStatus(backendId) },
            onAttempt = { next ->
                attempt = next
                error = null
            },
        )
        result.fold(
            onSuccess = { (next, refreshedStatus) ->
                attempt = next
                when (next.status) {
                    "done" -> {
                        status = refreshedStatus ?: CodexAuthStatus(signedIn = true)
                        // Finish all completion work before changing the key can cancel this effect.
                        onChanged("OpenAI Codex 登录成功；重新打开或新建 Pi 会话后生效")
                    }
                    "failed" -> error = next.error ?: "OpenAI Codex 登录失败，请重试"
                    "cancelled" -> error = "登录已取消"
                }
                attemptId = null
            },
            onFailure = {
                pollFailure = true
                error = "读取登录进度失败：${it.message ?: "请重试"}"
            },
        )
    }

    // Closing an in-progress sheet aborts the host login; dismissing after completion does not cancel it.
    DisposableEffect(backendId) {
        onDispose {
            val id = attemptId
            if (id != null) scope.launch(NonCancellable) { repo.live.cancelCodexAuth(backendId, id) }
        }
    }

    fun start() {
        starting = true
        error = null
        attempt = null
        attemptId = null
        pollFailure = false
        scope.launch {
            repo.live.startCodexAuth(backendId, method).fold(
                onSuccess = {
                    attempt = CodexAuthAttempt(status = "working")
                    attemptId = it.attempt
                    starting = false
                },
                onFailure = {
                    starting = false
                    error = "无法开始登录：${it.message ?: "请检查 Dashboard 版本"}"
                },
            )
        }
    }

    fun cancel() {
        val id = attemptId ?: return
        cancelling = true
        error = null
        scope.launch {
            repo.live.cancelCodexAuth(backendId, id).fold(
                onSuccess = {
                    attemptId = null
                    attempt = CodexAuthAttempt(status = "cancelled")
                    error = "登录已取消"
                },
                onFailure = { error = "取消登录失败：${it.message ?: "请重试"}" },
            )
            cancelling = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!starting && !cancelling && !loggingOut) onDismiss() },
        shape = Radii.sheet,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 720.dp)
                .verticalScroll(rememberScrollState()).padding(bottom = Spacing.lg),
        ) {
            Text("登录 OpenAI Codex", style = PiType.pageTitle,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs))
            Text(
                "使用 ChatGPT Plus/Pro 订阅。OAuth 凭据只保存在 Dashboard 主机的 pi 登录存储中，手机不会保存或显示 access/refresh token。",
                style = PiType.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            )
            if (loadingStatus) {
                CircularProgressIndicator(Modifier.padding(Spacing.lg).size(20.dp), strokeWidth = 2.dp)
            } else if (signedIn && !active) {
                Text(
                    buildString {
                        append("已登录 OpenAI Codex 订阅")
                        status?.accountId?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                    },
                    style = PiType.callout.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                )
                TextButton(
                    enabled = !loggingOut,
                    onClick = { logoutConfirm = true },
                    modifier = Modifier.padding(horizontal = Spacing.sm),
                ) { Text(if (loggingOut) "退出中…" else "退出登录", color = MaterialTheme.colorScheme.error) }
            } else if (!active && attempt?.status != "done") {
                SegmentedTabs(
                    options = listOf("device_code" to "Device code（推荐）", "browser" to "浏览器登录"),
                    selected = method,
                    onSelect = { method = it; error = null },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                )
                Text(
                    if (method == "device_code") "开始后在手机显示一次性验证码；在外部浏览器打开验证链接并输入。"
                    else "在外部浏览器授权；如果浏览器不能自动回调，请把地址栏中的完整重定向 URL 或授权码粘贴回来。",
                    style = PiType.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                )
                Button(
                    enabled = !starting,
                    onClick = ::start,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                ) {
                    if (starting) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text(if (attempt?.status == "failed" || attempt?.status == "cancelled") "重新开始登录" else "开始登录")
                }
            }

            attempt?.let { state ->
                val device = state.deviceCode
                if (method == "device_code" && device != null) {
                    CodexLinkBlock(
                        title = "在浏览器输入一次性验证码",
                        code = device.userCode.orEmpty(),
                        url = device.verificationUri.orEmpty(),
                        instructions = device.instructions,
                        expiresInSeconds = device.expiresInSeconds,
                        onOpen = { openExternal(context, device.verificationUri.orEmpty()) },
                    )
                }
                val auth = state.authUrl
                if (method == "browser" && auth != null) {
                    CodexLinkBlock(
                        title = "打开授权链接",
                        code = null,
                        url = auth.url.orEmpty(),
                        instructions = auth.instructions,
                        expiresInSeconds = null,
                        onOpen = { openExternal(context, auth.url.orEmpty()) },
                    )
                }
                state.events.mapNotNull { it.message?.trim()?.takeIf(String::isNotEmpty) }
                    .distinct().takeLast(6).forEach { message ->
                        Text(message, style = PiType.caption, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 2.dp))
                    }
                if (state.status == "needs_code") {
                    state.prompt?.message?.let {
                        Text(it, style = PiType.footnote, modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs))
                    }
                    PiTextField(
                        value = answer,
                        onValueChange = { answer = it },
                        enabled = !submitting,
                        singleLine = false,
                        minLines = 2,
                        modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                        label = "重定向 URL / 授权码",
                        placeholder = state.prompt?.placeholder ?: "粘贴浏览器地址栏的完整 URL",
                    )
                    Button(
                        enabled = answer.isNotBlank() && !submitting,
                        onClick = {
                            val id = attemptId ?: return@Button
                            submitting = true
                            error = null
                            scope.launch {
                                repo.live.answerCodexAuth(backendId, id, answer.trim()).fold(
                                    onSuccess = { answer = "" },
                                    onFailure = { error = "提交授权码失败：${it.message ?: "请重试"}" },
                                )
                                submitting = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                    ) { Text(if (submitting) "提交中…" else "提交授权码") }
                }
                if (active) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(if (state.status == "needs_code") "等待授权码" else "等待浏览器完成授权…", style = PiType.caption,
                            modifier = Modifier.weight(1f))
                        TextButton(enabled = !cancelling, onClick = ::cancel) { Text(if (cancelling) "取消中…" else "取消登录") }
                    }
                }
            }
            if (pollFailure && attemptId != null) {
                Button(
                    onClick = {
                        pollFailure = false
                        pollGeneration++
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                ) { Text("重试读取进度") }
            }
            error?.let {
                Text(it, style = PiType.footnote, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm))
            }
            TextButton(
                enabled = !starting && !cancelling && !loggingOut,
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            ) { Text(if (active) "取消并关闭" else "关闭") }
        }
    }

    if (logoutConfirm) {
        AlertDialog(
            shape = Radii.sheet,
            onDismissRequest = { if (!loggingOut) logoutConfirm = false },
            title = { Text("退出 OpenAI Codex？", style = PiType.pageTitle) },
            text = { Text("将从 Dashboard 主机的 pi 登录存储中删除 Codex 订阅凭据。重新打开或新建 Pi 会话后生效。", style = PiType.footnote) },
            confirmButton = {
                TextButton(enabled = !loggingOut, onClick = {
                    loggingOut = true
                    error = null
                    scope.launch {
                        repo.live.deleteCodexAuth(backendId).fold(
                            onSuccess = {
                                status = CodexAuthStatus(signedIn = false)
                                logoutConfirm = false
                                loggingOut = false
                                onChanged("已退出 OpenAI Codex；重新打开或新建 Pi 会话后生效")
                            },
                            onFailure = {
                                loggingOut = false
                                logoutConfirm = false
                                error = "退出登录失败：${it.message ?: "请重试"}"
                            },
                        )
                    }
                }) { Text("退出登录", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(enabled = !loggingOut, onClick = { logoutConfirm = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun CodexLinkBlock(
    title: String,
    code: String?,
    url: String,
    instructions: String?,
    expiresInSeconds: Int?,
    onOpen: () -> Unit,
) {
    Column(
        Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Text(title, style = PiType.callout.copy(fontWeight = FontWeight.SemiBold))
        if (!code.isNullOrBlank()) Row(Modifier.fillMaxWidth()) {
            Text(code, style = PiType.pageTitle, modifier = Modifier.weight(1f))
            CopyTextAction(code, label = "复制验证码")
        }
        Text(url, style = PiType.monoMicro, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            OutlinedButton(onClick = onOpen) { Text("在浏览器打开") }
            CopyTextAction(url, label = "复制链接")
        }
        instructions?.takeIf { it.isNotBlank() }?.let { Text(it, style = PiType.caption) }
        if (expiresInSeconds != null && expiresInSeconds > 0) {
            Text("验证码约 ${expiresInSeconds / 60} 分钟内有效；请勿分享给他人。", style = PiType.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline))
    }
}

private fun openExternal(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
