package com.sam.pidash.ui.mock

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sam.pidash.ui.common.MetaAction
import com.sam.pidash.ui.common.MetaLine
import com.sam.pidash.ui.common.StatusDot
import com.sam.pidash.ui.common.copyPlainText
import com.sam.pidash.ui.markdown.MarkdownBody
import com.sam.pidash.ui.theme.CodeColors
import com.sam.pidash.ui.theme.Hairline
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.ui.theme.Tints

/**
 * Clickable, offline mock of the native session detail page.
 *
 * It exists to review one reading flow without touching the production session screen:
 * conclusion → tool summary → step sheet → full command detail, with the subagent message
 * as a second, independent sheet.
 *
 * Every project, command, timing, exit code and output below is fabricated prototype data;
 * the UI says so out loud instead of pretending these numbers come from the protocol. Nothing
 * here talks to a server, reads storage or executes a command. Copying text is the only real
 * action, and it uses the app's existing clipboard helper.
 *
 * Deliberately not wired into `AppNav` — it is reachable from Android Studio previews and
 * from `SessionDetailMockScreenshotTest` only.
 */
enum class MockSurface { Session, Steps, Message }

/** Run state of the prototype session. The pill text and the meta line must agree. */
enum class MockRunState(val label: String) { Running("进行中"), Done("已完成") }

/** How one mock step ended. Kept separate from the live domain model on purpose. */
enum class MockStepStatus(val label: String) { Succeeded("成功"), Failed("失败") }

/** Matches the production display limit in `ActivityDetailDialogs`; copy keeps the full text. */
const val MockOutputDisplayLimit: Int = 65_536

/** Test tag of the step `LazyColumn`, so tests can scroll it without touching pixels. */
const val MockStepListTag: String = "mock-step-list"

/** Composer note when nothing has been sent; copy feedback must never overwrite it. */
const val MockComposerIdleNote: String = "Mock 预览：全部数据为虚构原型，不连接服务器，也不执行命令"

/** How many steps the summary card shows before it collapses into "还有 N 步". */
private const val SummaryRowLimit = 5

private const val TruncationNote = "\n（展示已截断；复制会保留完整原文）"

data class MockCommandStep(
    val id: String,
    val title: String,
    val command: String,
    val status: MockStepStatus,
    val durationLabel: String,
    val exitCode: Int,
    /** One line, used in the summary card and the step list. */
    val summary: String,
    /** Why the step ran; first thing in the detail view. */
    val note: String,
    val output: String,
)

data class MockSubagentMessage(
    val author: String,
    val meta: String,
    val body: String,
)

data class MockSessionDetailContent(
    val project: String,
    val repo: String,
    val runState: MockRunState,
    val title: String,
    val meta: List<String>,
    val userPrompt: String,
    val conclusion: String,
    val subagentTitle: String,
    val subagentMeta: String,
    val subagentTeaser: String,
    val subagentMessages: List<MockSubagentMessage>,
    val steps: List<MockCommandStep>,
    /** Shown wherever the prototype would otherwise look like a real transcript. */
    val prototypeNote: String = "原型演示：步骤、耗时与退出码均为虚构数据，不来自任何真实会话",
    /**
     * The subagent transcript has no protocol source yet (`decodeSubagentRecord` carries only
     * id/label/status/workflowId). Keeping the label in the UI stops this sheet from being
     * mistaken for an implemented feature.
     */
    val subagentUnavailableNote: String = "原型演示 · 当前接口未提供",
) {
    val succeeded: Int get() = steps.count { it.status == MockStepStatus.Succeeded }
    val failed: Int get() = steps.count { it.status == MockStepStatus.Failed }
    val totalDurationLabel: String get() = "6 分 46 秒"
    val summaryLabel: String get() = "$succeeded 成功 · $failed 失败 · $totalDurationLabel"

    /** Derived, never hard-coded: the summary card must not claim a stale step count. */
    val commandSummaryDescription: String
        get() = "查看 ${steps.size} 个命令步骤，$succeeded 成功、$failed 失败"

    val subagentSummaryDescription: String get() = "查看子代理完整消息（$subagentUnavailableNote）"
}

