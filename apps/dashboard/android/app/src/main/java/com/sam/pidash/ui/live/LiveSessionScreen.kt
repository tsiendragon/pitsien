package com.sam.pidash.ui.live

import android.Manifest
import android.content.pm.PackageManager
import android.provider.DocumentsContract
import androidx.core.app.ActivityCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sam.pidash.ui.common.rememberCopyText
import com.sam.pidash.ui.common.PulsingDot
import com.sam.pidash.ui.common.rememberAttachmentBitmap
import com.sam.pidash.ui.markdown.MarkdownBody
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Tints
import com.sam.pidash.ui.theme.ProseMaxWidth
import com.sam.pidash.ui.theme.Motion
import com.sam.pidash.ui.theme.Spacing
import com.sam.pidash.data.local.DiagnosticsConnectionState
import com.sam.pidash.data.local.VoiceHand
import com.sam.pidash.data.remote.FileAttachments
import com.sam.pidash.data.remote.ImageAttachments
import com.sam.pidash.data.remote.downloadFileName
import com.sam.pidash.data.remote.isBinaryDownloadPath
import com.sam.pidash.data.voice.VoiceInputController
import com.sam.pidash.domain.model.LiveImage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.sam.pidash.PiDashApp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sam.pidash.data.remote.externalUrlAllowed
import com.sam.pidash.data.remote.projectLiveActivities
import com.sam.pidash.data.remote.projectLiveTimeline
import com.sam.pidash.domain.model.AppQuote
import com.sam.pidash.domain.model.AppReviewItem
import com.sam.pidash.domain.model.FileLinkPath
import com.sam.pidash.domain.model.composeOutgoing
import com.sam.pidash.data.remote.backgroundSnapshot
import com.sam.pidash.data.remote.activeBackgroundTasks
import com.sam.pidash.data.remote.scheduleSummary
import com.sam.pidash.data.remote.proofJobs
import com.sam.pidash.data.remote.subagentWorkflow
import com.sam.pidash.data.remote.liveGoalAnchor
import com.sam.pidash.domain.model.LiveSessionTree
import com.sam.pidash.domain.model.goalSummary
import com.sam.pidash.domain.model.LiveUsageReport
import com.sam.pidash.domain.model.cacheHitPercent
import com.sam.pidash.domain.model.humanTokens
import com.sam.pidash.domain.model.humanUsd
import com.sam.pidash.domain.model.shiftMonth
import com.sam.pidash.domain.model.topModels
import com.sam.pidash.domain.model.topSessions
import com.sam.pidash.domain.model.groupActivityDetail
import com.sam.pidash.domain.model.sessionTreeLabel
import com.sam.pidash.domain.model.sessionTreeRows
import com.sam.pidash.domain.model.normalizeQuote
import com.sam.pidash.domain.model.selectionLabel
import com.sam.pidash.data.repo.PiDashRepository
import com.sam.pidash.data.repo.LiveHistoryState
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.domain.model.LiveWorkCompletion
import com.sam.pidash.domain.model.operationLabel
import com.sam.pidash.domain.model.runningOperationStatus
import com.sam.pidash.domain.model.SessionKey
import com.sam.pidash.domain.model.VoiceInputPhase
import com.sam.pidash.domain.model.appendVoiceTranscript
import com.sam.pidash.domain.model.voiceAsrContext
import com.sam.pidash.domain.model.voicePolishContext
import com.sam.pidash.ui.theme.Radii
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import java.io.IOException
import kotlin.math.roundToInt

/** Composer-local status; the operation text belongs only to the conversation tail. */
internal fun composerStatusLine(
    busy: Boolean,
    sessionRunning: Boolean,
    owned: Boolean,
    hasOperationText: Boolean,
): String? = when {
    busy -> "处理中…"
    owned -> "本机接管中"
    sessionRunning && !hasOperationText -> "运行中…"
    else -> null
}

private data class LiveScrollObservation(
    val scrolling: Boolean,
    val automatic: Boolean,
    val count: Int,
    val firstKey: Any?,
    val lastIndex: Int?,
    val lastEnd: Int,
    val viewportEnd: Int,
)

private data class PendingFileDownload(val path: String, val bytes: ByteArray)

private sealed interface LivePreviewState {
    val path: String
    data class Loading(override val path: String) : LivePreviewState
    data class Text(override val path: String, val content: String) : LivePreviewState
    data class Pdf(override val path: String, val bytes: ByteArray) : LivePreviewState
}