/** Fictional data. Numbers agree with each other: 182 + 96 + 128 + 0.3 ≈ 6 分 46 秒. */
val MockSession: MockSessionDetailContent = MockSessionDetailContent(
    project = "finnote-web",
    repo = "github.com/tsien/finnote-web · feat/ci-cache",
    runState = MockRunState.Done,
    title = "修复 CI 偶发的构建超时",
    meta = listOf("会话 #mock-42", "主 Agent 空闲", "上下文 32%"),
    userPrompt = "CI 又在 npm ci 卡住了，先定位原因再改配置。附上次失败日志片段：" +
        "npm error network request to https://registry.npmjs.org/typescript failed, " +
        "reason: connect ETIMEDOUT 104.16.24.34:443。昨晚同样的提交在本地是好的，" +
        "怀疑是缓存目录没挂上，麻烦一起确认。",
    conclusion = """
        定位到 **npm ci 在冷缓存下超时**，不是构建脚本的问题。

        - 失败点：registry 首包 `connect ETIMEDOUT`，重试三次均超时
        - 修复：挂载 `.npm-cache` 并加 `--prefer-offline`，依赖安装 96 秒完成
        - 结果：完整构建 **2 分 08 秒**，产物 3.2 MB，退出码 0
    """.trimIndent(),
    subagentTitle = "子代理 · 构建排查",
    subagentMeta = "2 条消息 · 共 30 秒",
    subagentTeaser = "结论：registry 冷启动超时，挂载缓存目录即可恢复。",
    subagentMessages = listOf(
        MockSubagentMessage(
            author = "研究子代理",
            meta = "22 秒 · 只读",
            body = """
                排查结论：`npm ci` 在冷缓存下会重新下载全部 1024 个包，registry 首包响应超过 120 秒，触发超时。

                建议：

                1. 加 `--prefer-offline`，优先复用本地缓存；
                2. CI 挂载 `.npm-cache` 目录，并设置 `npm_config_cache`；
                3. 把依赖安装与构建拆成两步，失败时可以单独重试。
            """.trimIndent(),
        ),
        MockSubagentMessage(
            author = "构建子代理",
            meta = "8 秒 · 只读",
            body = "已在隔离副本中验证：挂载缓存后 `npm ci` 96 秒完成，`npm run build` 128 秒，产物 3.2 MB，退出码 0。未改动生产会话与仓库。",
        ),
    ),
    steps = listOf(
        MockCommandStep(
            id = "mock-step-1",
            title = "确认工作区状态",
            command = "git status --short",
            status = MockStepStatus.Succeeded,
            durationLabel = "0.2 秒",
            exitCode = 0,
            summary = "无未提交改动",
            note = "先确认工作区干净，避免把本地改动带进排查。",
            output = "（无输出：工作区干净）",
        ),
        MockCommandStep(
            id = "mock-step-2",
            title = "定位 CI 配置",
            command = "rg -n \"npm ci\" .github/workflows",
            status = MockStepStatus.Succeeded,
            durationLabel = "0.1 秒",
            exitCode = 0,
            summary = "命中 2 处：ci.yml、release.yml",
            note = "确认超时发生在哪一条流水线。",
            output = ".github/workflows/ci.yml:31:      run: npm ci\n.github/workflows/release.yml:44:      run: npm ci",
        ),
        MockCommandStep(
            id = "mock-step-3",
            title = "冷缓存复现",
            command = "npm ci --prefer-offline",
            status = MockStepStatus.Failed,
            durationLabel = "3 分 02 秒",
            exitCode = 1,
            summary = "ETIMEDOUT registry.npmjs.org",
            note = "清空 node_modules 后复现：依赖下载卡在 registry 首包。",
            output = "npm error code ETIMEDOUT\n" +
                "npm error network request to https://registry.npmjs.org/typescript failed, " +
                "reason: connect ETIMEDOUT 104.16.24.34:443\n" +
                "npm error network This is a problem related to network connectivity.\n" +
                "npm error A complete log of this run can be found in: /home/runner/.npm/_logs/debug-0.log",
        ),
        MockCommandStep(
            id = "mock-step-4",
            title = "挂载缓存重装依赖",
            command = "npm ci --cache .npm-cache --prefer-offline",
            status = MockStepStatus.Succeeded,
            durationLabel = "1 分 36 秒",
            exitCode = 0,
            summary = "1024 个包安装完成",
            note = "复用缓存目录里的 tarball，跳过 registry 重新下载。",
            output = "added 1024 packages, and audited 1025 packages in 96s\n\n" +
                "142 packages are looking for funding\nfound 0 vulnerabilities",
        ),
        MockCommandStep(
            id = "mock-step-5",
            title = "验证构建",
            command = "npm run build -- --profile",
            status = MockStepStatus.Succeeded,
            durationLabel = "2 分 08 秒",
            exitCode = 0,
            summary = "构建成功，产物 3.2 MB",
            note = "构建耗时与产物体积都在预期内，可以交给审查。",
            output = "vite v5.4.2 building for production...\ntransform 1284 modules...\n" +
                "✓ built in 2m 08s\n" +
                "dist/assets/index-8f3c2a.js   1,284.32 kB\n" +
                "dist/index.html                0.58 kB\n" +
                "（产物合计 3.2 MB）",
        ),
    ),
)

/** 24 fictional steps: enough for a real run to overflow the sheet. */
val MockSessionManySteps: MockSessionDetailContent = MockSession.copy(
    title = "修复 CI 偶发的构建超时（长步骤示例）",
    steps = MockSession.steps + List(19) { index ->
        val number = index + 6
        MockCommandStep(
            id = "mock-step-$number",
            title = "批量校验第 $number 项",
            command = "npm run lint -- --rule demo-$number",
            status = MockStepStatus.Succeeded,
            durationLabel = "0 分 ${10 + number} 秒",
            exitCode = 0,
            summary = "第 $number 项通过",
            note = "虚构示例：批量校验的第 $number 项。",
            output = "checked item $number",
        )
    },
)

/** Fictional output far beyond the display limit, still copyable in full. */
val MockSessionLongOutput: MockSessionDetailContent = MockSession.copy(
    steps = MockSession.steps.map { step ->
        if (step.id != "mock-step-3") step else step.copy(
            output = buildString {
                var line = 0
                while (length < MockOutputDisplayLimit + 1_024) {
                    append("npm error registry trace ${line++}: connect ETIMEDOUT 104.16.24.34:443\n")
                }
            },
        )
    },
)

/**
 * Two-layer sheet navigation: `Session → (Steps list ↔ one step detail)`, plus the independent
 * Message sheet.
 *
 * [back] is the single implementation of "go back one layer": the content back arrow, the
 * system back button, a scrim tap and a drag-down all call it, so a detail never closes the
 * whole sheet. Only [back] from the list (or the message list) leaves the sheet.
 */
internal class MockSheetBackStack(initialSurface: MockSurface, initialStepId: String?) {
    var surface by mutableStateOf(initialSurface)
        private set
    var openStepId by mutableStateOf(if (initialSurface == MockSurface.Steps) initialStepId else null)
        private set
    var copyFeedback by mutableStateOf<String?>(null)
        private set

    fun openSteps() {
        surface = MockSurface.Steps
        openStepId = null
        copyFeedback = null
    }

    fun openStep(id: String) {
        surface = MockSurface.Steps
        openStepId = id
        copyFeedback = null
    }

    fun openMessages() {
        surface = MockSurface.Message
        copyFeedback = null
    }

    fun noteCopied(text: String) {
        copyFeedback = text
    }

    /** Pops exactly one layer. Returns false when there was nothing left to pop. */
    fun back(): Boolean {
        copyFeedback = null
        return when {
            surface == MockSurface.Steps && openStepId != null -> {
                openStepId = null
                true
            }

            surface != MockSurface.Session -> {
                surface = MockSurface.Session
                openStepId = null
                true
            }

            else -> false
        }
    }
}

/**
 * @param session lets tests and previews swap in the long-run fixtures; the page itself only
 *   ever shows fictional data.
 * @param initialSurface lets previews (and only previews/tests) open on a sheet layer.
 * @param initialStepId opens one command detail directly, again for previews/tests.
 */