private val liveQuickPrompts = listOf(
    "交接存档" to "帮我把目前的进展更新到交接文档中，写一份 session-handoff 摘要",
    "收尾自查与提交" to "把这次会话的所有改动自 review 一遍，确认按 git 规范 commit",
    "新会话接续" to "继续执行上个会话的待办目标，读任务文档确认状态后继续",
    "验收前检查" to "对照验收标准逐条检查，该跑的测试都跑一遍",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveSessionScreen(
    repo: PiDashRepository,
    sessionKey: SessionKey,
    onBack: () -> Unit,
    onOpenLive: (SessionKey) -> Unit,
) {
    val live = repo.live
    val configuredBackends by repo.backends.collectAsState()
    val sessions by live.sessions.collectAsState()
    val details by live.details.collectAsState()
    val cachedSnapshots by live.cachedSnapshots.collectAsState()
    val cacheLoading by live.cacheLoading.collectAsState()
    val cachedSnapshot = cachedSnapshots[sessionKey]
    val historyState = live.history.collectAsState().value[sessionKey]
    val leases by live.leases.collectAsState()
    val errors by live.errors.collectAsState()
    val backendStates by live.backendStates.collectAsState()
    val aggregate = sessions.firstOrNull { it.key == sessionKey }
    val detail = details[sessionKey]
    val summary = detail?.summary ?: aggregate?.summary
    val owned = leases.containsKey(sessionKey)
    val heldElsewhere = summary?.claim?.state == "claimed" && !owned
    val sessionRunning = cachedSnapshot == null && summary?.status == "running"
    val timeline = remember(detail) { detail?.let { projectLiveTimeline(it) }.orEmpty() }
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable(sessionKey.backendId, sessionKey.slotKey) { mutableStateOf("") }
    var composerFocused by remember(sessionKey) { mutableStateOf(false) }
    var promptsOpen by remember(sessionKey) { mutableStateOf(false) }
    var skillPickerOpen by remember(sessionKey) { mutableStateOf(false) }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val showComposerTools = (composerFocused && imeVisible) || promptsOpen
    val composerMaxHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.35f).coerceIn(96.dp, 220.dp)
    var attachments by remember(sessionKey) { mutableStateOf(emptyList<LiveImage>()) }
    // Quotes and annotations reuse the WebUI's message shapes, so the agent sees
    // the same blockquote/comment round from either client.
    var files by remember(sessionKey) { mutableStateOf(emptyList<FileAttachments.TextAttachment>()) }
    var uploadedFiles by remember(sessionKey) { mutableStateOf(emptyList<FileAttachments.UploadedFile>()) }
    var uploadingFile by remember(sessionKey) { mutableStateOf(false) }
    var quotes by remember(sessionKey) { mutableStateOf(emptyList<AppQuote>()) }
    var reviews by remember(sessionKey) { mutableStateOf(emptyList<AppReviewItem>()) }
    var annotating by remember(sessionKey) { mutableStateOf<AppReviewItem?>(null) }
    var tree by remember(sessionKey) { mutableStateOf<LiveSessionTree?>(null) }
    var treeError by remember(sessionKey) { mutableStateOf<String?>(null) }
    var treeBusy by remember(sessionKey) { mutableStateOf(false) }
    var usage by remember(sessionKey) { mutableStateOf<LiveUsageReport?>(null) }
    var usageMonth by remember(sessionKey) { mutableStateOf<String?>(null) }
    var usageError by remember(sessionKey) { mutableStateOf<String?>(null) }
    var usageBusy by remember(sessionKey) { mutableStateOf(false) }
    var showGoal by remember(sessionKey) { mutableStateOf(false) }
    var showBackground by remember(sessionKey) { mutableStateOf(false) }
    var showProofJobs by remember(sessionKey) { mutableStateOf(false) }
    var showSubagentWorkflow by remember(sessionKey) { mutableStateOf(false) }
    var backgroundSelected by remember(sessionKey) { mutableStateOf<String?>(null) }
    var subagentSelected by remember(sessionKey) { mutableStateOf<String?>(null) }
    var selectedCompletion by remember(sessionKey) { mutableStateOf<LiveWorkCompletion?>(null) }
    // Read-only file preview: text (HTML/Markdown/plain) or rendered PDF pages.
    var preview by remember(sessionKey) { mutableStateOf<LivePreviewState?>(null) }
    var previewError by remember(sessionKey) { mutableStateOf<String?>(null) }
    var previewRequest by remember(sessionKey) { mutableIntStateOf(0) }
    var pendingDownload by remember(sessionKey) { mutableStateOf<PendingFileDownload?>(null) }
    var downloadingFile by remember(sessionKey) { mutableStateOf(false) }
    var fullDetailLoading by remember(sessionKey) { mutableStateOf(false) }
    var fullDetailError by remember(sessionKey) { mutableStateOf<String?>(null) }
    var busy by remember(sessionKey) { mutableStateOf(false) }
    var aborting by remember(sessionKey) { mutableStateOf(false) }
    var notice by remember(sessionKey) { mutableStateOf<String?>(null) }
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    val notifier = remember { (context.applicationContext as PiDashApp).notifier }
    val settingsPrefs = remember { (context.applicationContext as PiDashApp).settingsPrefs }
    val diagnostics = remember { (context.applicationContext as PiDashApp).diagnostics }
    val keyboard = LocalSoftwareKeyboardController.current
    val voicePolish by settingsPrefs.voicePolish.collectAsState()
    val voicePolishUseContext by settingsPrefs.voicePolishContext.collectAsState()
    val voiceAsrUseContext by settingsPrefs.voiceAsrContext.collectAsState()
    val voiceHand by settingsPrefs.voiceHand.collectAsState()
    val voiceFabPosition by settingsPrefs.voiceFabPosition.collectAsState()
    var voiceFabContainerSize by remember { mutableStateOf(IntSize.Zero) }
    var voiceFabDragOffset by remember { mutableStateOf(Offset.Zero) }
    val latestSummary by rememberUpdatedState(summary)
    val latestTimeline by rememberUpdatedState(timeline)
    val latestDraft by rememberUpdatedState(draft)
    val latestVoicePolish by rememberUpdatedState(voicePolish)
    val latestVoicePolishContext by rememberUpdatedState(voicePolishUseContext)
    val latestVoiceAsrContext by rememberUpdatedState(voiceAsrUseContext)
    // Voice text is appended on the main thread by the controller; audio itself never
    // leaves this controller's memory except as PCM frames on the ASR WebSocket.
    val voice = remember(sessionKey) {
        VoiceInputController(
            openSocket = { listener -> live.openAsrSocket(sessionKey.backendId, listener) },
            onTranscript = { text -> draft = appendVoiceTranscript(draft, text) },
            polish = { raw ->
                if (!latestVoicePolish) raw
                else {
                    val context = voicePolishContext(
                        latestSummary,
                        latestTimeline,
                        latestDraft,
                        includeContext = latestVoicePolishContext,
                    )
                    // Cleanup is optional: keep the recognized words if the small model is
                    // unavailable, slow, rate-limited, or the dashboard predates this endpoint.
                    live.polishVoice(sessionKey.backendId, raw, context).getOrNull()?.text
                        ?.takeIf { it.isNotBlank() } ?: raw
                }
            },
            context = {
                voiceAsrContext(
                    latestSummary,
                    latestTimeline,
                    latestDraft,
                    includeContext = latestVoiceAsrContext,
                )
            },
        )
    }
    val voiceState by voice.state.collectAsState()
    var asrAvailable by remember(sessionKey.backendId) { mutableStateOf(false) }
    var asrUnavailableReason by remember(sessionKey.backendId) { mutableStateOf<String?>(ASR_CONFIG_LOADING_NOTICE) }
    val voicePermissionPrefs = remember { context.getSharedPreferences("voice-permission", android.content.Context.MODE_PRIVATE) }
    var microphoneRequested by remember {
        mutableStateOf(voicePermissionPrefs.getBoolean("microphone-requested", false))
    }
    fun markMicrophoneRequested() {
        microphoneRequested = true
        voicePermissionPrefs.edit().putBoolean("microphone-requested", true).apply()
    }
    LaunchedEffect(sessionKey.backendId) {
        val availability = voiceAvailability(live.asrConfig(sessionKey.backendId))
        asrAvailable = availability.available
        asrUnavailableReason = availability.unavailableReason
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        markMicrophoneRequested()
        if (granted) voice.start()
        else notice = "未授予麦克风权限，无法使用语音输入"
    }
    fun startVoice() {
        startVoiceWithPermission(
            permissionGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            requestedBefore = microphoneRequested,
            shouldShowRationale = {
                ActivityCompat.shouldShowRequestPermissionRationale(
                    context as androidx.activity.ComponentActivity,
                    Manifest.permission.RECORD_AUDIO,
                )
            },
            start = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                voice.start()
            },
            requestPermission = {
                markMicrophoneRequested()
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            },
            showSettingsNotice = { notice = MICROPHONE_SETTINGS_NOTICE },
        )
    }
    fun onVoiceAction() {
        if (!asrAvailable) notice = asrUnavailableReason
        else when (voiceState.phase) {
            VoiceInputPhase.Idle -> startVoice()
            VoiceInputPhase.Connecting -> voice.cancel()
            VoiceInputPhase.Listening -> {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                voice.stop()
            }
            VoiceInputPhase.Transcribing -> notice = TRANSCRIBING_NOTICE
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var screenResumed by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycle, voice) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> screenResumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    screenResumed = false
                    if (event == Lifecycle.Event.ON_STOP) voice.cancel()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            voice.close()
        }
    }
    LaunchedEffect(voiceState.error) {
        val error = voiceState.error ?: return@LaunchedEffect
        voice.clearError()
        notice = error
    }
    // New sessions start from the Settings default; changing it here only affects this send.
    var deliverAs by remember(sessionKey) {
        mutableStateOf(settingsPrefs.defaultDeliver.value.ifBlank { null })
    }
    val snackbarHostState = remember { SnackbarHostState() }
    // Arriving in the conversation — from the list or from a notification — means the alert
    // about it has served its purpose.
    LaunchedEffect(sessionKey) { notifier.cancel(sessionKey.slotKey) }
    var pulling by remember { mutableStateOf(false) }
    // Same limits as the WebUI; reading/compressing happens off the picker callback's
    // critical path only because these are local files, and failures keep the draft.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            notice = null
            val room = (ImageAttachments.MAX_IMAGES - attachments.size).coerceAtLeast(0)
            val picked = uris.take(room).mapNotNull { uri ->
                ImageAttachments.read(context, uri).getOrElse { error -> notice = error.message ?: "无法读取图片"; null }
            }
            val merged = attachments + picked
            val problem = ImageAttachments.validate(merged)
            if (problem != null) notice = problem else attachments = merged
        }
    }
    // Phone files are not on the agent's machine, so text is inlined and PDFs become
    // image parts — both shapes the Live protocol already accepts. Word is uploaded
    // whole to the host, then the prompt carries the returned path.
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            notice = null
            scope.launch {
                val remaining = (FileAttachments.MAX_FILES - files.size - uploadedFiles.size).coerceAtLeast(0)
                if (remaining == 0) {
                    notice = "最多附加 ${FileAttachments.MAX_FILES} 个文件"
                    return@launch
                }
                uris.take(remaining).forEach { uri ->
                    val name = FileAttachments.displayName(context, uri)
                    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                    when {
                        FileAttachments.isImage(name, mime) -> ImageAttachments.read(context, uri).fold(
                            onSuccess = { image ->
                                val merged = attachments + image
                                val problem = ImageAttachments.validate(merged)
                                if (problem != null) notice = problem else attachments = merged
                            },
                            onFailure = { error -> notice = error.message ?: "无法读取图片" },
                        )
                        FileAttachments.isPdf(name) || mime == "application/pdf" -> FileAttachments.pdfPages(context, uri).fold(
                            onSuccess = { pages ->
                                val room = (ImageAttachments.MAX_IMAGES - attachments.size).coerceAtLeast(0)
                                val merged = attachments + pages.take(room)
                                val problem = ImageAttachments.validate(merged)
                                if (room == 0) notice = "图片与 PDF 页面合计最多 ${ImageAttachments.MAX_IMAGES} 个"
                                else if (problem != null) notice = problem
                                else {
                                    attachments = merged
                                    if (pages.size > room) notice = "$name 只发送了前 $room 页"
                                }
                            },
                            onFailure = { error -> notice = error.message ?: "无法读取 PDF" },
                        )
                        FileAttachments.isUploadable(name, mime) -> {
                            uploadingFile = true
                            try {
                                FileAttachments.readForUpload(context, uri).fold(
                                    onSuccess = { request ->
                                        repo.live.uploadFiles(sessionKey.backendId, listOf(request)).fold(
                                            onSuccess = { paths ->
                                                val path = paths.firstOrNull()
                                                if (path.isNullOrBlank()) {
                                                    notice = "文档上传失败：服务器未返回路径"
                                                } else {
                                                    val merged = uploadedFiles + FileAttachments.UploadedFile(name, path, request.sizeBytes)
                                                    if (files.size + merged.size > FileAttachments.MAX_FILES) {
                                                        notice = "最多附加 ${FileAttachments.MAX_FILES} 个文件"
                                                    } else {
                                                        uploadedFiles = merged
                                                        notice = "已上传：$name"
                                                    }
                                                }
                                            },
                                            onFailure = { error -> notice = "文档上传失败：${error.message ?: "请检查服务器"}" },
                                        )
                                    },
                                    onFailure = { error -> notice = error.message ?: "无法读取文件" },
                                )
                            } finally {
                                uploadingFile = false
                            }
                        }
                        FileAttachments.isTextFile(name) -> FileAttachments.readText(context, uri).fold(
                            onSuccess = { file ->
                                val merged = files + file
                                val problem = FileAttachments.validate(merged)
                                if (problem != null) notice = problem else files = merged
                            },
                            onFailure = { error -> notice = error.message ?: "无法读取文件" },
                        )
                        else -> notice = "不支持：$name${mime?.let { "（$it）" } ?: ""}。支持图片、PDF、文本文件、Word 与 Excel。"
                    }
                }
            }
        }
    }
    // Fetch the complete bounded body before SAF creates the destination, so a failed download
    // never creates an empty/partial target. A write failure removes that target when possible.
    val downloadSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val download = pendingDownload
        pendingDownload = null
        when {
            download == null -> Unit
            uri == null -> notice = "已取消保存，未写入本地文件"
            else -> scope.launch {
                notice = withContext(Dispatchers.IO) {
                    saveDownloadedBytes(
                        bytes = download.bytes,
                        openTarget = { context.contentResolver.openOutputStream(uri, "wt") },
                        deleteTarget = { DocumentsContract.deleteDocument(context.contentResolver, uri) },
                    ).fold(
                        onSuccess = { "已保存：${downloadFileName(download.path)}" },
                        onFailure = { error -> error.message ?: "保存文件失败" },
                    )
                }
            }
        }
    }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember(sessionKey) { mutableStateOf<String?>(null) }
    var forkEntry by remember(sessionKey) { mutableStateOf<String?>(null) }
    var answered by remember(sessionKey) { mutableStateOf(emptySet<String>()) }
    var openedRequest by remember(sessionKey) { mutableStateOf<com.sam.pidash.domain.model.LiveUiRequest?>(null) }
    val pendingUiRequests = detail?.pendingUi?.filter { it.id !in answered }.orEmpty()
    val oldestPendingUiRequest = pendingUiRequests.firstOrNull()
    LaunchedEffect(sessionKey, oldestPendingUiRequest?.id, cachedSnapshot, screenResumed) {
        if (!screenResumed) return@LaunchedEffect
        if (cachedSnapshot != null) {
            openedRequest = null
            return@LaunchedEffect
        }
        val next = nextRequestToAutoOpen(detail?.pendingUi.orEmpty(), answered, openedRequest?.id)
        if (next != null) openedRequest = next
        else if (pendingUiRequests.isEmpty()) openedRequest = null
    }
    var approvalBusy by remember(sessionKey) { mutableStateOf(false) }
    var approvalError by remember(sessionKey) { mutableStateOf<String?>(null) }
    // Non-null while the interactive command console is open; "" means "ask for a command".
    var execCommand by remember(sessionKey) { mutableStateOf<String?>(null) }
    // Prompts the bridge still holds; refreshed after a send, a withdrawal or a state change.
    var queued by remember(sessionKey) { mutableStateOf<com.sam.pidash.domain.model.LiveQueue?>(null) }
    var queueSheet by remember(sessionKey) { mutableStateOf(false) }
    var queueBusy by remember(sessionKey) { mutableStateOf(false) }
    var queueError by remember(sessionKey) { mutableStateOf<String?>(null) }
    var queueRevision by remember(sessionKey) { mutableStateOf(0) }
    val supportsQueue = summary?.capabilities?.contains("input_queue") == true
    // The first detail arrival is a one-shot refresh; subsequent snapshot changes do not refetch.
    LaunchedEffect(sessionKey, summary?.status, queueRevision, supportsQueue, cachedSnapshot, detail != null) {
        if (!supportsQueue || cachedSnapshot != null) { queued = null; return@LaunchedEffect }
        queued = live.queue(sessionKey).getOrNull()
    }
    val goal = remember(detail) { detail?.let { liveGoalAnchor(it) } }
    val goalActionsEnabled = cachedSnapshot == null && summary?.status != "reconnecting"
    val activities = remember(detail) { detail?.let { projectLiveActivities(it) }.orEmpty() }
    val currentActivity = activities.lastOrNull()
    val currentOperation = if (sessionRunning) {
        currentActivity?.let(::runningOperationStatus)
    } else null
    val runningTool = remember(currentActivity) {
        currentActivity?.items?.lastOrNull {
            (it.role == "tool" || it.toolCallId != null) && it.status == "running"
        }
    }
    val operationDetail = remember(runningTool?.id, runningTool?.toolArgs) {
        runningTool?.let(::toolArgumentPreview)?.takeIf { it.isNotBlank() }
    }
    val operationText = remember(currentOperation, operationDetail) {
        currentOperation?.let { operationLabel(it, operationDetail) }
    }
    // One conversation, no view switch: the timeline is the page (see
    // docs/conversation-unified-view-plan.md). Each session starts at its own latest item, not
    // a restored list offset.
    val listState = remember(sessionKey) { LazyListState() }
    val scrollPolicy = remember(sessionKey) { LiveScrollPolicy() }
    var automaticScroll by remember(sessionKey) { mutableStateOf(false) }
    val nearLatestThreshold = with(LocalDensity.current) { 96.dp.roundToPx() }
    val background = remember(detail) { backgroundSnapshot(detail) }
    val schedules = remember(detail) { scheduleSummary(detail) }
    val proofJobList = remember(detail) { proofJobs(detail) }
    val subagentWorkList = remember(detail) { subagentWorkflow(detail) }
    val workState = liveWorkState(
        agentStatus = summary?.status,
        live = cachedSnapshot == null && backendStates[sessionKey.backendId]?.connected == true,
        background = background,
        schedule = schedules,
        needsInput = detail?.pendingUi?.any { it.id !in answered } == true,
        proofJobs = proofJobList,
        subagentWorkflow = subagentWorkList,
    )
    // The original workflow rows and sheet read the same projection, reduced by the same "is
    // this snapshot live" rule: cached or reconnecting records never present themselves as current.
    val visibleWork = workState.subagentWorkflow
    val workStale = visibleWork != null && !workState.isLive
    val goalState = remember(goal) { goalSummary(goal) }
    val sessionPath = remember(summary?.canonicalCwd, summary?.cwd) {
        summary?.canonicalCwd?.takeIf { it.isNotBlank() } ?: summary?.cwd.orEmpty()
    }
    val copyText = rememberCopyText()
    // The one conversation, in projection order: user bubbles, card-less replies and one grey
    // summary line per run of tool calls.
    val conversationRows = remember(timeline, subagentWorkList, background) {
        groupConversation(
            timeline,
            subagentWorkList?.workflows.orEmpty(),
            background?.tasks.orEmpty(),
            subagentWorkList?.agents.orEmpty(),
        )
    }
    // The same grouping the detail page uses, kept only for the breadcrumb row count.
    val rows = remember(timeline) { groupActivityDetail(timeline) }
    val backendState = backendStates[sessionKey.backendId]
    val connectionState = when {
        summary?.status == "reconnecting" -> DiagnosticsConnectionState.RECONNECTING
        backendState?.connected == true -> DiagnosticsConnectionState.CONNECTED
        backendState?.needsToken == true -> DiagnosticsConnectionState.NEEDS_AUTH
        backendState != null -> DiagnosticsConnectionState.DISCONNECTED
        else -> DiagnosticsConnectionState.UNKNOWN
    }
    // The trail is written with fsync, so it runs off the main thread; a full or unwritable
    // disk keeps the app running and is reported once through the snackbar instead.
    LaunchedEffect(sessionKey, detail != null, timeline.size, rows.size, cachedSnapshot != null, connectionState) {
        val recorded = withContext(Dispatchers.IO) {
            try {
                diagnostics.recordLiveBreadcrumb(
                    backendId = sessionKey.backendId,
                    slotKey = sessionKey.slotKey,
                    detailPresent = detail != null,
                    timelineCount = timeline.size,
                    rowCount = rows.size,
                    cachedSnapshot = cachedSnapshot != null,
                    connectionState = connectionState,
                )
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
        if (!recorded) notice = "无法保存诊断记录（存储空间不足或不可写）"
    }
    // Expansion used to live above the list for the "完整" view; the conversation's tool runs
    // now open their own step sheet, so the reader's expansion state is gone with it.
    // The real end of the conversation, appended as one list item: the background card and
    // proof-job entry. The agent's operation status is shown inside the composer instead.
    val runningStepRows = conversationRows.count { it is ConversationRow.Tools && it.running > 0 }
    val composerOperationText = composerOperationStatus(operationText, runningStepRows)
    val backgroundTail = remember(background) { backgroundSummary(background) }
    val backgroundStale = backgroundTail != null && !workState.isLive
    // Delegated work belongs to transcript rows, never to this appended tail.
    val conversationTail = ConversationTail(
        background = backgroundTail,
        backgroundStale = backgroundStale,
        proofJobs = workState.proofJobsLabel,
    )
    // One row per conversation row plus the top history item plus the optional single tail item.
    val historyHeader = conversationHistoryHeader(
        state = historyState,
        offline = cachedSnapshot != null,
        retained = detail?.entriesTruncated == true,
    )
    val visibleCount = conversationItemCount(
        conversationRows,
        conversationTail,
        historyHeader,
        background,
    )
    val visibleTail: Any? = if (conversationTail.isEmpty) {
        conversationRows.lastOrNull()
    } else conversationTail
    fun loadOlder() {
        if (historyHeader.canLoad) scope.launch { live.loadOlder(sessionKey) }
    }

    // Opening/subscribing is strictly read-only. Repository owns foreground handling
    // and releasing our lease when the focused screen is disposed.
    DisposableEffect(live, sessionKey) {
        live.focus(sessionKey)
        onDispose { live.unfocus(sessionKey) }
    }

    // Only user-initiated scrolling changes follow mode; content reflow and our own
    // scrolls must not turn a late cache/network snapshot into a new reading position.
    LaunchedEffect(listState, scrollPolicy, nearLatestThreshold) {
        snapshotFlow {
            val layout = listState.layoutInfo
            val first = layout.visibleItemsInfo.firstOrNull()
            val last = layout.visibleItemsInfo.lastOrNull()
            LiveScrollObservation(
                listState.isScrollInProgress, automaticScroll, layout.totalItemsCount,
                first?.key,
                last?.index, (last?.offset ?: 0) + (last?.size ?: 0), layout.viewportEndOffset,
            )
        }.collect { observation ->
            if (observation.scrolling && !observation.automatic && observation.count > 0) {
                // An older page filling in above the reader is not "the reader went back to the
                // newest message"; only a position that really is near the tail re-enables
                // following, so a prepend can never pull the list to the bottom.
                scrollPolicy.onUserScroll(
                    isNearLatest(
                        observation.count, observation.lastIndex, observation.lastEnd,
                        observation.viewportEnd, nearLatestThreshold,
                    ) && !isHistoryPrepend(observation.firstKey),
                )
            }
        }
    }

    // First content (including a cache hit) opens at the end; later updates follow
    // only until the reader scrolls away. A tall final item must also reach its bottom.
    LaunchedEffect(listState, visibleCount, visibleTail) {
        if (!scrollPolicy.shouldScroll(visibleCount, listState.isScrollInProgress)) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it == visibleCount }
        // The item count can stay the same while a cached or streaming card changes height.
        // Wait for the next layout before measuring the last item's bottom.
        withFrameNanos { }
        if (listState.layoutInfo.totalItemsCount != visibleCount ||
            !scrollPolicy.shouldScroll(visibleCount, listState.isScrollInProgress)) return@LaunchedEffect
        automaticScroll = true
        try {
            val index = visibleCount - 1
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) listState.scrollToItem(index)
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull { it.index == index }
            if (last != null) {
                val remaining = (last.offset + last.size - layout.viewportEndOffset + layout.afterContentPadding).coerceAtLeast(0)
                if (remaining > 0) listState.scrollBy(remaining.toFloat())
            }
            scrollPolicy.onAutoScroll()
        } finally {
            automaticScroll = false
        }
    }

    suspend fun ensureLease(): Result<Unit> {
        if (live.cachedSnapshots.value.containsKey(sessionKey)) return Result.failure(IllegalStateException("当前显示的是本机缓存，请先刷新同步会话"))
        if (live.leases.value.containsKey(sessionKey)) return Result.success(Unit)
        val current = live.details.value[sessionKey]?.summary
            ?: live.sessions.value.firstOrNull { it.key == sessionKey }?.summary
        if (current?.claim?.state == "claimed") {
            return Result.failure(IllegalStateException("其他端持有控制权，请先在该端释放；不会抢占。"))
        }
        return live.claim(sessionKey)
    }

    fun perform(label: String, close: Boolean = false, allowCached: Boolean = false, operation: suspend () -> Result<Unit>) {
        if (busy) return
        if (!allowCached && live.cachedSnapshots.value.containsKey(sessionKey)) {
            notice = "当前显示的是本机缓存，请先刷新同步会话"
            return
        }
        busy = true; notice = null
        scope.launch {
            val result = operation()
            busy = false
            result.fold(onSuccess = {
                notice = label
                if (close) dialog = null
            }, onFailure = { notice = it.message ?: "操作失败" })
        }
    }

    fun transition(restarting: Boolean, entryId: String? = null) {
        if (busy) return
        busy = true; notice = null
        scope.launch {
            val claimed = ensureLease()
            if (claimed.isFailure) {
                notice = claimed.exceptionOrNull()?.message ?: "取得控制权失败"
                busy = false
                return@launch
            }
            val result = if (restarting) live.restart(sessionKey) else live.fork(sessionKey, entryId.orEmpty())
            busy = false
            result.fold(onSuccess = { key ->
                dialog = null; forkEntry = null
                live.refreshAll()
                if (key != null) onOpenLive(key)
                else notice = "请求已接受，等待新进程注册；请返回列表刷新，不要重复执行。"
            }, onFailure = { notice = "${it.message ?: "操作失败"}；若结果不确定，请先刷新列表确认，勿立即重试。" })
        }
    }

    fun loadUsage(month: String?) {
        usageBusy = true
        scope.launch {
            repo.live.usage(sessionKey.backendId, month).fold(
                onSuccess = { report -> usage = report; usageMonth = report.month; usageBusy = false },
                onFailure = { error -> usageError = error.message ?: "无法读取用量"; usageBusy = false },
            )
        }
    }

    fun openExternalUrl(url: String) {
        // Leaves the app for the user's browser; only plain web links are accepted.
        if (!externalUrlAllowed(url)) { notice = "不支持的链接类型"; return }
        runCatching {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        }.onFailure { notice = "无法打开链接：${it.message}" }
    }

    fun closePreview() {
        previewRequest++
        preview = null
    }

    fun startFileDownload(path: String) {
        if (downloadingFile) {
            notice = "已有文件正在下载，请稍候"
            return
        }
        downloadingFile = true
        notice = "正在下载：${downloadFileName(path)}"
        scope.launch {
            val loaded = live.downloadFile(sessionKey.backendId, path)
            downloadingFile = false
            loaded.fold(
                onSuccess = { bytes -> pendingDownload = PendingFileDownload(path, bytes) },
                onFailure = { error -> notice = "下载失败：${error.message ?: "请检查服务器"}" },
            )
        }
    }

    fun loadFullDetail() {
        if (fullDetailLoading || detail?.compact != true) return
        fullDetailLoading = true
        fullDetailError = null
        scope.launch {
            live.loadFullDetail(sessionKey).fold(
                onSuccess = { fullDetailError = null },
                onFailure = { fullDetailError = it.message ?: "完整记录加载失败" },
            )
            fullDetailLoading = false
        }
    }

    fun openPathPreview(path: String) {
        previewError = null
        val cwd = summary?.canonicalCwd?.takeIf { it.isNotBlank() } ?: summary?.cwd
        val resolved = FileLinkPath.resolve(path, cwd)
        if (resolved == null) {
            previewError = "无法识别文件路径：$path"
            return
        }
        if (isBinaryDownloadPath(resolved)) {
            closePreview()
            notice = "此类型不支持文本预览，将下载原文件：${downloadFileName(resolved)}"
            startFileDownload(resolved)
            return
        }
        val request = ++previewRequest
        val pdf = FileLinkPath.isPdf(resolved)
        preview = LivePreviewState.Loading(resolved)
        scope.launch {
            val loaded = if (pdf) {
                repo.live.readFileBytes(sessionKey.backendId, resolved).map { LivePreviewState.Pdf(resolved, it) as LivePreviewState }
            } else {
                repo.live.readFile(sessionKey.backendId, resolved).map { LivePreviewState.Text(resolved, it) as LivePreviewState }
            }
            if (request != previewRequest) return@launch
            loaded.fold(
                onSuccess = { preview = it },
                onFailure = { error ->
                    preview = null
                    val reason = error.message ?: "无法读取文件"
                    previewError = if (pdf && reason.contains("HTTP 404")) {
                        "服务器不支持 PDF 预览；请更新并重启 Dashboard 后再试"
                    } else reason
                },
            )
        }
    }

    LaunchedEffect(pendingDownload) {
        pendingDownload?.let { downloadSaver.launch(downloadFileName(it.path)) }
    }

    // Every action reports through one channel: a snackbar that leaves on its own, so the
    // composer never keeps a stale line of feedback under the draft.
    LaunchedEffect(notice) {
        val message = notice ?: return@LaunchedEffect
        notice = null
        snackbarHostState.showSnackbar(message, withDismissAction = message.length > 24, duration = SnackbarDuration.Short)
    }

    CompositionLocalProvider(LocalServerCommandRunner provides { command ->
        execCommand = command
    }) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
                val accentColor = parseHexColor(aggregate?.meta?.color) ?: MaterialTheme.colorScheme.primary
                val emojiText = aggregate?.meta?.emoji?.takeIf { it.isNotBlank() } ?: "💬"
                val projectName = summary?.cwd?.trimEnd('/')?.substringAfterLast('/')?.ifBlank { summary.cwd } ?: "pi"
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                val showHeaderActions = maxWidth >= 600.dp && LocalDensity.current.fontScale <= 1.3f
                // Narrow screens and huge type drop the extra words, never the entry itself.
                val compactGoalChip = maxWidth < 480.dp || LocalDensity.current.fontScale > 1.2f
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                    // Clickable session title & emoji cluster (opens unified appearance + rename dialog)
                    Row(
                        Modifier.weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !busy) { notice = null; dialog = "meta" }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier.size(30.dp)
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                                .border(1.5.dp, accentColor, RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(emojiText, style = PiType.callout)
                        }
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    summary?.title ?: "Live Pi",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = PiType.pageTitle,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Icon(
                                    Icons.Filled.ArrowDropDown, contentDescription = null,
                                    modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            SessionSubtitleRow(
                                goal = goalState,
                                subtitle = listOfNotNull(projectName, summary?.model?.id).joinToString(" · "),
                                compactGoal = compactGoalChip,
                                onOpenGoal = { notice = null; showGoal = true },
                            )
                        }
                    }
                    // On narrow screens these remain available in the overflow menu.
                    if (showHeaderActions) {
                    Surface(
                        onClick = {
                            notice = null
                            perform("已重载扩展") { live.reload(sessionKey) }
                        },
                        enabled = !busy && summary?.status != "reconnecting",
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = Tints.Border)),
                    ) {
                        Text(
                            "重载",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            style = PiType.micro.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                        )
                    }
                    Surface(
                        onClick = { notice = null; dialog = "restart" },
                        enabled = !busy && !heldElsewhere,
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = Tints.Border)),
                    ) {
                        Text(
                            "重启",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            style = PiType.micro.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                        )
                    }
                    }
                    Box {
                        IconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Filled.MoreVert, "会话操作")
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            ContextUsageSummary(summary?.contextUsage, cachedSnapshot != null,
                                backendStates[sessionKey.backendId]?.connected == true && summary?.status != "reconnecting")
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("新建 Live Pi 会话…") }, enabled = !busy, onClick = {
                                menu = false; dialog = "new-session"
                            })
                            val canClear = summary?.canClear == true
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (canClear) "清空会话（保留旧记录）" else "清空会话（扩展不支持）",
                                    )
                                },
                                enabled = !busy && cachedSnapshot == null && canClear,
                                onClick = {
                                    menu = false; notice = null
                                    perform(
                                        if (summary?.status == "idle") "已请求清空；新会话就绪后会自动切换"
                                        else "已请求清空；当前回合结束后会自动切换"
                                    ) { live.clearSession(sessionKey) }
                                },
                            )
                            DropdownMenuItem(text = { Text("关闭会话…", color = MaterialTheme.colorScheme.error) },
                                enabled = !busy && cachedSnapshot == null && summary?.canShutdown == true,
                                onClick = { menu = false; dialog = "shutdown" })
                            DropdownMenuItem(text = { Text("刷新") }, enabled = !busy && !pulling, onClick = {
                                menu = false; perform("已刷新", allowCached = true) { live.refresh(sessionKey) }
                            })
                            DropdownMenuItem(
                                text = { Text("复制会话路径") },
                                enabled = sessionPath.isNotBlank(),
                                onClick = { menu = false; copyText(sessionPath) },
                            )
                            DropdownMenuItem(
                                text = { Text("复制诊断信息") },
                                // Reading crash logs is disk work; only the finished text returns
                                // to the main thread, because the clipboard belongs to it.
                                onClick = {
                                    menu = false
                                    scope.launch {
                                        val text = withContext(Dispatchers.IO) { diagnostics.exportText() }
                                            .getOrElse { error ->
                                                notice = "无法读取诊断信息：${error.javaClass.simpleName}"
                                                return@launch
                                            }
                                        copyText(text)
                                    }
                                },
                            )
                            listOf("meta" to "改名 / 表情 / 颜色 / 标签", "model" to "选择模型", "thinking" to "思考强度",
                                "tree" to "会话树（只读）").forEach { (id, label) ->
                                DropdownMenuItem(text = { Text(label) }, enabled = !busy, onClick = { menu = false; notice = null; dialog = id })
                            }
                            DropdownMenuItem(
                                text = { Text("审批与撤回记录（只读）…") },
                                onClick = { menu = false; notice = null; dialog = "audit" },
                            )
                            DropdownMenuItem(
                                text = { Text("运行命令（交互式）…") },
                                enabled = !summary?.canonicalCwd.isNullOrBlank(),
                                onClick = { menu = false; notice = null; execCommand = "" },
                            )
                            if (summary?.capabilities?.contains("context_view") == true) {
                                DropdownMenuItem(text = { Text("检查上下文（只读）") }, enabled = !busy,
                                    onClick = { menu = false; notice = null; dialog = "context" })
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        workState.backgroundCount?.takeIf { it > 0 }?.let { "后台命令（$it 个运行中）…" } ?: "后台命令…"
                                    )
                                },
                                enabled = background != null,
                                onClick = {
                                    menu = false; notice = null
                                    backgroundSelected = background?.activeBackgroundTasks()?.lastOrNull()?.taskId
                                    showBackground = true
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        when {
                                            subagentWorkList == null -> "子 Agent / 工作流（扩展未提供）…"
                                            subagentWorkList.activeCount > 0 -> "子 Agent / 工作流（${subagentWorkList.activeCount} 项进行中）…"
                                            subagentWorkList.hasRecords -> "子 Agent / 工作流（只读记录）…"
                                            else -> "子 Agent / 工作流（暂无记录）…"
                                        }
                                    )
                                },
                                enabled = subagentWorkList != null,
                                onClick = {
                                    menu = false; notice = null
                                    subagentSelected = null
                                    selectedCompletion = null
                                    showSubagentWorkflow = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(if (goal == null) "目标（未设置）…" else "目标（${goalState?.statusLabel ?: "已设置"}）…") },
                                onClick = { menu = false; notice = null; showGoal = true },
                            )
                            DropdownMenuItem(
                                text = { Text("用量统计…") },
                                onClick = {
                                    menu = false; notice = null
                                    usageError = null; usage = null; usageBusy = true
                                    scope.launch { loadUsage(usageMonth) }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("会话树 / 子 Agent…") },
                                onClick = {
                                    menu = false; notice = null
                                    treeError = null; tree = null; treeBusy = true
                                    scope.launch {
                                        repo.live.sessionTree(sessionKey).fold(
                                            onSuccess = { result -> tree = result; treeBusy = false },
                                            onFailure = { error -> treeError = error.message ?: "无法读取会话树"; treeBusy = false },
                                        )
                                    }
                                },
                            )
                            listOf("compact" to "压缩上下文…", "reload" to "重载扩展…", "restart" to "重启 Pi 进程…")
                                .forEach { (id, label) -> DropdownMenuItem(
                                    text = { Text(label) },
                                    enabled = !busy && if (id == "reload") summary?.status != "reconnecting" else !heldElsewhere,
                                    onClick = { menu = false; notice = null; dialog = id },
                                ) }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("重启 Dashboard…", color = MaterialTheme.colorScheme.error) },
                                enabled = !busy,
                                onClick = { menu = false; notice = null; dialog = "restart-dashboard" },
                            )
                            DropdownMenuItem(text = { Text("尚未支持的 WebUI 功能") }, onClick = { menu = false; notice = null; dialog = "remaining" })
                        }
                    }
                }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = Tints.Hairline))
            }
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).imePadding().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 2.dp)) {
                SelectionContainer {
                    Column(Modifier.heightIn(max = 100.dp).verticalScroll(rememberScrollState())) {
                        errors[sessionKey]?.takeIf { it != notice }?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = PiType.subhead)
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (quotes.isNotEmpty() || reviews.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().padding(bottom = 4.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    quotes.forEach { quote ->
                        Row(
                            Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(6.dp))
                                .padding(start = 6.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${selectionLabel(quote.role)}：${quote.text}", style = PiType.micro, maxLines = 1)
                            IconButton(onClick = { quotes = quotes - quote }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Filled.Close, "移除引用", Modifier.size(14.dp))
                            }
                        }
                    }
                    reviews.forEach { review ->
                        Row(
                            Modifier.background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(6.dp))
                                .padding(start = 6.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("批注：${review.content}", style = PiType.micro, maxLines = 1)
                            IconButton(onClick = { reviews = reviews - review }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Filled.Close, "移除批注", Modifier.size(14.dp))
                            }
                        }
                    }
                }
                if (files.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().padding(bottom = 4.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    files.forEach { file ->
                        Row(
                            Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                                .padding(start = 6.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${file.name} · ${FileAttachments.humanSize(file.sizeBytes)}" +
                                    if (file.truncated) "（截断）" else "",
                                style = PiType.micro,
                                maxLines = 1,
                            )
                            IconButton(onClick = { files = files - file }, modifier = Modifier.size(22.dp)) {
                                Icon(Icons.Filled.Close, "移除 ${file.name}", Modifier.size(14.dp))
                            }
                        }
                    }
                }
                if (uploadingFile) Text(
                    "文档上传中…",
                    modifier = Modifier.fillMaxWidth().padding(start = Spacing.md, bottom = 2.dp),
                    style = PiType.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (uploadedFiles.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().padding(bottom = 4.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    uploadedFiles.forEach { file ->
                        Row(
                            Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(6.dp))
                                .padding(start = 6.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${file.name} · ${FileAttachments.humanSize(file.sizeBytes)} · 已上传",
                                style = PiType.micro,
                                maxLines = 1,
                            )
                            IconButton(onClick = { uploadedFiles = uploadedFiles - file }, modifier = Modifier.size(22.dp)) {
                                Icon(Icons.Filled.Close, "移除 ${file.name}", Modifier.size(14.dp))
                            }
                        }
                    }
                }
                if (attachments.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    attachments.forEachIndexed { index, image ->
                        Box {
                            val preview = rememberAttachmentBitmap(image.data, maxPx = 320)
                            if (preview != null) Image(preview, "待发送图片 ${index + 1}", Modifier.size(56.dp),
                                contentScale = ContentScale.Crop)
                            else Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.surfaceVariant))
                            IconButton(onClick = { attachments = attachments - image },
                                modifier = Modifier.size(20.dp).align(Alignment.TopEnd)) {
                                Icon(Icons.Filled.Close, "移除图片 ${index + 1}", Modifier.size(14.dp))
                            }
                        }
                    }
                }
                val liveLine = composerStatusLine(
                    busy = busy,
                    sessionRunning = sessionRunning,
                    owned = owned,
                    hasOperationText = !operationText.isNullOrBlank(),
                )
                if (voiceHand != VoiceHand.OFF && voiceState.phase != VoiceInputPhase.Idle) {
                    val voiceLine = when (voiceState.phase) {
                        VoiceInputPhase.Connecting -> "正在连接语音识别…"
                        VoiceInputPhase.Listening -> voiceState.interim.ifBlank { "正在录音，点击结束" }
                        VoiceInputPhase.Transcribing -> voiceState.interim.ifBlank { "正在整理语音文字…" }
                        VoiceInputPhase.Idle -> ""
                    }
                    Text(
                        voiceLine,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.md, vertical = 2.dp),
                        style = PiType.caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (liveLine != null || (sessionRunning && heldElsewhere)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (sessionRunning || busy) {
                            PulsingDot(MaterialTheme.colorScheme.primary, size = 5.dp)
                            Spacer(Modifier.size(6.dp))
                        }
                        if (liveLine != null) Text(
                            liveLine,
                            modifier = Modifier.weight(1f),
                            style = PiType.action,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        ) else Spacer(Modifier.weight(1f))
                        if (sessionRunning && heldElsewhere) {
                            Spacer(Modifier.size(6.dp))
                            Text("其他端控制中", style = PiType.action, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                // Collapse this auxiliary row while not editing; its actions remain in the + menu.
                if (showComposerTools) Row(
                    Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        onClick = { notice = null; dialog = "model" },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = Tints.Border)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                summary?.model?.id ?: "选择模型",
                                modifier = Modifier.weight(1f),
                                style = PiType.micro.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                Icons.Filled.ArrowDropDown, contentDescription = null,
                                modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Surface(
                        onClick = { notice = null; dialog = "thinking" },
                        enabled = !busy,
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = Tints.Border)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("思考", style = PiType.micro, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                summary?.thinkingLevel?.takeIf { it.isNotBlank() } ?: "未知",
                                style = PiType.micro.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Icon(
                                Icons.Filled.ArrowDropDown, contentDescription = null,
                                modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Box {
                        Surface(
                            onClick = { promptsOpen = true },
                            enabled = !busy,
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = Tints.Border)),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("快捷", style = PiType.micro)
                                Icon(
                                    Icons.Filled.ArrowDropDown, contentDescription = null,
                                    modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        DropdownMenu(expanded = promptsOpen, onDismissRequest = { promptsOpen = false }) {
                            ContextUsageSummary(summary?.contextUsage, cachedSnapshot != null,
                                backendStates[sessionKey.backendId]?.connected == true && summary?.status != "reconnecting")
                            HorizontalDivider()
                            if (draft.isNotBlank()) DropdownMenuItem(
                                text = { Text("请先清空草稿", style = PiType.footnote) },
                                enabled = false, onClick = {},
                            )
                            liveQuickPrompts.forEach { (label, prompt) ->
                                DropdownMenuItem(text = { Text(label, style = PiType.footnote) }, enabled = !busy && draft.isBlank(), onClick = {
                                    draft = prompt; promptsOpen = false
                                })
                            }
                        }
                    }
                }
                // One GPT-style pill: attach and send sit inside the field container, so the
                // composer reads as a single object instead of three separate controls.
                if (supportsQueue) QueuedPromptsBar(
                    items = queued?.items.orEmpty(),
                    onOpen = { queueError = null; queueSheet = true },
                    modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs),
                )
                // Keep the persistent card under the composer as a fallback; the foreground
                // request itself is also opened above so a blocked conversation cannot hide it.
                val oldest = pendingUiRequests.firstOrNull()
                if (oldest != null && cachedSnapshot == null) {
                    ApprovalCard(
                        method = oldest.method,
                        title = oldest.title,
                        message = oldest.message,
                        pendingCount = pendingUiRequests.size,
                        busy = approvalBusy,
                        error = approvalError,
                        onAllow = {
                            approvalBusy = true; approvalError = null
                            scope.launch {
                                live.answer(sessionKey, oldest, value = "true").fold(
                                    onSuccess = { answered = answered + oldest.id; notifier.cancel(sessionKey.slotKey) },
                                    onFailure = { approvalError = it.message ?: "回答失败；请求可能已在其他端处理。" },
                                )
                                approvalBusy = false
                            }
                        },
                        onDeny = {
                            approvalBusy = true; approvalError = null
                            scope.launch {
                                live.answer(sessionKey, oldest, value = "false").fold(
                                    onSuccess = { answered = answered + oldest.id; notifier.cancel(sessionKey.slotKey) },
                                    onFailure = { approvalError = it.message ?: "回答失败；请求可能已在其他端处理。" },
                                )
                                approvalBusy = false
                            }
                        },
                        onOpen = { approvalError = null; openedRequest = oldest },
                        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs),
                    )
                }
                val deliveryLabel = when (deliverAs) {
                    "steer" -> "引导"
                    "followUp" -> "排队"
                    else -> null
                }
                if (deliveryLabel != null) Text(
                    "投递方式：$deliveryLabel",
                    modifier = Modifier.fillMaxWidth().padding(start = Spacing.md, bottom = 2.dp),
                    style = PiType.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                workStatusStrip(visibleWork, workStale, sessionRunning)?.let { model ->
                    WorkStatusStrip(
                        model = model,
                        onOpen = {
                            subagentSelected = null
                            selectedCompletion = null
                            showSubagentWorkflow = true
                        },
                        modifier = Modifier.padding(horizontal = Spacing.sm),
                    )
                }
                val canSend = !busy && !uploadingFile && cachedSnapshot == null && summary != null &&
                    voiceState.phase == VoiceInputPhase.Idle &&
                    (draft.isNotBlank() || attachments.isNotEmpty() || files.isNotEmpty() ||
                        uploadedFiles.isNotEmpty() || quotes.isNotEmpty() || reviews.isNotEmpty()) &&
                    ImageAttachments.validate(attachments) == null
                ComposerPill(
                    draft = draft,
                    statusText = composerOperationText,
                    onDraftChange = { draft = it },
                    enabled = !busy,
                    canSend = canSend,
                    onSend = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val typed = draft
                        val images = attachments
                        val sentQuotes = quotes
                        val sentReviews = reviews
                        val sentFiles = files
                        val sentUploaded = uploadedFiles
                        val filePrefix = listOf(
                            FileAttachments.prefix(sentFiles),
                            FileAttachments.uploadedPrefix(sentUploaded),
                        ).filter { it.isNotBlank() }.joinToString("\n\n")
                        val text = composeOutgoing(typed, sentQuotes, sentReviews, filePrefix)
                        perform("已发送") {
                            live.send(sessionKey, text, deliverAs, images).onSuccess {
                                queueRevision++
                                // Never discard the draft or the attachment on failed/uncertain delivery.
                                if (draft == typed) draft = ""
                                if (attachments == images) attachments = emptyList()
                                if (files == sentFiles) files = emptyList()
                                if (uploadedFiles == sentUploaded) uploadedFiles = emptyList()
                                if (quotes == sentQuotes) quotes = emptyList()
                                if (reviews == sentReviews) reviews = emptyList()
                                if (settingsPrefs.collapseKeyboard.value) keyboard?.hide()
                            }
                        }
                    },
                    onFocusChange = { composerFocused = it },
                    maxHeight = composerMaxHeight,
                    onAbort = if (sessionRunning && !heldElsewhere) {
                        {
                            perform("已请求中止") {
                                aborting = true
                                try { live.abort(sessionKey) } finally { aborting = false }
                            }
                        }
                    } else null,
                    abortEnabled = !busy,
                    aborting = aborting,
                    voicePhase = if (voiceHand == VoiceHand.OFF) voiceState.phase else VoiceInputPhase.Idle,
                    voiceInterim = if (voiceHand == VoiceHand.OFF) voiceState.interim else "",
                    onVoice = if (voiceHand == VoiceHand.OFF) ::onVoiceAction else null,
                    voiceEnabled = asrAvailable,
                ) {
                    Box {
                        var addMenu by remember { mutableStateOf(false) }
                        var addMenuShowTools by remember { mutableStateOf(false) }
                        IconButton(enabled = !busy, onClick = {
                            addMenuShowTools = !showComposerTools
                            addMenu = true
                        }, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Filled.Add, "附加内容", modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                            ContextUsageSummary(summary?.contextUsage, cachedSnapshot != null,
                                backendStates[sessionKey.backendId]?.connected == true && summary?.status != "reconnecting")
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("技能…（筛选并插入）") },
                                enabled = !busy && summary != null,
                                onClick = { addMenu = false; skillPickerOpen = true },
                            )
                            HorizontalDivider()
                            if (addMenuShowTools) {
                                DropdownMenuItem(
                                    text = { Text("模型：${summary?.model?.id ?: "选择模型"}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = { addMenu = false; notice = null; dialog = "model" },
                                )
                                DropdownMenuItem(
                                    text = { Text("思考：${summary?.thinkingLevel?.takeIf { it.isNotBlank() } ?: "未知"}") },
                                    onClick = { addMenu = false; notice = null; dialog = "thinking" },
                                )
                                if (draft.isNotBlank()) DropdownMenuItem(
                                    text = { Text("快捷：请先清空草稿") }, enabled = false, onClick = {},
                                )
                                liveQuickPrompts.forEach { (label, prompt) ->
                                    DropdownMenuItem(
                                        text = { Text("快捷：$label") }, enabled = draft.isBlank(),
                                        onClick = { addMenu = false; draft = prompt },
                                    )
                                }
                                HorizontalDivider()
                            }
                            DropdownMenuItem(
                                text = { Text("图片（最多 ${ImageAttachments.MAX_IMAGES} 张）") },
                                enabled = attachments.size < ImageAttachments.MAX_IMAGES,
                                onClick = { addMenu = false; picker.launch("image/*") },
                            )
                            DropdownMenuItem(
                                text = { Text("图片 / 文本 / PDF / Word / Excel") },
                                enabled = !uploadingFile && files.size + uploadedFiles.size < FileAttachments.MAX_FILES,
                                onClick = { addMenu = false; filePicker.launch(arrayOf("*/*")) },
                            )
                            HorizontalDivider()
                            listOf(null to "投递：默认", "steer" to "投递：引导", "followUp" to "投递：排队")
                                .forEach { (value, label) ->
                                    DropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                if (deliverAs == value) Icon(
                                                    Icons.Filled.Check, contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Text(label)
                                            }
                                        },
                                        onClick = { addMenu = false; deliverAs = value },
                                    )
                                }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding)
                .onSizeChanged { voiceFabContainerSize = it },
        ) {
        Column(Modifier.fillMaxSize()) {
            if (cachedSnapshot != null) {
                Text(
                    if (cachedSnapshot.truncated) "本机缓存（部分内容未缓存）· 等待服务器同步" else "本机缓存 · 等待服务器同步",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    style = PiType.footnote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val backend = backendStates[sessionKey.backendId]
            // A disk snapshot can outlive the reconnect: say so instead of letting a stale
            // transcript look current. A healthy connection keeps the quiet line below.
            liveCacheSyncFailureBanner(
                hasCachedSnapshot = cachedSnapshot != null,
                error = errors[sessionKey],
            )?.let {
                Text(it, Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error, style = PiType.subhead)
            }
            if (backend?.connected != true || backend.message != null) {
                Text(backend?.message ?: if (backend?.needsToken == true) "需要重新输入访问令牌" else "连接中断或正在连接；下方可能是缓存内容。",
                    Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error, style = PiType.subhead)
            }
            val atBottom by remember(listState) {
                derivedStateOf {
                    val info = listState.layoutInfo
                    val last = info.visibleItemsInfo.lastOrNull()
                    last == null || (last.index >= info.totalItemsCount - 1 &&
                        last.offset + last.size <= info.viewportEndOffset + 8)
                }
            }
            BottomRefreshBox(
                isRefreshing = pulling,
                atBottom = { !listState.canScrollForward },
                enabled = !busy,
                gestureKey = sessionKey,
                onRefresh = {
                    if (!pulling) {
                        pulling = true
                        scope.launch {
                            try {
                                live.refresh(sessionKey).onFailure { notice = "刷新失败：${it.message}" }
                            } finally { pulling = false }
                        }
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                // On a tablet or unfolded phone the transcript stops growing at reading width
                // instead of stretching a 900 dp line of prose across the screen.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                val side = if (maxWidth > ProseMaxWidth) (maxWidth - ProseMaxWidth) / 2 else Spacing.md
                val emptyState = liveTranscriptEmptyState(
                    hasDetail = detail != null,
                    cacheLoading = sessionKey in cacheLoading,
                    visibleRows = visibleCount,
                )
                if (visibleCount == 0) {
                    LiveTranscriptEmpty(emptyState ?: LiveTranscriptEmptyState.NoMessages, maxHeight)
                } else ConversationTimeline(
                    rows = conversationRows,
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    // Extra bottom space keeps the "最新" pill off the last line when pinned.
                    contentPadding = PaddingValues(
                        start = side, end = side, top = Spacing.xs, bottom = 40.dp,
                    ),
                    onOpenPath = ::openPathPreview,
                    onOpenUrl = ::openExternalUrl,
                    onFork = { entryId -> notice = null; forkEntry = entryId; dialog = "fork" },
                    enabled = !busy && !heldElsewhere && cachedSnapshot == null,
                    onQuote = { item ->
                        normalizeQuote(item.text)?.let { quoted ->
                            if (quotes.size >= 4) notice = "一次最多引用 4 段"
                            else quotes = quotes + AppQuote("q${item.id}", quoted, item.role, item.entryId)
                        }
                    },
                    onAnnotate = { item ->
                        val quoted = normalizeQuote(item.text).orEmpty()
                        annotating = AppReviewItem("c${item.id}", selectionLabel(item.role), quoted.ifBlank { null }, "")
                    },
                    onLoadImages = ::loadFullDetail,
                    fullDetailLoading = fullDetailLoading,
                    fullDetailError = fullDetailError,
                    onLoadFullDetail = ::loadFullDetail,
                    history = historyHeader,
                    onLoadOlder = ::loadOlder,
                    workStale = workStale,
                    background = background,
                    backgroundStale = backgroundStale,
                    onOpenBackgroundTask = { taskId ->
                        backgroundSelected = taskId
                        showBackground = true
                    },
                    onOpenAgent = { workId ->
                        selectedCompletion = null
                        subagentSelected = workId
                        showSubagentWorkflow = true
                    },
                    onOpenCompletion = { completion ->
                        selectedCompletion = completion
                        subagentSelected = completion.workId
                        showSubagentWorkflow = true
                    },
                    tail = conversationTail,
                    onOpenBackground = {
                        backgroundSelected = background?.activeBackgroundTasks()?.lastOrNull()?.taskId
                        showBackground = true
                    },
                    onOpenProofJobs = { showProofJobs = true },
                )
                JumpToLatestPill(
                    visible = !atBottom && listState.layoutInfo.totalItemsCount > 0,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = Spacing.md, bottom = Spacing.sm),
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch {
                            val last = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                            listState.animateScrollToItem(last)
                        }
                    },
                )
                }
            }
        }
        if (voiceHand != VoiceHand.OFF) {
            val basePosition = voiceFabPosition ?: defaultVoiceFabPosition(voiceHand)
            val fabSizePx = with(LocalDensity.current) { (56.dp + 16.dp).toPx() }
            val insetPx = with(LocalDensity.current) { 16.dp.toPx() }
            val baseOffset = voiceFabOffsetPx(
                basePosition,
                voiceFabContainerSize.width,
                voiceFabContainerSize.height,
                fabSizePx,
                insetPx,
            )
            val maxX = (voiceFabContainerSize.width - fabSizePx - insetPx).coerceAtLeast(insetPx)
            val maxY = (voiceFabContainerSize.height - fabSizePx - insetPx).coerceAtLeast(insetPx)
            VoiceHoldFab(
                phase = voiceState.phase,
                side = voiceHand,
                onStart = { startVoice() },
                onStop = { voice.stop() },
                onCancel = { voice.cancel() },
                onClick = ::onVoiceAction,
                enabled = asrAvailable,
                onDrag = { delta ->
                    val x = (baseOffset.first + voiceFabDragOffset.x + delta.x).coerceIn(insetPx, maxX)
                    val y = (baseOffset.second + voiceFabDragOffset.y + delta.y).coerceIn(insetPx, maxY)
                    voiceFabDragOffset = Offset(x - baseOffset.first, y - baseOffset.second)
                },
                onDragEnd = {
                    val availableWidth = (voiceFabContainerSize.width - fabSizePx - 2 * insetPx).coerceAtLeast(0f)
                    val availableHeight = (voiceFabContainerSize.height - fabSizePx - 2 * insetPx).coerceAtLeast(0f)
                    val x = if (availableWidth > 0f) {
                        (baseOffset.first + voiceFabDragOffset.x - insetPx) / availableWidth
                    } else basePosition.x
                    val y = if (availableHeight > 0f) {
                        (baseOffset.second + voiceFabDragOffset.y - insetPx) / availableHeight
                    } else basePosition.y
                    settingsPrefs.setVoiceFabPosition(clampVoiceFabPosition(x, y))
                    voiceFabDragOffset = Offset.Zero
                },
                modifier = Modifier.offset {
                    IntOffset(
                        (baseOffset.first + voiceFabDragOffset.x).roundToInt(),
                        (baseOffset.second + voiceFabDragOffset.y).roundToInt(),
                    )
                },
            )
        }
        }
        }
    }

        annotating?.let { draftReview ->
            var note by remember(draftReview.id) { mutableStateOf("") }
            AlertDialog(shape = Radii.sheet,
                onDismissRequest = { annotating = null },
                title = { Text("批注", style = PiType.pageTitle) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        draftReview.quote?.let { quoted ->
                            Text("${draftReview.label}：$quoted", style = PiType.subhead,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedTextField(value = note, onValueChange = { note = it }, minLines = 3,
                            placeholder = { Text("写下你的批注…") }, modifier = Modifier.fillMaxWidth())
                    }
                },
                confirmButton = {
                    TextButton(enabled = note.isNotBlank(), onClick = {
                        reviews = reviews + draftReview.copy(content = note.trim())
                        annotating = null
                    }) { Text("添加") }
                },
                dismissButton = { TextButton(onClick = { annotating = null }) { Text("取消") } },
            )
        }
        if (usage != null || usageError != null || usageBusy) {
            Dialog(onDismissRequest = { usage = null; usageError = null; usageBusy = false }) {
                Surface(shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(12.dp).verticalScroll(rememberScrollState())) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("用量统计", style = PiType.callout, modifier = Modifier.weight(1f))
                            TextButton(enabled = !usageBusy, onClick = {
                                shiftMonth(usageMonth ?: usage?.month.orEmpty(), -1)?.let { loadUsage(it) }
                            }) { Text("◀") }
                            Text(usageMonth?.takeIf { it.isNotBlank() } ?: "本月", style = PiType.action)
                            TextButton(enabled = !usageBusy, onClick = {
                                shiftMonth(usageMonth ?: usage?.month.orEmpty(), 1)?.let { loadUsage(it) }
                            }) { Text("▶") }
                        }
                        if (usageBusy) Text("读取中…", style = PiType.action)
                        usageError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = PiType.subhead) }
                        usage?.let { report ->
                            Text(
                                "${humanTokens(report.total.totalTokens)} tokens · ${report.currency} ${humanUsd(report.total.costUsd)}" +
                                    " · 缓存命中 ${cacheHitPercent(report.total)}% · ${report.recordCount} 条记录",
                                style = PiType.subhead,
                            )
                            Text(
                                "输入 ${humanTokens(report.total.inputTokens)} · 输出 ${humanTokens(report.total.outputTokens)}" +
                                    " · 缓存读 ${humanTokens(report.total.cacheReadTokens)}",
                                style = PiType.action,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (report.timezone.isNotBlank()) Text("时区 ${report.timezone}",
                                style = PiType.action, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            val models = remember(report) { topModels(report) }
                            if (models.isNotEmpty()) {
                                Text("按模型", style = PiType.action)
                                models.forEach { model ->
                                    Text(
                                        "· ${model.key}  ${humanTokens(model.totalTokens)}  ${humanUsd(model.costUsd)}",
                                        style = PiType.subhead,
                                    )
                                }
                            }
                            val sessions = remember(report) { topSessions(report) }
                            if (sessions.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text("按会话", style = PiType.action)
                                sessions.forEach { item ->
                                    Text(
                                        "· ${item.label.ifBlank { item.key.take(8) }}  ${humanTokens(item.totalTokens)}  ${humanUsd(item.costUsd)}",
                                        style = PiType.subhead,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { usage = null; usageError = null; usageBusy = false }) { Text("关闭") }
                        }
                    }
                }
            }
        }
        if (showBackground && background != null) {
            BackgroundCommandsDialog(
                snapshot = background,
                selected = backgroundSelected,
                busy = busy || !workState.isLive,
                stale = !workState.isLive,
                onSelect = { backgroundSelected = it },
                onDismiss = { showBackground = false },
                onMoveToBackground = { task ->
                    val toolCallId = task.toolCallId
                    if (toolCallId.isNullOrBlank()) notice = "这个命令没有可移交的工具调用标识"
                    else perform("已请求转入后台") { live.backgroundToolCall(sessionKey, toolCallId) }
                },
            )
        }
        if (showProofJobs && proofJobList != null) {
            ProofJobsDialog(proofJobList, stale = !workState.isLive, onDismiss = { showProofJobs = false })
        }
        if (showSubagentWorkflow && subagentWorkList != null) {
            val current = visibleWork ?: subagentWorkList
            val focused = focusedWork(current, subagentSelected, selectedCompletion)
            // Same sheet as the status bar and inline completion cards: one job, one view.
            SubagentWorkflowDialog(
                work = focused,
                stale = !workState.isLive,
                onDismiss = {
                    showSubagentWorkflow = false
                    subagentSelected = null
                    selectedCompletion = null
                },
            )
        }
        if (showGoal) {
            val current = goal
            if (current == null) {
                AlertDialog(shape = Radii.sheet,
                    onDismissRequest = { showGoal = false },
                    title = { Text("目标", style = PiType.pageTitle) },
                    text = { Text("这个会话还没有目标记录。设置或修改目标仍由 Agent 用 /goal 命令完成。") },
                    confirmButton = {
                        TextButton(onClick = { showGoal = false; draft = "/goal " }) { Text("用 /goal 设置") }
                    },
                    dismissButton = { TextButton(onClick = { showGoal = false }) { Text("关闭") } },
                )
            } else {
                LiveGoalDialog(
                    goal = current,
                    busy = busy,
                    onDismiss = { showGoal = false },
                    onEditWithCommand = { showGoal = false; draft = "/goal " },
                    onPause = if (goalActionsEnabled) {
                        { showGoal = false; perform("已请求暂停目标") { live.send(sessionKey, "/goal pause") } }
                    } else null,
                    onResume = if (goalActionsEnabled) {
                        { showGoal = false; perform("已请求恢复目标") { live.send(sessionKey, "/goal resume") } }
                    } else null,
                    onClear = if (goalActionsEnabled) {
                        { showGoal = false; perform("已请求清理目标") { live.send(sessionKey, "/goal clear --yes") } }
                    } else null,
                )
            }
        }
        if (tree != null || treeError != null || treeBusy) {
            val rows = remember(tree) { tree?.let { sessionTreeRows(it.sessions) }.orEmpty() }
            Dialog(onDismissRequest = { tree = null; treeError = null; treeBusy = false }) {
                Surface(shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(12.dp).verticalScroll(rememberScrollState())) {
                        Text("会话树 / 子 Agent", style = PiType.callout)
                        Text(
                            when {
                                treeBusy -> "读取中…"
                                treeError != null -> treeError!!
                                else -> "${rows.size} 个会话文件" + if (tree?.truncated == true) "（已截断）" else ""
                            },
                            style = PiType.action,
                            color = if (treeError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        rows.forEach { row ->
                            Row(Modifier.fillMaxWidth().padding(start = (row.depth * 14).dp, top = 3.dp, bottom = 3.dp)) {
                                Text(if (row.forked) "└ " else "", style = PiType.action,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        sessionTreeLabel(row.entry),
                                        style = PiType.subhead,
                                        color = if (row.entry.isFocus) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    )
                                    val sub = listOfNotNull(
                                        row.entry.cwd,
                                        row.entry.forkAnchorId?.take(8)?.let { "分叉点 $it…" },
                                        row.forks.takeIf { it > 0 }?.let { "$it 个子 Agent" },
                                    ).joinToString(" · ")
                                    if (sub.isNotBlank()) Text(sub, style = PiType.action,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { tree = null; treeError = null; treeBusy = false }) { Text("关闭") }
                        }
                    }
                }
            }
        }
        execCommand?.let { initial ->
            ExecConsole(
                initialCommand = initial,
                cwd = summary?.canonicalCwd.orEmpty(),
                openCommand = { live.exec(sessionKey) },
                onDismiss = { execCommand = null },
            )
        }
        val dismiss = { if (!busy) { dialog = null; forkEntry = null } }
        when (dialog) {
            "title", "meta" -> LiveMetadataDialog(
                meta = aggregate?.meta,
                busy = busy,
                error = notice,
                onDismiss = dismiss,
                initialTitle = summary?.title ?: summary?.sessionName.orEmpty(),
            ) { tags, pinned, emoji, color, nextTitle ->
                perform("会话装扮与名称已更新", close = true) {
                    if (nextTitle != null) {
                        val renamed = live.rename(sessionKey, nextTitle)
                        if (renamed.isFailure) return@perform renamed
                    }
                    val saved = live.patchMeta(sessionKey, tags, pinned, emoji, color)
                    if (saved.isFailure && nextTitle != null) {
                        Result.failure(IllegalStateException("名称已更新，但装扮保存失败：${saved.exceptionOrNull()?.message ?: "请重试"}"))
                    } else saved
                }
            }
            "model", "thinking" -> LiveModelDialog(repo, sessionKey, summary, dialog == "thinking", busy, notice, dismiss,
                // Model and thinking switches ride the shared command whitelist, exactly like
                // the WebUI. They must not require a lease, otherwise a phone that is merely
                // watching a session owned by another client can never change either.
                onModel = { option -> perform("模型已更新", close = true) {
                    live.setModel(sessionKey, option.provider, option.id)
                } },
                onThinking = { level -> perform("已请求切换思考等级", close = true) {
                    live.setThinking(sessionKey, level)
                } },
            )
            "new-session" -> NewLiveSessionDialog(
                repo = repo,
                backends = configuredBackends.filter { it.id == sessionKey.backendId },
                onDismiss = dismiss,
                onOpen = { key -> dialog = null; onOpenLive(key) },
            )
            "shutdown" -> LiveShutdownDialog(repo, sessionKey, summary?.title ?: "Pi",
                onDismiss = dismiss,
                onAccepted = { dialog = null; onBack() },
            )
            "context", "tree" -> LiveInspectionDialog(repo, sessionKey, dialog == "context", dismiss)
            "audit" -> LiveAuditDialog(live, sessionKey, dismiss)
            "restart-dashboard" -> AlertDialog(
                shape = Radii.sheet,
                onDismissRequest = { dismiss() },
                title = { Text("重启 Dashboard？", style = PiType.pageTitle) },
                text = {
                    Text(
                        "网页、手机和所有会话连接会暂时断开。仅当 Dashboard 由 systemd 托管且设置了 Restart=always 时，服务才会自动回来；正在进行的操作可能被中断。",
                        style = PiType.footnote,
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            notice = null
                            scope.launch {
                                val result = live.restartDashboard(sessionKey.backendId)
                                busy = false
                                result.fold(
                                    onSuccess = {
                                        dialog = null
                                        notice = "Dashboard 正在重启，连接会自动恢复"
                                    },
                                    onFailure = { error -> notice = "重启失败：${error.message ?: "请求未成功"}" },
                                )
                            }
                        },
                    ) { Text("确认重启", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(enabled = !busy, onClick = { dismiss() }) { Text("取消") } },
            )
            "compact", "reload", "restart", "fork" -> {
                val action = dialog
                val label = when (action) { "compact" -> "压缩上下文"; "reload" -> "重载扩展"; "restart" -> "重启 Pi 进程"; else -> "从此用户消息分叉" }
                val realFork = forkEntry?.takeIf { id -> timeline.any { it.role == "user" && it.forkable && it.entryId == id } }
                AlertDialog(shape = Radii.sheet, onDismissRequest = { dismiss() }, title = { Text("确认$label？", style = PiType.pageTitle) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (action == "fork") "将从真实用户条目 ${realFork ?: "（条目已不可用）"} 创建分支。" else "这会修改正在运行的 Pi 会话。")
                            Text("执行时将尝试取得控制权，不会抢占其他端。不会自动重试；服务器不支持或拒绝时会显示原始错误。")
                            notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    },
                    confirmButton = { TextButton(enabled = !busy && !heldElsewhere && cachedSnapshot == null && (action != "fork" || realFork != null), onClick = {
                        when (action) {
                            "fork" -> transition(false, realFork)
                            "restart" -> transition(true)
                            else -> perform("已请求$label", close = true) {
                                ensureLease().fold(onSuccess = {
                                    if (action == "compact") live.compact(sessionKey) else live.reload(sessionKey)
                                }, onFailure = { Result.failure(it) })
                            }
                        }
                    }) { Text("确认执行") } },
                    dismissButton = { TextButton(enabled = !busy, onClick = { dismiss() }) { Text("取消") } },
                )
            }
            "remaining" -> AlertDialog(shape = Radii.sheet, onDismissRequest = { dismiss() }, title = { Text("原生 Live Pi 范围", style = PiType.pageTitle) },
                text = { Text("已支持实时对话与会话控制。文件浏览/上传、PTY 终端、完整工作流图谱和复杂编辑仍请使用 WebUI；此处不宣称完整功能对齐。") },
                confirmButton = { TextButton(onClick = { dismiss() }) { Text("知道了") } })
        }

        if (skillPickerOpen) LiveSkillPickerSheet(
            repo = live,
            backendId = sessionKey.backendId,
            cwd = summary?.canonicalCwd?.takeIf { it.isNotBlank() } ?: summary?.cwd,
            draft = draft,
            onDismiss = { skillPickerOpen = false },
            onApply = { name ->
                val next = insertSkillDraft(draft, name)
                if (next == null) {
                    notice = "技能名包含不支持的字符，未插入"
                } else {
                    draft = next
                    skillPickerOpen = false
                    notice = "已插入技能：$name"
                }
            },
        )

        previewError?.let { message ->
            AlertDialog(shape = Radii.sheet, onDismissRequest = { previewError = null }, title = { Text("预览失败", style = PiType.pageTitle) },
                text = { Text(message) }, confirmButton = { TextButton(onClick = { previewError = null }) { Text("知道了") } })
        }
        preview?.let { current ->
            when (current) {
                is LivePreviewState.Pdf -> PdfPreviewDialog(current.path, current.bytes, { startFileDownload(current.path) }, ::closePreview)
                is LivePreviewState.Loading, is LivePreviewState.Text -> FilePreviewDialog(
                    path = current.path,
                    content = (current as? LivePreviewState.Text)?.content,
                    onOpenPath = ::openPathPreview,
                    onOpenUrl = ::openExternalUrl,
                    onDownload = { startFileDownload(current.path) },
                    onDismiss = ::closePreview,
                )
            }
        }
        if (queueSheet) QueuedPromptsSheet(
            items = queued?.items.orEmpty(),
            active = queued?.active,
            busy = queueBusy,
            error = queueError,
            onCancel = { item ->
                queueBusy = true; queueError = null
                scope.launch {
                    live.cancelQueued(sessionKey, item.id).fold(
                        onSuccess = { queueRevision++; queueError = null },
                        onFailure = { queueError = it.message ?: "撤回失败；这条可能已经开始执行。" },
                    )
                    queueBusy = false
                }
            },
            onDismiss = { queueSheet = false },
        )
        openedRequest?.let { request ->
            // Only an explicit answer invokes the repository; never auto-answer prompts.
            LiveExtensionDialog(request = request, onAnswer = { value, cancelled ->
                live.answer(sessionKey, request, value, cancelled).onSuccess {
                    answered = answered + request.id
                    notifier.cancel(sessionKey.slotKey)
                    openedRequest = null
                }
            })
        }
    }

    @Composable
    internal fun LiveTimelineCard(item: LiveTimelineItem, enabled: Boolean, onFork: (String) -> Unit) {
        val tool = item.toolName != null || item.role == "tool" || item.role == "toolResult"
        val background = when {
            item.isError -> MaterialTheme.colorScheme.errorContainer
            item.role == "user" -> MaterialTheme.colorScheme.primaryContainer
            tool -> MaterialTheme.colorScheme.surfaceVariant
            else -> MaterialTheme.colorScheme.secondaryContainer
        }
        Column(Modifier.fillMaxWidth().background(background, MaterialTheme.shapes.medium).padding(12.dp)) {
            Text("${item.role}${item.toolName?.let { " · $it" } ?: ""}${if (item.isError) " · 错误" else ""}", style = PiType.action)
            SelectionContainer {
                Text(item.text.ifBlank { if (item.thinkingCount > 0) "🤔" else "（等待内容…）" },
                    style = if (tool) PiType.subhead.copy(
                        fontFamily = PiType.codeFamily,
                        fontFeatureSettings = PiType.codeFeatureSettings,
                    ) else PiType.callout)
            }
            if (item.role == "user" && item.forkable && !item.entryId.isNullOrBlank()) {
                TextButton(enabled = enabled, onClick = { onFork(item.entryId) }) { Text("从此消息分叉…") }
            }
        }
    }

    /** Marks the way back to the newest message once the reader has scrolled into history. */
    @Composable
    private fun JumpToLatestPill(visible: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
        AnimatedVisibility(
            visible = visible,
            modifier = modifier,
            enter = fadeIn(Motion.fast()) + scaleIn(Motion.fast(), initialScale = 0.9f),
            exit = fadeOut(Motion.fast()) + scaleOut(Motion.fast(), targetScale = 0.9f),
        ) {
            Surface(
                onClick = onClick,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = Tints.Border)),
                shadowElevation = 2.dp,
            ) {
                Row(
                    Modifier.padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        Icons.Filled.KeyboardArrowDown, contentDescription = null,
                        modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary,
                    )
                Text(
                    "最新",
                    style = PiType.micro.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