@Composable
fun SessionDetailMock(
    modifier: Modifier = Modifier,
    session: MockSessionDetailContent = MockSession,
    initialSurface: MockSurface = MockSurface.Session,
    initialStepId: String? = null,
) {
    val context = LocalContext.current
    val nav = remember(session, initialSurface, initialStepId) {
        MockSheetBackStack(initialSurface, initialStepId)
    }
    // One persistent list state for the whole page: entering a detail and coming back keeps the
    // reader where they were, instead of jumping to the top of the list.
    val listState = rememberLazyListState()
    var draft by remember { mutableStateOf("") }
    // Copy feedback lives in the sheet; the composer keeps its own note. Sharing one string made
    // "已复制命令" appear under the input field after the sheet closed.
    var composerNote by remember { mutableStateOf<String?>(null) }

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            MockChrome(session)
            HorizontalDivider(
                thickness = Hairline,
                color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline),
            )
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Text(session.title, style = PiType.headline)
                MetaLine(session.meta)
                UserPromptBlock(session.userPrompt)
                MarkdownBody(session.conclusion, style = PiType.callout)
                SubagentSummaryRow(session) { nav.openMessages() }
                CommandSummaryCard(session) { nav.openSteps() }
            }
            HorizontalDivider(
                thickness = Hairline,
                color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline),
            )
            MockComposer(
                draft = draft,
                onDraftChange = { draft = it },
                note = composerNote,
                onSend = { composerNote = "Mock 不执行命令；这一步只演示输入框" },
            )
        }
    }

    // List and detail are two separate sheets on purpose: a sheet keeps the state it was
    // created with, so the same ModalBottomSheet could not switch from half-expanded (list)
    // to fully expanded (detail) when the content changes. The list scroll position survives
    // because `listState` is hoisted above both sheets.
    if (nav.surface == MockSurface.Steps) {
        val step = session.steps.firstOrNull { it.id == nav.openStepId }
        if (step == null) {
            ModalStepListSheet(
                session = session,
                listState = listState,
                onOpenStep = { nav.openStep(it) },
                onDismiss = { nav.back() },
            )
        } else {
            ModalStepDetailSheet(
                session = session,
                step = step,
                feedback = nav.copyFeedback,
                onBack = { nav.back() },
                onCopy = { label, text ->
                    nav.noteCopied(if (copyPlainText(context, text)) label else "复制失败，请重试")
                },
                // System back, scrim tap and drag-down all land here: one layer back, never out.
                onDismiss = { nav.back() },
            )
        }
    }

    if (nav.surface == MockSurface.Message) {
        ModalMessageSheet(session, onDismiss = { nav.back() })
    }
}

/* ---------------------------------------------------------------- page body */

@Composable
private fun MockChrome(session: MockSessionDetailContent) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(start = Spacing.xs, end = Spacing.md, top = Spacing.xs, bottom = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Inert on purpose: the mock has no navigation stack of its own.
            IconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    "返回会话列表",
                    Modifier.size(20.dp),
                )
            }
            Column(Modifier.weight(1f).padding(start = Spacing.xs, end = Spacing.sm)) {
                Text(session.project, style = PiType.pageTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    session.repo,
                    style = PiType.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RunStatePill(session.runState)
        }
    }
}

@Composable
private fun RunStatePill(state: MockRunState) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = if (state == MockRunState.Done) scheme.secondaryContainer else scheme.primaryContainer,
        shape = RoundedCornerShape(99.dp),
    ) {
        Row(
            Modifier.padding(horizontal = Spacing.sm, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (state == MockRunState.Done) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = scheme.onSecondaryContainer,
                )
            } else {
                StatusDot(scheme.primary, size = 6.dp)
            }
            Text(
                state.label,
                style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                color = if (state == MockRunState.Done) scheme.onSecondaryContainer else scheme.primary,
            )
        }
    }
}

/**
 * The user turn stays quiet, but it must be readable: a long prompt wraps instead of being
 * cut at two lines with no way to see the rest.
 */
@Composable
private fun UserPromptBlock(prompt: String) {
    var expanded by remember(prompt) { mutableStateOf(false) }
    val collapsible = prompt.length > 60
    Row(
        Modifier.fillMaxWidth().padding(top = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Box(
            Modifier.width(2.dp).heightIn(min = 16.dp).background(
                MaterialTheme.colorScheme.outline.copy(alpha = Tints.Separator),
                CircleShape,
            ),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(
                prompt,
                style = PiType.userMessage,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
            )
            if (collapsible) {
                MetaAction(if (expanded) "收起提问" else "展开提问", { expanded = !expanded })
            }
        }
    }
}

@Composable
private fun SubagentSummaryRow(session: MockSessionDetailContent, onClick: () -> Unit) {
    SummaryCard(onClick = onClick, description = session.subagentSummaryDescription) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                session.subagentTitle,
                style = PiType.strong,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                session.subagentMeta,
                style = PiType.micro,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Text(
            session.subagentTeaser,
            style = PiType.footnote,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // Says out loud that the transcript below has no protocol source yet.
        Text(
            session.subagentUnavailableNote,
            style = PiType.micro,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "查看完整消息",
                style = PiType.micro,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            Icon(
                Icons.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun CommandSummaryCard(session: MockSessionDetailContent, onClick: () -> Unit) {
    SummaryCard(onClick = onClick, description = session.commandSummaryDescription) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "命令",
                style = PiType.strong,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                session.summaryLabel,
                style = PiType.micro,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // A bounded window: 20+ steps must not push the conclusion off the page.
            val shown = session.steps.take(SummaryRowLimit)
            shown.forEach { step ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    StepGlyph(step.status, size = 12.dp)
                    Text(
                        step.command,
                        style = PiType.monoMicro,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    // Status is written out: colour alone is not a label.
                    Text(
                        "${step.status.label} · ${step.durationLabel}",
                        style = PiType.micro,
                        color = if (step.status == MockStepStatus.Failed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (session.steps.size > shown.size) {
                Text(
                    "还有 ${session.steps.size - shown.size} 步",
                    style = PiType.micro,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "点击查看 ${session.steps.size} 个步骤",
                style = PiType.micro,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
                maxLines = 2,
            )
            Icon(
                Icons.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** One tappable card silhouette shared by the two summaries, with merged button semantics. */
@Composable
private fun SummaryCard(
    onClick: () -> Unit,
    description: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth()
            .clip(Radii.card)
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description },
        shape = Radii.card,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outline.copy(alpha = Tints.Border),
        ),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            content = content,
        )
    }
}

@Composable
private fun StepGlyph(status: MockStepStatus, size: androidx.compose.ui.unit.Dp) {
    val scheme = MaterialTheme.colorScheme
    when (status) {
        MockStepStatus.Succeeded -> Icon(Icons.Filled.Check, null, Modifier.size(size), tint = scheme.primary)
        MockStepStatus.Failed -> Icon(Icons.Filled.Close, null, Modifier.size(size), tint = scheme.error)
    }
}

/** Failure/success as words in a pill; never a bare ✕ that reads like a close button. */
@Composable
private fun StepStatusPill(status: MockStepStatus) {
    val scheme = MaterialTheme.colorScheme
    val failed = status == MockStepStatus.Failed
    Surface(
        color = if (failed) scheme.errorContainer else scheme.primary.copy(alpha = Tints.TintSoft),
        shape = RoundedCornerShape(99.dp),
    ) {
        Row(
            Modifier.padding(horizontal = Spacing.sm, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            StatusDot(if (failed) scheme.error else scheme.primary, size = 6.dp)
            Text(
                status.label,
                style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                color = if (failed) scheme.onErrorContainer else scheme.primary,
            )
        }
    }
}

/* --------------------------------------------------------------- composer */

@Composable
private fun MockComposer(
    draft: String,
    onDraftChange: (String) -> Unit,
    note: String?,
    onSend: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(24.dp))
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outline.copy(alpha = Tints.Border),
                        RoundedCornerShape(24.dp),
                    )
                    .padding(start = Spacing.md, end = Spacing.xs, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (draft.isEmpty()) {
                        Text(
                            "输入消息…",
                            style = PiType.userMessage,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = onDraftChange,
                        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.sm),
                        textStyle = PiType.userMessage.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 4,
                    )
                }
                IconButton(onClick = onSend, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        "发送（Mock 不执行命令）",
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                note ?: MockComposerIdleNote,
                style = PiType.caption,
                color = if (note != null) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
    }
}

/* ------------------------------------------------------------- step sheet */

/**
 * The list fills most of the screen so a 20+ step run can actually be scrolled to its last
 * row. `skipPartiallyExpanded` is required here as well as in the detail sheet: the list sheet is
 * re-created from scratch when a detail is popped, and without the flag it re-opens at the half
 * stop — the `LazyListState` offset (hoisted above the sheets) survives, but the tail of the list
 * is laid out below the screen, so the row the reader was on is no longer displayed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModalStepListSheet(
    session: MockSessionDetailContent,
    listState: LazyListState,
    onOpenStep: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // Without this the sheet re-opens at the half stop, so the list's tail is laid out below the
    // screen: the last rows exist and keep their offset but cannot be displayed.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = Radii.sheet,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        StepListContent(session, listState, onOpenStep, onDismiss)
    }
}

/** Near-full-screen detail: the sheet grows to 94% so long output stays readable. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModalStepDetailSheet(
    session: MockSessionDetailContent,
    step: MockCommandStep,
    feedback: String?,
    onBack: () -> Unit,
    onCopy: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = Radii.sheet,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        StepDetailContent(
            session = session,
            step = step,
            index = session.steps.indexOf(step),
            total = session.steps.size,
            feedback = feedback,
            onBack = onBack,
            onCopy = onCopy,
        )
    }
}

@Composable
private fun StepListContent(
    session: MockSessionDetailContent,
    listState: LazyListState,
    onOpenStep: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = Spacing.xs)) {
                Text("命令步骤", style = PiType.pageTitle)
                Text(
                    session.summaryLabel,
                    style = PiType.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MetaAction("关闭", onDismiss)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f).testTag(MockStepListTag),
            contentPadding = PaddingValues(bottom = Spacing.xl),
        ) {
            itemsIndexed(session.steps, key = { _, step -> step.id }) { index, step ->
                StepRow(index = index, step = step, onOpenStep = onOpenStep)
                if (index < session.steps.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = Spacing.lg + 20.dp + Spacing.sm),
                        thickness = Hairline,
                        color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline),
                    )
                }
            }
            item {
                Column(
                    Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xxs),
                ) {
                    Text(
                        "点任意一行查看说明、完整命令、输出与退出码",
                        style = PiType.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        session.prototypeNote,
                        style = PiType.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * One row: merged, button-shaped semantics so TalkBack reads index, title, command, status and
 * duration as one unit instead of a pile of loose labels.
 */
@Composable
private fun StepRow(
    index: Int,
    step: MockCommandStep,
    onOpenStep: (String) -> Unit,
) {
    val description = "第 ${index + 1} 步，${step.title}，${step.status.label}，${step.durationLabel}"
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClickLabel = "查看第 ${index + 1} 步详情") { onOpenStep(step.id) }
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Text(
            "${index + 1}",
            style = PiType.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 20.dp),
        )
        StepGlyph(step.status, size = 14.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                step.title,
                style = PiType.rowTitle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                step.command,
                style = PiType.monoMicro,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(1.dp),
            modifier = Modifier.widthIn(max = 96.dp),
        ) {
            Text(
                step.status.label,
                style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                color = if (step.status == MockStepStatus.Failed) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
            Text(
                step.durationLabel,
                style = PiType.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Icon(
            Icons.Filled.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StepDetailContent(
    session: MockSessionDetailContent,
    step: MockCommandStep,
    index: Int,
    total: Int,
    feedback: String?,
    onBack: () -> Unit,
    onCopy: (String, String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().fillMaxHeight(0.94f).verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回步骤列表", Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = Spacing.xs)) {
                Text("步骤 ${index + 1} / $total", style = PiType.pageTitle)
                Text(
                    "耗时 ${step.durationLabel} · 退出码 ${step.exitCode}",
                    style = PiType.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StepStatusPill(step.status)
        }

        Text(step.title, style = PiType.headline)

        SectionCaption("说明")
        Text(step.note, style = PiType.footnote)

        SectionCaption("命令")
        HighlightedCommand(step.command)

        SectionCaption("输出")
        Box(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, Radii.card)
                .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
        ) {
            // Output keeps the normal reading colour even when the step failed: a wall of red
            // stderr has both low contrast and no highlight left for the part that matters.
            Text(
                mockDisplayOutput(step.output),
                style = PiType.monoMicro,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        Text(
            session.prototypeNote,
            style = PiType.caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            MetaAction("复制命令", { onCopy("已复制命令", step.command) })
            MetaAction("复制输出", { onCopy("已复制输出", step.output) })
        }
        Text(
            feedback ?: "复制只写入本机剪贴板；这里不会执行命令，也没有重新运行能力。",
            style = PiType.caption,
            color = if (feedback != null) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
        )
        Spacer(Modifier.heightIn(min = Spacing.xl))
    }
}

/** Production shows at most 65 536 characters; the copied text is always the full output. */
internal fun mockDisplayOutput(output: String): String =
    if (output.length > MockOutputDisplayLimit) output.take(MockOutputDisplayLimit) + TruncationNote
    else output

@Composable
private fun SectionCaption(text: String) {
    Text(
        text,
        style = PiType.strong,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = Spacing.xs),
    )
}

private val CommandToken = Regex("""\S+""")

/**
 * Commands get the palette the transcript already uses: the executable in the keyword
 * colour, flags as types, quoted arguments as strings, durations/numbers as numbers.
 */
@Composable
private fun HighlightedCommand(command: String) {
    HighlightedCommandBody(command, isSystemInDarkTheme())
}

@Composable
private fun HighlightedCommandBody(command: String, dark: Boolean) {
    val palette = CodeColors.of(dark)
    val annotated: AnnotatedString = remember(command, palette) {
        buildAnnotatedString {
            var cursor = 0
            CommandToken.findAll(command).forEachIndexed { position, match ->
                if (match.range.first > cursor) append(command.substring(cursor, match.range.first))
                pushStyle(SpanStyle(color = commandTokenColor(match.value, position, palette)))
                append(match.value)
                pop()
                cursor = match.range.last + 1
            }
            if (cursor < command.length) append(command.substring(cursor))
        }
    }
    Box(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, Radii.card)
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
    ) {
        Text(annotated, style = PiType.mono)
    }
}

private fun commandTokenColor(token: String, position: Int, palette: CodeColors.Palette): Color = when {
    position == 0 -> palette.keyword
    token.startsWith("--") || (token.startsWith("-") && token.length > 1) -> palette.type
    token.contains('"') || token.contains('=') -> palette.string
    token.all { it.isDigit() || it == '.' || it == '%' } -> palette.number
    else -> Color.Unspecified
}

/* ---------------------------------------------------------- message sheet */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModalMessageSheet(session: MockSessionDetailContent, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = Radii.sheet,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = Spacing.xs)) {
                    Text("子代理消息", style = PiType.pageTitle)
                    Text(
                        session.subagentMeta,
                        style = PiType.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MetaAction("关闭", onDismiss)
            }
            // The transcript below has no protocol source; say it before showing anything.
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(99.dp),
            ) {
                Text(
                    session.subagentUnavailableNote,
                    style = PiType.micro.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 3.dp),
                )
            }
            Text(
                session.subagentTitle,
                style = PiType.strong,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            session.subagentMessages.forEach { message ->
                Column(
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant, Radii.card)
                        .padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(message.author, style = PiType.rowTitle, modifier = Modifier.weight(1f))
                        Text(
                            message.meta,
                            style = PiType.caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MarkdownBody(message.body, style = PiType.footnote)
                }
            }
            Text(
                "以上内容为虚构示例，不来自任何真实会话；消息正文与耗时当前接口未提供。",
                style = PiType.caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/* -------------------------------------------------------------- previews */

@Preview(name = "会话正文", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun SessionMockPreview() {
    PiDashTheme { SessionDetailMock() }
}

@Preview(name = "命令步骤", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun StepsMockPreview() {
    PiDashTheme { SessionDetailMock(initialSurface = MockSurface.Steps) }
}

@Preview(name = "命令详情", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun DetailMockPreview() {
    PiDashTheme { SessionDetailMock(initialSurface = MockSurface.Steps, initialStepId = "mock-step-3") }
}

@Preview(name = "子代理消息", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun MessageMockPreview() {
    PiDashTheme { SessionDetailMock(initialSurface = MockSurface.Message) }
}

@Preview(name = "会话正文 · 深色", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun SessionMockDarkPreview() {
    PiDashTheme(darkTheme = true) { SessionDetailMock() }
}