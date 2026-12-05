import { useState, useRef, useCallback, useEffect, useMemo, useContext, lazy, Suspense } from 'react'

import { Virtuoso, type VirtuosoHandle } from 'react-virtuoso'
import { useNavigate, useSearchParams } from 'react-router-dom'
import { useAppSelector, useAppDispatch } from '../store'
import {
  switchSlot, createSlot, deleteSlot, fetchHistory,
  loadOlderMessages, appendMessage,
  setSlotRunning, setSlotStopping, setPendingInput, clearResendQueued, promoteQueued,
} from '../store/chatSlice'
import { sseSlotTitle } from '../store/dashboardSlice'
import { api } from '../api/client'
import { recordDirUsage, migratePinnedDirs } from '../store/dirFrequency'
import TypewriterText from '../components/TypewriterText'
import MaterialIcon from '../components/MaterialIcon'
const DocumentPanel = lazy(() => import('../components/DocumentPanel'))
import FileBrowser from '../components/FileBrowser'
import TerminalPanel from '../features/terminal/TerminalPanel'
import ReferencedFiles from '../components/ReferencedFiles'
import DocumentPreviewModal from '../components/DocumentPreviewModal'
import ReviewCommentsDialog from '../components/ReviewCommentsDialog'
import { SelectionQuoteMenu, QuoteCommentPopover } from '../components/SelectionQuoteMenu'
import ErrorBoundary from '../components/ErrorBoundary'
import { useReferencedFiles } from '../hooks/useReferencedFiles'
import WelcomeView from '../components/WelcomeView'
import SlashCommandMenu from '../components/SlashCommandMenu'
import PathCompleteMenu from '../components/PathCompleteMenu'
import FileMentionMenu from '../components/FileMentionMenu'
import { usePanelState, detectFileType, type Comment } from '../hooks/usePanelState'
import { useArmedConfirm } from '../hooks/useArmedConfirm'
import { useDocumentComments } from '../hooks/useDocumentComments'
import { useChatQuoteSelection, type SelectionTarget } from '../hooks/useChatQuoteSelection'
import { buildQuoteReplyMessage, CHAT_REVIEW_INTRO, commentReviewItems, selectionLabel, type QuotedText, type ReviewItem } from '../utils/reviewComments'
import { loadFileComments, saveFileComments } from '../api/fileComments'
import { resolvePath } from '../utils/resolvePath'
import { clipboardFiles, splitFilesByKind, pastedFileRef } from '../utils/clipboardFiles'
import { resolveFileRef, uploadAttachedFiles, withAttachedFile } from '../utils/attachmentIntake'
import { base64ToFile, formatBytes, imageBudgetForCount, prepareImageForAttach, type PreparedImage } from '../utils/imageResize'
import { LIVE_SESSION_MAX_IMAGES } from '@shared/live-sessions'
import { WsContext } from '../App'
import { registerAction } from '../shortcuts'
import { ChatFooter, AssistantMessage, ToolGroup, groupToolMessages, ThinkingBlock, ToolCallBlock, PermissionMessage, SystemMessage, SubagentDock } from './chat'
import ChatSidebar from './ChatSidebar'

import ChatSettings, { loadChatConfig, type ChatConfig } from './chat/ChatSettings'
import type { ModelLike } from '../utils/modelUtils'
import { supportedThinkingLevels, modelLabel, modelFullId } from '../utils/modelUtils'
import StatChipRail from './chat/StatChipRail'
import SessionTree from './chat/SessionTree'
import MessageSearch from './chat/MessageSearch'
import { collapseOldTurns, CollapsedTurnRow } from './chat/TurnCollapse'
import StatusLine from './chat/StatusLine'
import SplitPane from './chat/SplitPane'
import MemoryFlash from './chat/MemoryFlash'
import ExtensionUiModal from '../components/ExtensionUiModal'
import ToolApprovalModal from '../components/ToolApprovalModal'
import WorkbenchPanel from '../features/workbench/WorkbenchPanel'
import BtwDrawer from '../features/btw/BtwDrawer'
import BackgroundCommandsDock from '../features/background-commands/BackgroundCommandsDock'
import { StatusBarSlot } from '../plugins'
import type { ChatMessage } from '../types'
import { toSpeechText } from '../features/voice/speechText'
import { loadTtsSettings, subscribeTtsSettings } from '../features/voice/ttsSettings'
import { appendVoiceTranscript, useVoiceInput } from '../features/voice/useVoiceInput'

/** Quick prompts in the right-edge rail: long, frequently typed instructions
 *  sent to the agent with one click. */
const QUICK_PROMPTS: { id: string; label: string; text: string }[] = [
  { id: 'handoff', label: '🤝 交接存档', text: '帮我把目前的进展更新到相关的任务文档里（按 session-handoff 流程写一份交接摘要），我接下来要 clear context，会用新的 session 接着工作。' },
  { id: 'wrap-up', label: '✅ 收尾自查 + 提交', text: '把这次会话的所有改动自 review 一遍：确认只包含本任务需要的文件、没有误伤无关改动，按 git 规范 commit（一次一个逻辑改动），然后告诉我提交了什么、还有什么没验证。' },
  { id: 'continue', label: '🔗 新 session 接续', text: '我要在这个目录接着上一个 session 工作：先读任务文档（目标、当前状态、下一步），告诉我你理解到的进展和待办，确认无误后继续。' },
  { id: 'acceptance', label: '🔍 验收前完整检查', text: '这个任务准备验收了：对照验收标准逐条过一遍，该跑的测试/检查都跑掉，没验证的明确列出来，不要凭感觉说完成。' },
  { id: 'report', label: '📝 日报/周报素材', text: '汇总我最近在这个项目做了什么：完成了什么、卡在哪、下一步计划，用能直接贴进汇报的格式。' },
]

/** One review round: what the comments point at and how to clear them after sending. */
interface ReviewRequest {
  kind: 'panel' | 'preview' | 'chat'
  label: string
  items: ReviewItem[]
  intro?: string
}

/**
 * Base for the virtual list's firstItemIndex. react-virtuoso requires the
 * value to stay >= 0, so instead of counting the prepended items from zero
 * we start high and decrease it on every older-page prepend (which keeps the
 * scroll position stable while messages are inserted at the top).
 */
const FIRST_ITEM_INDEX_BASE = 1_000_000

/** How many of the newest turns always render in full (older ones collapse). */
const COLLAPSE_KEEP_TURNS = 3

export default function ChatPage() {
  const dispatch = useAppDispatch()
  const navigate = useNavigate()
  const [searchParams, setSearchParams] = useSearchParams()
  const connected = useAppSelector(s => s.dashboard.connected)
  const slots = useAppSelector(s => s.dashboard.slots)
  const unreadSlots = useAppSelector(s => s.dashboard.unreadSlots)
  const refreshTrigger = useAppSelector(s => s.dashboard.refreshTrigger)
  const activeSlot = useAppSelector(s => s.chat.activeSlot)
  const messages = useAppSelector(s => s.chat.messages)
  const slotRunning = useAppSelector(s => s.chat.slotRunning)
  const slotStopping = useAppSelector(s => s.chat.slotStopping)
  const slotState = useAppSelector(s => s.chat.slotState)
  const slotSwitching = useAppSelector(s => s.chat.slotSwitching)
  const foregroundSpawnActive = useAppSelector(s => s.chat.foregroundSpawnActive)
  const tokenStats = useAppSelector(s => s.chat.tokenStats)
  const contextUsage = useAppSelector(s => s.chat.contextUsage)
  const extensionStatuses = useAppSelector(s => s.chat.extensionStatuses)
  const pendingApproval = useAppSelector(s => { const slot = s.dashboard.slots.find(sl => sl.key === s.chat.activeSlot); return slot?.pending_approval ?? false })
  const slotHasMore = useAppSelector(s => s.chat.slotHasMore)
  const slotOldestIndex = useAppSelector(s => s.chat.slotOldestIndex)
  const slotOlderCursor = useAppSelector(s => s.chat.slotOlderCursor)

  // Per-slot input state: store draft text per slot key
  const slotInputsRef = useRef<Map<string, string>>(new Map())
  const [input, setInputRaw] = useState('')
  const setInput = useCallback((v: string | ((prev: string) => string)) => {
    setInputRaw(prev => {
      const next = typeof v === 'function' ? v(prev) : v
      if (activeSlot) slotInputsRef.current.set(activeSlot, next)
      return next
    })
  }, [activeSlot])
  const [pendingImages, setPendingImages] = useState<PreparedImage[]>([])
  const [pendingFiles, setPendingFiles] = useState<{name: string; path: string}[]>([])
  const pendingInput = useAppSelector(s => s.chat.pendingInput)

  const [chatConfig, setChatConfig] = useState<ChatConfig>(loadChatConfig)
  // Keep chat config in sync with edits made on the Settings page (Chat tab).
  useEffect(() => {
    const reload = () => setChatConfig(loadChatConfig())
    window.addEventListener('mc-chat-config', reload)
    window.addEventListener('storage', reload)
    return () => { window.removeEventListener('mc-chat-config', reload); window.removeEventListener('storage', reload) }
  }, [])
  const [showTree, setShowTree] = useState(false)
  const [showFiles, setShowFiles] = useState(false)
  const [showRefs, setShowRefs] = useState(false)
  const [showTerminal, setShowTerminal] = useState(false)
  const [mobileSidebarOpen, setMobileSidebarOpen] = useState(false)
  const isNativeIOS = navigator.userAgent.includes('PiDash-iOS')
  const isNativeAndroid = navigator.userAgent.includes('PiDash-Android')
  const isNativeApp = isNativeIOS || isNativeAndroid
  const [showAttachMenu, setShowAttachMenu] = useState(false)
  const [isListeningVoice, setIsListeningVoice] = useState(false)
  const [voiceSettings, setVoiceSettings] = useState(loadTtsSettings)
  useEffect(() => subscribeTtsSettings(() => setVoiceSettings(loadTtsSettings())), [])
  const voiceInput = useVoiceInput({
    language: voiceSettings.sttLanguage,
    onTranscript: text => setInput(current => appendVoiceTranscript(current, text)),
  })
  // Native iOS uses the WebKit speech bridge; the web path streams audio to realtime ASR.
  const listeningVoice = isNativeIOS ? isListeningVoice : voiceInput.listening
  // Spike: conversational voice mode (STT → send → TTS → STT loop)
  const [voiceMode, setVoiceMode] = useState(false)
  const voiceModeRef = useRef(false)
  useEffect(() => { voiceModeRef.current = voiceMode }, [voiceMode])
  const sendRef = useRef<(text?: string) => void>(() => {})
  const voiceLongPressTimer = useRef<ReturnType<typeof setTimeout> | null>(null)
  const voiceLongPressFired = useRef(false)
  const voiceDebounceTimer = useRef<ReturnType<typeof setTimeout> | null>(null)
  const nativeVoiceBaseRef = useRef('')

  const handleVoiceInput = useCallback(() => {
    if (isNativeIOS) {
      nativeVoiceBaseRef.current = input
      ;(window as any).webkit?.messageHandlers?.piSpeech?.postMessage({})
      return
    }
    voiceInput.toggle()
  }, [input, isNativeIOS, voiceInput.toggle])

  const handleVoicePressStart = useCallback((_e: React.TouchEvent | React.PointerEvent) => {
    // No preventDefault — we need the click event to still fire for short taps
    voiceLongPressFired.current = false
    voiceLongPressTimer.current = setTimeout(() => {
      voiceLongPressFired.current = true
      voiceLongPressTimer.current = null
      if (!voiceModeRef.current) {
        setVoiceMode(true)
        handleVoiceInput()
      }
    }, 500)
  }, [handleVoiceInput])

  const handleVoicePressEnd = useCallback(() => {
    if (voiceLongPressTimer.current) {
      clearTimeout(voiceLongPressTimer.current)
      voiceLongPressTimer.current = null
    }
  }, [])

  const handleVoiceClick = useCallback((_e: React.MouseEvent | React.TouchEvent) => {
    if (voiceLongPressFired.current) { voiceLongPressFired.current = false; return }
    if (voiceModeRef.current) {
      setVoiceMode(false)
      ;(window as any).webkit?.messageHandlers?.piSpeechStop?.postMessage({})
      ;(window as any).webkit?.messageHandlers?.piSpeakStop?.postMessage({})
    } else {
      handleVoiceInput()
    }
  }, [handleVoiceInput])
  const [showOverflowMenu, setShowOverflowMenu] = useState(false)
  const [showQuickPrompts, setShowQuickPrompts] = useState(false)
  const [showQuickModelMenu, setShowQuickModelMenu] = useState(false)
  const [quickAction, setQuickAction] = useState<'compact' | 'clear' | 'model' | 'handoff' | undefined>()
  const [showSearch, setShowSearch] = useState(false)
  const [showWorkbench, setShowWorkbench] = useState(false)
  const [showBtw, setShowBtw] = useState(false)
  const [splitSlot, setSplitSlot] = useState<string | null>(null)
  const [showSplitPicker, setShowSplitPicker] = useState(false)


  
  const [availableModels, setAvailableModels] = useState<(ModelLike & { contextWindow?: number })[]>([])
  const [pendingModel, setPendingModel] = useState('')  // agent for next new slot
  const [pendingCwd, setPendingCwd] = useState('')
  const virtuosoRef = useRef<VirtuosoHandle>(null)
  const inputRef = useRef<HTMLTextAreaElement>(null)
  const mobileFileInputRef = useRef<HTMLInputElement>(null)

  // Migrate old pinned dirs to frequency store (one-time)
  useEffect(() => { migratePinnedDirs() }, [])

  const [prefillHint, setPrefillHint] = useState(false)
  const wantsNewSession = useRef(false)

  // Consume pendingInput from Redux (e.g. from "Optimize in Chat" on Tasks page)
  useEffect(() => {
    if (pendingInput) {
      setInput(pendingInput)
      dispatch(setPendingInput(null))
      if (searchParams.get('prefill')) setSearchParams({}, { replace: true })
      setPrefillHint(true)
      setTimeout(() => {
        if (inputRef.current) { inputRef.current.style.height = 'auto'; inputRef.current.style.height = Math.min(inputRef.current.scrollHeight, 320) + 'px'; inputRef.current.focus() }
      }, 100)
    }
  }, [pendingInput, dispatch, searchParams, setSearchParams])

  // Handle slot deep links from Jobs / notifications.
  useEffect(() => {
    const slotParam = searchParams.get('slot')
    if (slotParam && slotParam !== activeSlot) {
      dispatch(switchSlot(slotParam))
      setSearchParams({}, { replace: true })
    }
  }, [searchParams, setSearchParams, dispatch, activeSlot])

  // Handle newCwd query param (from command palette)
  useEffect(() => {
    const cwd = searchParams.get('newCwd')
    if (cwd) {
      setSearchParams({}, { replace: true })
      setPendingCwd(cwd)
      wantsNewSession.current = true
      dispatch(switchSlot(null))
    }
  }, [searchParams, setSearchParams, dispatch])

  // Re-send queued message after abort
  const resendQueued = useAppSelector(s => s.chat._resendQueued)
  useEffect(() => {
    if (resendQueued && activeSlot) {
      dispatch(clearResendQueued())
      fetch('/api/chat?ws=1', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ message: resendQueued, slot: activeSlot }),
      }).catch(() => {})
    }
  }, [resendQueued, activeSlot, dispatch])
  // Restore per-slot input on tab switch
  const prevActiveSlotInput = useRef<string | null>(null)
  useEffect(() => {
    if (activeSlot && activeSlot !== prevActiveSlotInput.current) {
      prevActiveSlotInput.current = activeSlot
      const saved = slotInputsRef.current.get(activeSlot) ?? ''
      setInputRaw(saved)
      if (inputRef.current) {
        inputRef.current.style.height = 'auto'
        if (saved) inputRef.current.style.height = Math.min(inputRef.current.scrollHeight, 140) + 'px'
      }
      // Restore per-slot panel state
      panel.switchToSlot(activeSlot)
      // Focus input on session switch (desktop only — avoid keyboard pop on mobile)
      if (window.innerWidth >= 768) {
        setTimeout(() => inputRef.current?.focus(), 100)
      }
    }
  }, [activeSlot])
  useEffect(() => { if (inputRef.current && input) { inputRef.current.style.height = 'auto'; inputRef.current.style.height = Math.min(inputRef.current.scrollHeight, 140) + 'px' } }, []) // eslint-disable-line react-hooks/exhaustive-deps -- mount-only auto-size
  const [availableWorkspaces, setAvailableWorkspaces] = useState<{name: string; path: string; is_default: boolean}[]>([])

  // Load installed agents (refresh on AIM changes)
  useEffect(() => { api.models().then(d => setAvailableModels(d.models || [])).catch(() => {}) }, [])
  // Load default agent
  // Load available workspaces
  useEffect(() => { api.workspaces().then(d => setAvailableWorkspaces(d.workspaces || [])).catch(() => {}) }, [refreshTrigger])

  // Prevent Chrome from navigating to dropped files.
  // Must be on document to catch drops anywhere on the page.
  useEffect(() => {
    const preventNav = (e: DragEvent) => {
      if (e.dataTransfer?.types?.includes('Files')) {
        e.preventDefault()
        e.dataTransfer.dropEffect = 'copy'
      }
    }
    document.addEventListener('dragover', preventNav)
    document.addEventListener('drop', preventNav)
    return () => {
      document.removeEventListener('dragover', preventNav)
      document.removeEventListener('drop', preventNav)
    }
  }, [])

  const [dragOver, setDragOver] = useState(false)
  const [slashMenuOpen, setSlashMenuOpen] = useState(true)
  const [cursorPos, setCursorPos] = useState(0)
  const [pathMenuOpen, setPathMenuOpen] = useState(false)
  const [uploading, setUploading] = useState(false)
  const isMac = useAppSelector(s => s.dashboard.status?.platform) === 'darwin'

  const panel = usePanelState()
  /** Closing the panel guards unsaved edits with an in-page armed confirm:
   *  window.confirm returns a silent `false` when dialogs are suppressed. */
  const panelCloseConfirm = useArmedConfirm()
  const requestPanelClose = useCallback(() => {
    if (panel.dirty && !panelCloseConfirm.confirm()) return
    panel.closePanel()
  }, [panel.dirty, panel.closePanel, panelCloseConfirm.confirm])
  /** 「Clear」abandons the running turn, so while a turn is running the press is
   *  armed in-page (first press) and only executes on the second. Idle Clear
   *  stays one tap, and the final behaviour (`/clear` → new empty session with
   *  the old conversation kept in the file) is unchanged. */
  const clearConfirm = useArmedConfirm()
  // Running + armed = the button shows the confirming label.
  const clearArmed = slotRunning && clearConfirm.armed
  // A turn that ended or a slot switch invalidates a pending arming.
  useEffect(() => { clearConfirm.disarm() }, [slotRunning, activeSlot, clearConfirm.disarm])
  const [documentPreview, setDocumentPreview] = useState<{ filePath: string; content: string; loading: boolean; error: string | null } | null>(null)
  // Comments on the full-screen preview live in the same sidecar as the side panel.
  const previewComments = useDocumentComments(documentPreview?.filePath ?? null)
  // Review comments are queued here and only sent after the user confirms in the dialog.
  const [reviewDraft, setReviewDraft] = useState<ReviewRequest | null>(null)
  // Quoted sentences picked in the transcript (A) and comments collected on them (B).
  const quoteSelection = useChatQuoteSelection()
  const [quotes, setQuotes] = useState<QuotedText[]>([])
  const [commentTarget, setCommentTarget] = useState<SelectionTarget | null>(null)
  const [chatComments, setChatComments] = useState<ReviewItem[]>([])
  const { subscribeFileChange, wsRef } = useContext(WsContext)

  // Register file change callback (mirrors LogsPage subscribeLogs pattern)
  useEffect(() => {
    subscribeFileChange((data) => {
      if (!data || data.deleted) return
      if (data.path !== panel.filePath) return
      if (data.oversized) {
        void fetch('/api/file-read?path=' + encodeURIComponent(data.path))
          .then(async res => {
            if (!res.ok) return null
            return res.text()
          })
          .then(content => {
            if (content === null) return
            if (panel.dirty) panel.setConflictContent(content)
            else panel.setContent(content)
          })
          .catch(() => {})
        return
      }
      if (!panel.dirty) {
        panel.setContent(data.content ?? '')
        // Refresh version list on live update
        fetch('/api/file-versions?path=' + encodeURIComponent(panel.filePath))
          .then(r => r.ok ? r.json() : null)
          .then(d => { if (d?.versions) panel.setVersions(d.versions) })
          .catch(() => {})
      } else {
        panel.setConflictContent(data.content ?? '')
      }
    })
    return () => subscribeFileChange(null)
  }, [subscribeFileChange, panel.filePath, panel.dirty, panel.isOpen]) // eslint-disable-line react-hooks/exhaustive-deps

  // Watch/unwatch on panel open/close
  useEffect(() => {
    if (panel.isOpen && panel.filePath && wsRef.current?.readyState === WebSocket.OPEN) {
      wsRef.current.send(JSON.stringify({ type: 'watch_file', path: panel.filePath }))
      const ws = wsRef.current
      return () => {
        if (ws?.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: 'unwatch_file', path: panel.filePath }))
        }
      }
    }
  }, [panel.isOpen, panel.filePath, wsRef])

  // Resolve workspace-relative paths (e.g. `docs/design/1-pager.md`) against
  // the active slot's cwd before issuing fetches — the backend would otherwise
  // resolve them against process.cwd() of the dashboard install dir and 404.
  const slotCwdRef = useRef<string | null>(null)
  useEffect(() => {
    slotCwdRef.current = slots.find(s => s.key === activeSlot)?.cwd ?? null
  }, [slots, activeSlot])

  const handleFileOpen = useCallback(async (rawPath: string) => {
    const filePath = resolvePath(rawPath, slotCwdRef.current)
    try {
      const ft = detectFileType(filePath)
      let text = ''
      if (ft === 'text' || ft === 'html') {
        const res = await fetch('/api/file-read?path=' + encodeURIComponent(filePath))
        text = res.ok ? await res.text() : `_Error: ${res.status}${res.status === 404 ? ` — file not found:\n\`${filePath}\`` : ''}_`
      }
      panel.openPanel(filePath, text)
      // Fetch versions on open
      fetch('/api/file-versions?path=' + encodeURIComponent(filePath))
        .then(r => r.ok ? r.json() : null)
        .then(d => { if (d?.versions) panel.setVersions(d.versions) })
        .catch(() => {})
      // Fetch comments on open
      void loadFileComments(filePath).then(loaded => panel.setComments(loaded))
    } catch { panel.openPanel(filePath, '_Error reading file_') }
  }, [panel.openPanel]) // eslint-disable-line react-hooks/exhaustive-deps -- panel.openPanel is stable

  const handleDocumentLink = useCallback(async (rawPath: string) => {
    const filePath = resolvePath(rawPath, slotCwdRef.current)
    // Keep binary artifacts on the existing full document panel path; HTML
    // goes to the preview modal, which renders the page (JS/images/videos).
    const fileType = detectFileType(filePath)
    if (fileType !== 'text' && fileType !== 'html') {
      setDocumentPreview(null)
      void handleFileOpen(rawPath)
      return
    }

    setDocumentPreview({ filePath, content: '', loading: true, error: null })
    try {
      const res = await fetch('/api/file-read?path=' + encodeURIComponent(filePath))
      if (!res.ok) throw new Error(res.status === 413 ? '文件过大，不在页面中预览，请点右上角「下载」' : `Unable to read file (${res.status})`)
      const content = await res.text()
      setDocumentPreview(current => current?.filePath === filePath
        ? { filePath, content, loading: false, error: null }
        : current)
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Unable to read file'
      setDocumentPreview(current => current?.filePath === filePath
        ? { filePath, content: '', loading: false, error: message }
        : current)
    }
  }, [handleFileOpen])

  const handleContentChange = useCallback((c: string) => { panel.setContent(c); panel.setDirty(true) }, [panel.setContent, panel.setDirty])

  const handleFileSave = useCallback(async (filePath: string, content: string) => {
    const res = await fetch('/api/file-write', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ path: filePath, content }),
    })
    if (!res.ok) throw new Error(`Save failed: ${res.status}`)
    panel.setDirty(false)
    // Refresh version list after save
    fetch('/api/file-versions?path=' + encodeURIComponent(filePath))
      .then(r => r.ok ? r.json() : null)
      .then(d => { if (d?.versions) panel.setVersions(d.versions) })
      .catch(() => {})
  }, [panel.setDirty]) // eslint-disable-line react-hooks/exhaustive-deps

  const saveComments = useCallback((comments: Comment[]) => {
    if (!panel.filePath) return
    panel.setComments(comments)
    void saveFileComments(panel.filePath, comments).catch(error => console.warn('[file-comments] save failed', error))
  }, [panel.filePath, panel.setComments])

  const handleAddComment = useCallback((startLine: number, endLine: number, content: string, quote?: string) => {
    const comment: Comment = {
      id: crypto.randomUUID(),
      startLine, endLine, content,
      ...(quote ? { quote } : {}),
      version: panel.versions.length > 0 ? panel.versions[panel.versions.length - 1].version : 1,
      createdAt: new Date().toISOString(),
    }
    saveComments([...panel.comments, comment])
  }, [panel.versions, panel.comments, saveComments])

  const handleEditComment = useCallback((id: string, content: string) => {
    saveComments(panel.comments.map(c => c.id === id ? { ...c, content } : c))
  }, [panel.comments, saveComments])

  const handleDeleteComment = useCallback((id: string) => {
    saveComments(panel.comments.filter(c => c.id !== id))
  }, [panel.comments, saveComments])

  const pickFiles = useCallback(async () => {
    setUploading(true)
    try {
      const { paths } = await api.pickFiles()
      if (paths?.length) {
        setInput(prev => (prev ? prev + '\n' : '') + paths.join('\n'))
        inputRef.current?.focus()
      }
    } catch { /* user cancelled */ }
    setUploading(false)
  }, [])

  const takeScreenshot = useCallback(async () => {
    setUploading(true)
    try {
      const { path } = await api.screenshot()
      if (path) {
        setInput(prev => (prev ? prev + '\n' : '') + path)
        inputRef.current?.focus()
      }
    } catch { /* user cancelled */ }
    setUploading(false)
  }, [])

  // Images go inline as pendingImages; everything else is uploaded to the backend
  // and sent as a file path. Shared by drag-drop, paste and the attach picker.
  const [imageError, setImageError] = useState<string>()
  const [resizingImages, setResizingImages] = useState(false)

  /** Images ride inline as base64, so oversized pastes are downscaled before attach. */
  const addImageFiles = useCallback((files: File[]) => {
    if (!files.length) return
    const budget = imageBudgetForCount(files.length)
    setResizingImages(true)
    void Promise.all(files.map(file => prepareImageForAttach(file, budget)))
      .then(prepared => {
        setImageError(undefined)
        setPendingImages(prev => [...prev, ...prepared].slice(0, LIVE_SESSION_MAX_IMAGES))
      })
      .catch(error => setImageError(error instanceof Error ? error.message : '图片读取失败'))
      .finally(() => setResizingImages(false))
  }, [])

  /** Native pickers hand us base64 straight from the shell — same downscale path as a paste. */
  const attachPickedImage = useCallback((data: string, mimeType: string) => {
    const budget = imageBudgetForCount(1)
    setResizingImages(true)
    void prepareImageForAttach(base64ToFile(data, mimeType), budget)
      .then(prepared => {
        setImageError(undefined)
        setPendingImages(prev => [...prev, prepared].slice(0, LIVE_SESSION_MAX_IMAGES))
      })
      .catch(error => setImageError(error instanceof Error ? error.message : '图片读取失败'))
      .finally(() => setResizingImages(false))
  }, [])

  /** Put back the text the browser would have pasted when no file resolved. */
  const insertPastedText = useCallback((text: string, start: number, end: number) => {
    if (!text) return
    setInput(prev => prev.slice(0, start) + text + prev.slice(end))
    const pos = start + text.length
    setCursorPos(pos)
    setTimeout(() => {
      if (inputRef.current) inputRef.current.selectionStart = inputRef.current.selectionEnd = pos
    }, 0)
  }, [setInput])

  /**
   * Resolve a pasted path reference to a file on the dashboard host; the heavy
   * lifting (workspace cwd, ambiguity rules) lives in utils/attachmentIntake.
   */
  const resolvePastedFileRef = useCallback((candidate: string) => {
    const cwd = slots.find(s => s.key === activeSlot)?.cwd
    return resolveFileRef(candidate, cwd)
  }, [slots, activeSlot])

  const uploadDocumentFiles = useCallback(async (files: File[]) => {
    if (!files.length) return
    setUploading(true)
    try {
      const attached = await uploadAttachedFiles(files)
      setPendingFiles(prev => attached.reduce(withAttachedFile, prev))
    } catch {
      dispatch(appendMessage({ role: 'error', content: 'File upload failed — try again, or drop the file into the input.', cls: '' }))
    } finally {
      setUploading(false)
    }
  }, [dispatch])

  const handleDrop = useCallback(async (e: React.DragEvent) => {
    e.preventDefault(); e.stopPropagation(); setDragOver(false)
    const dropped = Array.from(e.dataTransfer.files)
    if (!dropped.length) return

    // Images → inline pendingImages pipeline; documents → upload for a file path
    const { images, documents } = splitFilesByKind(dropped)
    addImageFiles(images)
    await uploadDocumentFiles(documents)
    inputRef.current?.focus()
  }, [addImageFiles, uploadDocumentFiles])

  const scrollBottom = useCallback(() => {
    virtuosoRef.current?.scrollToIndex({ index: 'LAST', behavior: 'auto', align: 'end' })
  }, [])

  // Sticky-bottom scroll state
  const [isAtBottom, setIsAtBottom] = useState(true)
  const isAtBottomRef = useRef(true)
  const [newMessageCount, setNewMessageCount] = useState(0)
  const handleAtBottom = useCallback((atBottom: boolean) => {
    setIsAtBottom(atBottom)
    isAtBottomRef.current = atBottom
    if (atBottom) setNewMessageCount(0)
  }, [])

  // followOutput: only auto-scroll when pinned to bottom
  const followOutput = useCallback((isAtBottom: boolean) => {
    return isAtBottom ? 'smooth' : false
  }, [])

  useEffect(() => {
    dispatch(fetchHistory(false))
    // Signal native shell that React is mounted and ready to receive bridge events
    const wk = (window as any).webkit?.messageHandlers
    if (wk?.piReady) wk.piReady.postMessage({})
  }, [dispatch])
  // Persist active slot to localStorage for refresh recovery
  useEffect(() => { if (activeSlot) { localStorage.setItem('mc-active-slot', activeSlot); wantsNewSession.current = false } }, [activeSlot])
  // Re-fetch slot messages on mount (handles nav away + back).
  // Skip if a deep-link slot param is present — the deep-link effect will handle the switch.
  useEffect(() => { if (activeSlot && !searchParams.get('slot')) dispatch(switchSlot(activeSlot)) }, []) // eslint-disable-line react-hooks/exhaustive-deps
  // Auto-select slot after refresh — restore from localStorage or pick first
  useEffect(() => {
    if (activeSlot || slots.length === 0 || wantsNewSession.current) return
    const saved = localStorage.getItem('mc-active-slot')
    const target = saved && slots.find(s => s.key === saved) ? saved : slots[0].key
    dispatch(switchSlot(target))
  }, [activeSlot, slots, dispatch])

  // Scroll to bottom on tab switch or new messages
  const prevSlotRef = useRef<string | null>(null)
  useEffect(() => {
    if (activeSlot !== prevSlotRef.current) {
      prevSlotRef.current = activeSlot
      setIsAtBottom(true)
      isAtBottomRef.current = true
      setNewMessageCount(0)
    }
  }, [activeSlot, messages.length, scrollBottom])

  // Auto-scroll during streaming — only when pinned to bottom
  const lastMsg = messages[messages.length - 1]
  const isStreaming = lastMsg?.role === 'streaming'

  // Count new assistant messages when scrolled away from bottom
  const prevMsgCountRef = useRef(messages.length)
  useEffect(() => {
    const prev = prevMsgCountRef.current
    prevMsgCountRef.current = messages.length
    if (messages.length <= prev) return // slot switch or clear
    if (isAtBottomRef.current) return   // user is watching, no badge needed
    // Check if any of the newly arrived messages are from the assistant
    const newMsgs = messages.slice(prev)
    const hasAssistant = newMsgs.some(m => m.role === 'assistant' || m.role === 'streaming')
    if (hasAssistant) setNewMessageCount(c => c + 1)
  }, [messages])
  const referencedFiles = useReferencedFiles(messages)

  const planTaskId = useMemo(() => {
    for (const m of messages) {
      const match = m.content?.match(/<!-- plan_task_id:(\S+) -->/)
      if (match) return match[1]
    }
    return ''
  }, [messages])
  useEffect(() => {
    if (isStreaming && isAtBottomRef.current) scrollBottom()
  }, [isStreaming, lastMsg?.content, scrollBottom])

  // Scroll to show Footer when agent starts running (loading indicator appears)
  const prevRunningRef = useRef(false)
  useEffect(() => {
    if (slotRunning && !prevRunningRef.current && isAtBottomRef.current) {
      setTimeout(() => scrollBottom(), 50)
    }
    prevRunningRef.current = slotRunning
  }, [slotRunning, scrollBottom])

  // Sync slotRunning from WS slot updates.
  useEffect(() => {
    if (!activeSlot) return
    const s = slots.find(s => s.key === activeSlot)
    if (!s) return
    dispatch(setSlotRunning(s.running))
    dispatch(setSlotStopping(s.stopping ?? false))
  }, [slots, activeSlot, dispatch])

  // ── Spike: Live Activities ────────────────────────────────────────────────
  // Track previous slot state to detect transitions (running start/stop, approval changes).
  const prevSlotsRef = useRef<typeof slots>([])
  useEffect(() => {
    const wk = (window as any).webkit?.messageHandlers
    if (!wk || !isNativeIOS) { prevSlotsRef.current = slots; return }
    const prev = prevSlotsRef.current
    prevSlotsRef.current = slots
    for (const slot of slots) {
      const prevSlot = prev.find(s => s.key === slot.key)
      const wasRunning = prevSlot?.running ?? false
      const isRunning  = slot.running ?? false
      const hadApproval = prevSlot?.pending_approval ?? false
      const hasApproval = slot.pending_approval ?? false
      if (!wasRunning && isRunning) {
        wk.piLiveActivity?.postMessage({
          slotKey: slot.key, slotTitle: slot.title ?? 'Chat',
          currentTool: null, toolInput: null,
          pendingApproval: hasApproval, tokenCount: 0,
        })
      } else if (wasRunning && !isRunning) {
        wk.piLiveActivityEnd?.postMessage({ slotKey: slot.key })
      } else if (isRunning && hadApproval !== hasApproval) {
        wk.piLiveActivityUpdate?.postMessage({
          slotKey: slot.key, slotTitle: slot.title ?? 'Chat',
          currentTool: null, toolInput: null,
          pendingApproval: hasApproval, tokenCount: contextUsage?.tokens ?? 0,
        })
      }
    }
    // End activities for slots that disappeared
    for (const p of prev) {
      if (!slots.find(s => s.key === p.key)) {
        wk.piLiveActivityEnd?.postMessage({ slotKey: p.key })
      }
    }
  }, [slots, isNativeIOS, contextUsage])

  // Update Live Activity with current tool when messages change (active slot only).
  useEffect(() => {
    const wk = (window as any).webkit?.messageHandlers
    if (!wk?.piLiveActivityUpdate || !isNativeIOS || !activeSlot || !slotRunning) return
    const lastTool = [...messages].reverse().find(m => m.role === 'tool')
    if (!lastTool) return
    const meta = lastTool.meta as { toolName?: string; args?: string } | undefined
    if (!meta?.toolName) return
    const rawArgs = meta.args ?? ''
    let toolInput: string | undefined
    try {
      const parsed = JSON.parse(rawArgs)
      // Extract the most meaningful single-line value from the args object
      const val = parsed.command ?? parsed.path ?? parsed.query ?? parsed.url ??
                  parsed.pattern ?? parsed.text ?? parsed.name ??
                  Object.values(parsed).find((v): v is string => typeof v === 'string')
      if (typeof val === 'string') toolInput = val.split('\n')[0].slice(0, 55) || undefined
    } catch {
      toolInput = rawArgs.split('\n')[0].slice(0, 55) || undefined
    }
    const slot = slots.find(s => s.key === activeSlot)
    wk.piLiveActivityUpdate.postMessage({
      slotKey: activeSlot, slotTitle: slot?.title ?? 'Chat',
      currentTool: meta.toolName, toolInput,
      pendingApproval: slot?.pending_approval ?? false,
      tokenCount: contextUsage?.tokens ?? 0,
    })
  }, [messages, activeSlot, slotRunning, isNativeIOS, slots, contextUsage])

  // ── Spike: Voice mode (TTS → STT loop) ───────────────────────────────────
  // When streaming ends and voice mode is on, speak the last assistant message.
  // TTS: speak the last assistant message when a complete agent turn finishes.
  // Use slotRunning (not isStreaming) — single clean true→false per turn, even with tool calls.
  const prevRunningForTTSRef = useRef(false)
  useEffect(() => {
    const wasRunning = prevRunningForTTSRef.current
    prevRunningForTTSRef.current = slotRunning
    if (!wasRunning || slotRunning || !voiceMode || !isNativeIOS) return
    const lastAssistant = [...messages].reverse().find(m => m.role === 'assistant')
    if (!lastAssistant?.content) return
    const spoken = toSpeechText(lastAssistant.content)
    if (spoken.trim()) {
      ;(window as any).webkit?.messageHandlers?.piSpeak?.postMessage({ text: spoken })
    }
  }, [slotRunning, voiceMode, isNativeIOS, messages])

  const handlePaste = useCallback((e: React.ClipboardEvent) => {
    // Files copied from the OS file manager (markdown, json, pdf, …) arrive as
    // `kind: 'file'` items, so route them through the same pipelines as
    // drag-drop — pasting a file attaches it instead of dropping raw text.
    const pasted = clipboardFiles(e.clipboardData)
    if (pasted.length) {
      e.preventDefault()
      const { images, documents } = splitFilesByKind(pasted)
      addImageFiles(images)
      void uploadDocumentFiles(documents)
      return
    }

    // Some platforms (macOS browsers most notably) put a copied file on the
    // clipboard as text only — a `file://` URL or the bare file name. Resolve
    // that against the workspace and attach it; otherwise paste the text as-is.
    const pastedText = e.clipboardData?.getData('text/plain') ?? ''
    const candidate = pastedFileRef({ uriList: e.clipboardData?.getData('text/uri-list'), text: pastedText })
    if (!candidate) return

    const start = inputRef.current?.selectionStart ?? cursorPos
    const end = inputRef.current?.selectionEnd ?? start
    e.preventDefault()
    void resolvePastedFileRef(candidate).then(resolved => {
      if (resolved) {
        setPendingFiles(prev => withAttachedFile(prev, resolved))
      } else {
        // The clipboard carried only text — the browser never handed us the bytes,
        // so a file that only exists on the user's own machine cannot be attached.
        insertPastedText(pastedText.trim() ? pastedText : candidate, start, end)
        const name = candidate.split('/').pop() || candidate
        dispatch(appendMessage({
          role: 'error',
          content: `没能把「${name}」当作附件：剪贴板里只有一个文件名，Pi 所在主机上找不到它。粘路径文字不受影响；想把文件当附件请拖进输入框，或用 📎 选择文件。`,
          cls: '',
        }))
      }
    })
  }, [addImageFiles, uploadDocumentFiles, resolvePastedFileRef, insertPastedText, cursorPos, dispatch])

  const removeImage = useCallback((idx: number) => {
    setPendingImages(prev => prev.filter((_, i) => i !== idx))
  }, [])

  const handleMobileFileInput = useCallback((e: React.ChangeEvent<HTMLInputElement>) => {
    const picked = Array.from(e.target.files ?? [])
    e.target.value = ''
    const { images, documents } = splitFilesByKind(picked)
    addImageFiles(images)
    void uploadDocumentFiles(documents)
  }, [addImageFiles, uploadDocumentFiles])

  // Receive events from native iOS bridge
  useEffect(() => {
    const handler = (e: Event) => {
      const detail = (e as CustomEvent).detail
      if (detail?.type === 'media-picked') {
        attachPickedImage(detail.data as string, detail.mimeType as string)
      } else if (detail?.type === 'file-picked') {
        // File picked via native document picker — add as pending file via server upload
        const mimeType = detail.mimeType as string
        const isImage = mimeType.startsWith('image/')
        if (isImage) {
          attachPickedImage(detail.data as string, mimeType)
        } else {
          // For non-image files, add as pending file path placeholder
          setPendingFiles(prev => [...prev, { name: detail.name as string, path: detail.name as string }])
        }
      } else if (detail?.type === 'speech-start') {
        setIsListeningVoice(true)
      } else if (detail?.type === 'speech-result') {
        const text = typeof detail.text === 'string' ? detail.text : ''
        const fullText = appendVoiceTranscript(nativeVoiceBaseRef.current, text)
        setInput(fullText)
        if (detail.final) {
          nativeVoiceBaseRef.current = fullText
          // Recognizer delivered a clean final result
          if (voiceDebounceTimer.current) { clearTimeout(voiceDebounceTimer.current); voiceDebounceTimer.current = null }
          setIsListeningVoice(false)
          if (voiceModeRef.current && text.trim()) {
            setTimeout(() => { nativeVoiceBaseRef.current = ''; sendRef.current(text) }, 100)
          }
        } else if (voiceModeRef.current && text.trim()) {
          // Partial result — debounce: if recognizer never fires final, submit after 2s of silence
          if (voiceDebounceTimer.current) clearTimeout(voiceDebounceTimer.current)
          voiceDebounceTimer.current = setTimeout(() => {
            voiceDebounceTimer.current = null
            ;(window as any).webkit?.messageHandlers?.piSpeechStop?.postMessage({})
            setIsListeningVoice(false)
            sendRef.current(text)
          }, 2000)
        }
      } else if (detail?.type === 'speech-stop') {
        if (voiceDebounceTimer.current) { clearTimeout(voiceDebounceTimer.current); voiceDebounceTimer.current = null }
        setIsListeningVoice(false)
      } else if (detail?.type === 'speak-done') {
        // Voice mode loop: TTS finished → restart STT automatically
        if (voiceModeRef.current) {
          nativeVoiceBaseRef.current = ''
          ;(window as any).webkit?.messageHandlers?.piSpeech?.postMessage({})
        }
      } else if (detail?.type === 'open-sidebar') {
        setMobileSidebarOpen(true)
      } else if (detail?.type === 'navigate-slot') {
        const key = detail.slotKey as string
        if (key) dispatch(switchSlot(key))
      } else if (detail?.type === 'stop-slot') {
        const key = detail.slotKey as string
        if (key) api.stopChatSlot(key)
      } else if (detail?.type === 'approve-slot') {
        const key = detail.slotKey as string
        if (key) api.approveChatSlot(key, 'approve')
      } else if (detail?.type === 'reject-slot') {
        const key = detail.slotKey as string
        if (key) api.approveChatSlot(key, 'reject')
      }
    }
    window.addEventListener('pi-native', handler)
    return () => window.removeEventListener('pi-native', handler)
  }, [dispatch])

  const removeFile = useCallback((idx: number) => {
    setPendingFiles(prev => prev.filter((_, i) => i !== idx))
  }, [])

  const handleMentionPick = useCallback((entry: { name: string; path: string }, token: { start: number; end: number }) => {
    setInput(prev => prev.slice(0, token.start) + prev.slice(token.end))
    setPendingFiles(prev => prev.some(f => f.path === entry.path) ? prev : [...prev, { name: entry.name, path: entry.path }])
    const pos = token.start
    setTimeout(() => {
      if (inputRef.current) {
        inputRef.current.focus()
        inputRef.current.selectionStart = inputRef.current.selectionEnd = pos
        setCursorPos(pos)
      }
    }, 0)
  }, [setInput])

  const send = useCallback(async (optionText?: string, quotePrefix?: string) => {
    const filePaths = pendingFiles.map(f => f.path)
    const filePrefix = filePaths.length ? filePaths.join('\n') + '\n\n' : ''
    const quoted = quotePrefix ? quotePrefix + '\n\n' : ''
    const txt = (filePrefix + quoted + (optionText || input)).trim()
    const images = pendingImages.map(img => ({ type: 'image' as const, data: img.data, mimeType: img.mimeType }))
    if (!txt && images.length === 0) return
    if (voiceDebounceTimer.current) { clearTimeout(voiceDebounceTimer.current); voiceDebounceTimer.current = null }
    if (isNativeIOS) {
      ;(window as any).webkit?.messageHandlers?.piSpeechStop?.postMessage({})
      setIsListeningVoice(false)
    } else {
      voiceInput.stop()
    }
    const isSlashCmd = txt.startsWith('/')
    // Handle /new and /clear client-side — they create a new session, not send to pi
    if (txt === '/new' || txt === '/clear') {
      if (!optionText) setInput('')
      wantsNewSession.current = true
      dispatch(switchSlot(null))
      return
    }
    // /resume is dashboard-side: a headless pi session has no interactive session
    // picker, so open the history-search palette instead of prompting the model.
    if (txt.trim() === '/resume') {
      if (!optionText) setInput('')
      window.dispatchEvent(new CustomEvent('pi-dashboard:open-session-search'))
      return
    }
    setPrefillHint(false)
    let slot = activeSlot
    if (!slot) {
      wantsNewSession.current = false
      const result = await dispatch(createSlot({ model: pendingModel || undefined, cwd: pendingCwd || undefined })).unwrap()
      if (pendingCwd) recordDirUsage(pendingCwd)
      slot = result.key
    }
    const localCommand = txt.split(/\s+/, 1)[0]
    if (localCommand === '/subagent-workbench' || localCommand === '/btw') {
      if (!optionText) setInput('')
      if (localCommand === '/subagent-workbench') setShowWorkbench(true)
      else setShowBtw(true)
      return
    }
    if (!optionText) setInput('')
    setPendingImages([])
    setPendingFiles([])
    if (inputRef.current) inputRef.current.style.height = 'auto'
    if (!isSlashCmd) {
      // Show user message with image previews (skip for slash commands)
      const imageMarkdown = pendingImages.map(img => `![image](${img.preview})`).join('\n')
      const displayContent = imageMarkdown ? (txt ? `${imageMarkdown}\n\n${txt}` : imageMarkdown) : txt
      const isQueued = slotRunning
      ;(window as any).webkit?.messageHandlers?.piHaptic?.postMessage({ style: 'light' })
      dispatch(appendMessage({ role: isQueued ? 'queued' : 'user', content: displayContent, cls: '', ts: new Date().toISOString() }))
      setIsAtBottom(true)
      isAtBottomRef.current = true
      scrollBottom()
      dispatch(setSlotRunning(true))
    }
    const controller = new AbortController()
    const timeout = setTimeout(() => controller.abort(), 10_000)
    try {
      const r = await fetch('/api/chat?ws=1', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ message: txt || 'What is in this image?', slot, images: images.length > 0 ? images : undefined }),
        signal: controller.signal,
      })
      clearTimeout(timeout)
      const body = await r.json().catch(() => ({}))
      if (body.ok) dispatch(promoteQueued())
      // If queued, the WS will handle the rest
      if (!body.queued && !body.ok) {
        dispatch(setSlotRunning(false))
        dispatch(appendMessage({ role: 'error', content: body.error || 'Send failed', cls: '' }))
      }
      // Chunks arrive via WS chat_chunk events, done via chat_done
    } catch (e: unknown) {
      clearTimeout(timeout)
      if (e instanceof DOMException && e.name === 'AbortError') {
        // Timeout — session is likely still starting.  Don't show error;
        // the message was received by the server and will be processed
        // once the pi session is ready.  WS will deliver the response.
      } else {
        dispatch(setSlotRunning(false))
        dispatch(appendMessage({ role: 'error', content: 'Connection error', cls: '' }))
      }
    }
    inputRef.current?.focus()
  }, [input, pendingImages, pendingFiles, pendingModel, pendingCwd, activeSlot, slotRunning, dispatch, scrollBottom, isNativeIOS, voiceInput.stop])

  // Keep sendRef current so the pi-native event handler always calls the latest send
  useEffect(() => { sendRef.current = send }, [send])

  const runQuickCommand = useCallback(async (kind: 'compact' | 'clear', command: string): Promise<void> => {
    if (quickAction) return
    // Compact can't run mid-generation; clear may — it abandons the current turn.
    // That is exactly why a running clear is armed: one stray tap mid-turn must not
    // throw the turn away. The arm lives in-page (no `window.confirm`, which
    // browsers answer with a silent `false`), so the button always reacts.
    if (kind === 'compact' && slotRunning) return
    if (kind === 'clear' && slotRunning && !clearConfirm.confirm()) return
    setQuickAction(kind)
    try { await send(command) } finally { setQuickAction(undefined) }
  }, [quickAction, send, slotRunning, clearConfirm.confirm])

  /** One-tap quick prompt from the right rail (handoff, wrap-up, …). */
  const sendQuickPrompt = useCallback(async (text: string): Promise<void> => {
    if (quickAction || !activeSlot || slotRunning) return
    setQuickAction('handoff')
    try { await send(text) } finally { setQuickAction(undefined) }
  }, [quickAction, activeSlot, slotRunning, send])

  const selectQuickModel = useCallback(async (model: ModelLike & { contextWindow?: number }): Promise<void> => {
    const id = modelFullId(model)
    setShowQuickModelMenu(false)
    setQuickAction('model')
    try {
      if (activeSlot) await api.setSlotModel(activeSlot, model.provider, model.id)
      else setPendingModel(id)
    } finally { setQuickAction(undefined) }
  }, [activeSlot])

  const approve = useCallback(async (action: string) => {
    ;(window as any).webkit?.messageHandlers?.piHaptic?.postMessage({ style: 'medium' })
    if (activeSlot) await api.approveChatSlot(activeSlot, action)
  }, [activeSlot])

  const handleReviewComments = useCallback(() => {
    if (!panel.filePath || panel.comments.length === 0) return
    const currentVersion = panel.selectedVersion ?? (panel.versions.length > 0 ? panel.versions[panel.versions.length - 1]?.version ?? 1 : 1)
    const pending = panel.comments.filter(c => c.version === currentVersion)
    if (pending.length === 0) return
    setReviewDraft({ kind: 'panel', label: panel.filePath, items: commentReviewItems(pending) })
  }, [panel.filePath, panel.comments, panel.selectedVersion, panel.versions])

  const handlePreviewReview = useCallback(() => {
    const filePath = documentPreview?.filePath
    if (!filePath || previewComments.comments.length === 0) return
    setReviewDraft({ kind: 'preview', label: filePath, items: commentReviewItems(previewComments.comments) })
  }, [documentPreview?.filePath, previewComments.comments])

  const handleReviewSend = useCallback((message: string, sentIds: string[]) => {
    if (!reviewDraft) return
    void send(message)
    // Only the comments that were actually sent leave the dashboard.
    if (reviewDraft.kind === 'panel') saveComments(panel.comments.filter(c => !sentIds.includes(c.id)))
    else if (reviewDraft.kind === 'preview') previewComments.removeComments(sentIds)
    else setChatComments(previous => previous.filter(item => !sentIds.includes(item.id)))
    setReviewDraft(null)
  }, [reviewDraft, send, saveComments, panel.comments, previewComments])

  /** A: quotes ride along with the next typed message. */
  const addQuote = useCallback((target: SelectionTarget) => {
    setQuotes(previous => previous.some(quote => quote.text === target.text)
      ? previous
      : [...previous, { id: target.id, text: target.text, ...(target.role ? { role: target.role } : {}), ...(target.entryId ? { entryId: target.entryId } : {}) }])
    quoteSelection.clear()
  }, [quoteSelection])

  const addChatComment = useCallback((content: string) => {
    if (!commentTarget) return
    setChatComments(previous => [...previous, {
      id: crypto.randomUUID(),
      label: selectionLabel(commentTarget.role),
      quote: commentTarget.text,
      content,
    }])
    setCommentTarget(null)
    quoteSelection.clear()
  }, [commentTarget, quoteSelection])

  const handleChatCommentsReview = useCallback(() => {
    if (chatComments.length === 0) return
    setReviewDraft({ kind: 'chat', label: '上面的会话', items: chatComments, intro: CHAT_REVIEW_INTRO })
  }, [chatComments])

  /** Send the typed message, carrying the quote chips with it. */
  const sendInput = useCallback(() => {
    if (voiceModeRef.current) {
      voiceModeRef.current = false
      setVoiceMode(false)
      ;(window as any).webkit?.messageHandlers?.piSpeakStop?.postMessage({})
    }
    const prefix = quotes.length > 0 ? buildQuoteReplyMessage(quotes) : undefined
    setQuotes([])
    void send(undefined, prefix)
  }, [quotes, send])

  // Quotes and collected comments belong to one session; a switch starts clean.
  useEffect(() => {
    setQuotes([])
    setChatComments([])
    setCommentTarget(null)
  }, [activeSlot])


  // Chat keyboard shortcuts — register into centralized action registry
  useEffect(() => {
    const unsubs = [
      registerAction('newSession',      { callback: () => { wantsNewSession.current = true; dispatch(switchSlot(null)) } }),
      registerAction('focusInput',      { callback: () => inputRef.current?.focus() }),
      registerAction('searchMessages',  { callback: () => setShowSearch(s => !s) }),
      registerAction('escape',          { callback: () => { if (showSearch) setShowSearch(false); else if (activeSlot && slotRunning) { if (foregroundSpawnActive) { api.conductorDetach(activeSlot).catch(() => {}); } else { api.stopChatSlot(activeSlot) } } } }),
      registerAction('closeSession',    { callback: () => { if (activeSlot) dispatch(deleteSlot(activeSlot)) } }),
    ]
    return () => unsubs.forEach(fn => fn())
  }, [activeSlot, slotRunning, foregroundSpawnActive, showSearch, dispatch])

  // Clear split pane if the slot was deleted
  useEffect(() => {
    if (splitSlot && !slots.some(s => s.key === splitSlot)) setSplitSlot(null)
  }, [slots, splitSlot])

  // Clear split pane on narrow viewports — split view is desktop-only
  useEffect(() => {
    const mq = window.matchMedia('(max-width: 767px)')
    const clear = (e: MediaQueryListEvent | MediaQueryList) => {
      if (e.matches) setSplitSlot(null)
    }
    clear(mq) // run once on mount
    mq.addEventListener('change', clear as (e: MediaQueryListEvent) => void)
    return () => mq.removeEventListener('change', clear as (e: MediaQueryListEvent) => void)
  }, [])

  const loadingOlder = useAppSelector(s => s.chat.loadingOlder)

  const currentSlot = slots.find(s => s.key === activeSlot)
  // Strip routing prefix (us.anthropic.claude-opus → claude-opus) and provider path for display
  const modelDisplay = currentSlot?.model
    ? (currentSlot.model.split('/').pop() || currentSlot.model).replace(/^[a-z]{2}\.[a-z-]+\./, '')
    : ''
  const title = currentSlot ? (currentSlot.title !== currentSlot.key ? currentSlot.title : currentSlot.key) : ''
  const [editingHeader, setEditingHeader] = useState(false)
  const [editingTitle, setEditingTitle] = useState('')
  const cancelEditRef = useRef(false)

  const lastRole = messages[messages.length - 1]?.role ?? ''
  const virtuosoComponents = useMemo(() => ({
    Header: () => slotHasMore ? (
      <div className="text-center py-2.5 px-5">
        {loadingOlder
          ? <span className="text-muted text-body-s">Loading older messages…</span>
          : <button type="button" className="bg-transparent border-none cursor-pointer text-accent text-body-s hover:underline font-body" onClick={() => dispatch(loadOlderMessages())}>Load older messages</button>}
      </div>
    ) : null,
    Footer: () => <ChatFooter running={slotRunning} stopping={slotStopping} state={slotState} lastRole={lastRole} />,
  }), [slotRunning, slotStopping, slotState, slotHasMore, loadingOlder, lastRole, dispatch])

  // Group consecutive tool messages for collapsible rendering
  const groupedMessages = useMemo(() => groupToolMessages(messages), [messages])

  // Collapse older turns: the newest few turns render in full, older turns
  // keep the user prompt + final reply and hide tool/thinking activity behind
  // one expandable row.
  const [expandedTurns, setExpandedTurns] = useState<Set<string>>(() => new Set())
  useEffect(() => { setExpandedTurns(new Set()) }, [activeSlot])
  const { items: renderItems, turnKeyByIndex, collapsibleTurnKeys } = useMemo(
    () => collapseOldTurns(groupedMessages, { keepTurns: COLLAPSE_KEEP_TURNS, expandedTurns }),
    [groupedMessages, expandedTurns],
  )
  // Message index of the first render item — used to suppress the turn
  // separator above the very first message.
  const firstRenderIndex = useMemo(() => {
    const first = renderItems[0]
    if (!first || first.type === 'collapsed') return -1
    return first.type === 'single' ? first.index : first.tools[0]?.index ?? -1
  }, [renderItems])
  const renderItemsRef = useRef(renderItems)
  useEffect(() => { renderItemsRef.current = renderItems }, [renderItems])
  const expandTurn = useCallback((turnKey: string) => {
    setExpandedTurns(prev => { const next = new Set(prev); next.add(turnKey); return next })
  }, [])

  // Collect queued messages (with their absolute index) for the pills UI above the input
  const queuedMessages = useMemo(
    () => messages.map((m, idx) => ({ msg: m, idx })).filter(({ msg }) => msg.role === 'queued'),
    [messages],
  )

  const renderMessage = useCallback((i: number, m: ChatMessage) => {
    const key = m.ts ? `${m.role}-${m.ts}` : `${m.role}-${i}`
    if (m.role === 'thinking') return <ThinkingBlock key={key} content={m.content} />
    if (m.role === 'tool') return <ToolCallBlock key={key} content={m.content} meta={m.meta} onFileOpen={handleFileOpen} slotKey={activeSlot ?? undefined} />
    if (m.role === 'queued') return null // rendered as pills above the input, not inline
    if (m.role === 'error') return <div key={key} className="bg-danger-subtle text-danger text-body-s px-3 py-2 rounded-md border border-danger self-center animate-scale-in">{m.content}</div>
    if (m.role === 'system') return <SystemMessage key={key} content={m.content} meta={m.meta} />
    if (m.role === 'permission') {
      const isLast = i === messages.map(x => x.role).lastIndexOf('permission')
      const showButtons = isLast && (pendingApproval || slotRunning)
      const toolInput = (m.meta?.tool_input as string) || ''
      return (
      <PermissionMessage key={key} title={m.content} toolInput={toolInput} showButtons={showButtons} onApprove={approve} />
    )}
    const isUser = m.role === 'user'
    const isStreaming = m.role === 'streaming'
    const msgTime = m.ts ? (() => {
      const d = new Date(m.ts)
      const now = Date.now()
      const diff = now - d.getTime()
      if (diff < 60_000) return 'just now'
      if (diff < 3_600_000) return `${Math.floor(diff / 60_000)}m ago`
      if (diff < 86_400_000) return d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
      return d.toLocaleDateString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' })
    })() : ''
    return (
      <div key={key} className={`pidash-msg-card flex gap-2 md:gap-3 items-start mb-2 md:mb-4 mr-2 md:mr-4 ${isUser ? 'flex-row-reverse animate-slide-in-right' : 'animate-slide-up'}`} data-msg-anchor="" data-msg-role={isUser ? 'user' : 'assistant'} data-pidash-sender={isUser ? 'user' : 'assistant'} data-pidash-streaming={isStreaming ? 'true' : undefined}>
        {/* Avatars hidden on mobile for more message width — like Claude app */}
        {isUser
          ? <div className="hidden md:grid w-8 h-8 rounded-md place-items-center font-semibold text-xs shrink-0 self-end mb-0.5 bg-accent-subtle text-accent">U</div>
          : <img src="/logo.png" alt="Pi" className="hidden md:block w-8 h-8 rounded-md shrink-0 self-end mb-0.5 object-cover" />
        }
        <div className={`flex flex-col gap-0.5 max-w-[min(720px,calc(100%-16px))] md:max-w-[min(720px,calc(100%-56px))] ${isUser ? 'items-end' : ''} group/msg relative`}>
          {isUser ? (
            <div className="pidash-msg-content msg-content px-3.5 py-2.5 text-sm leading-relaxed whitespace-pre-wrap rounded-lg bg-accent text-accent-fg rounded-br-[4px] shadow-sm overflow-hidden select-text" style={{ overflowWrap: 'anywhere' }}>
              {m.content.split('\n').map((line, li) => {
                const imgMatch = line.match(/^!\[image\]\((data:image\/[^)]+)\)$/)
                if (imgMatch) {
                  const dataUrl = imgMatch[1]
                  return (
                    <span key={li} className="relative inline-block group/img">
                      <img src={dataUrl} alt="Pasted" className="max-h-48 rounded-md my-1" />
                      <button className="absolute top-2 right-2 opacity-60 group-hover/img:opacity-100 bg-black/60 hover:bg-black/80 text-white text-2xs px-2 py-1 rounded cursor-pointer border-none transition-opacity" title="Save image to disk" onClick={async (e) => {
                        e.stopPropagation()
                        const name = prompt('Save image as:', `screenshot-${Date.now()}.png`)
                        if (!name) return
                        const base64 = dataUrl.split(',')[1]
                        const mime = dataUrl.match(/^data:([^;]+)/)?.[1] || 'image/png'
                        try {
                          await api.saveImage(base64, mime, name.startsWith('/') || name.startsWith('~') ? name : `~/${name}`)
                        } catch (err: any) { alert(err.message || 'Save failed') }
                      }}>💾 Save</button>
                    </span>
                  )
                }
                return <span key={li}>{li > 0 && '\n'}{line}</span>
              })}
            </div>
          ) : (
            <AssistantMessage content={m.content} isStreaming={isStreaming} slotRunning={slotRunning} onOption={send} onFileOpen={handleDocumentLink} planTaskId={planTaskId} turnCost={m.turnCost} turnInputTokens={m.turnInputTokens} turnOutputTokens={m.turnOutputTokens} onApplyPlan={async (steps: any[]) => {
              const r = await api.planFromChat(steps, planTaskId)
              if (r.ok) navigate('/tasks?applied=' + (r.task_id || planTaskId))
              else alert(r.error || 'Failed to apply plan')
            }} />
          )}
          <div className="flex items-center gap-1 px-1">
            {chatConfig.showTimestamps && msgTime && <span className="text-muted text-2xs font-body">{msgTime}</span>}
            <button className="hidden md:inline-block opacity-40 group-hover/msg:opacity-100 text-2xs text-muted hover:text-text cursor-pointer bg-transparent border-none transition-opacity px-1" title="Copy" onClick={() => { navigator.clipboard.writeText(m.content); }}>📋</button>
          </div>
        </div>
      </div>
    )
  }, [messages, pendingApproval, slotRunning, approve, send, handleFileOpen, handleDocumentLink, chatConfig, navigate, planTaskId, activeSlot])

  const [sidebarCollapsed, setSidebarCollapsed] = useState(() => localStorage.getItem('mc-chat-sidebar') === '1')



  return (
    <div className="flex flex-1 min-h-0 h-full">
      {!sidebarCollapsed && <ChatSidebar
        slots={slots}
        activeSlot={activeSlot}
        unreadSlots={unreadSlots}
        onNewSessionInCwd={(cwd) => { setPendingCwd(cwd); wantsNewSession.current = true; dispatch(switchSlot(null)); setMobileSidebarOpen(false) }}
        onNewSession={() => { wantsNewSession.current = true; dispatch(switchSlot(null)); setMobileSidebarOpen(false) }}
        mobileOpen={mobileSidebarOpen}
        onMobileClose={() => setMobileSidebarOpen(false)}
      />}

      {/* Chat pane */}
      <div className={`flex flex-col bg-bg min-w-0 ${splitSlot ? 'flex-[1_1_50%] max-w-[50%]' : 'flex-1'}`} style={{ transition: 'flex 0.2s' }}>
        {!activeSlot ? (
          <WelcomeView
            input={input}
            setInput={setInput}
            send={() => send()}
            models={availableModels}
            selectedModel={pendingModel}
            onSelectModel={setPendingModel}
            workspaces={availableWorkspaces}
            selectedCwd={pendingCwd}
            onSelectCwd={setPendingCwd}
            prefillHint={prefillHint}
            onDismissHint={() => setPrefillHint(false)}
            pendingImages={pendingImages}
            onPaste={handlePaste}
            onRemoveImage={removeImage}
            pendingFiles={pendingFiles}
            onRemoveFile={removeFile}
            onPickFiles={pickFiles}
            onDrop={handleDrop}
            uploading={uploading}
            isMac={isMac}
            isNativeApp={isNativeApp}
            inputRef={inputRef}
          />
        ) : (
          <>
            <div className="px-3 md:px-5 py-2 md:py-2.5 border-b border-border flex justify-between items-center bg-chrome gap-2">
              <div className="flex items-center gap-2 min-w-0 flex-1">
                {/* Sidebar toggle (desktop) */}
                <button className="hidden md:flex w-7 h-7 items-center justify-center bg-transparent border-none text-muted cursor-pointer hover:text-text shrink-0 rounded-md hover:bg-bg-hover transition-colors" onClick={() => setSidebarCollapsed(p => { const next = !p; localStorage.setItem('mc-chat-sidebar', next ? '1' : '0'); return next })} aria-label={sidebarCollapsed ? 'Show sessions' : 'Hide sessions'} title={sidebarCollapsed ? 'Show sessions' : 'Hide sessions'}>
                  <svg viewBox="0 0 24 24" className={`w-4 h-4 stroke-current fill-none transition-transform ${sidebarCollapsed ? 'rotate-180' : ''}`} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round"><rect x="3" y="3" width="18" height="18" rx="2" /><line x1="9" y1="3" x2="9" y2="21" /></svg>
                </button>
                {/* Mobile hamburger */}
                <button className="md:hidden w-8 h-8 flex items-center justify-center bg-transparent border-none text-muted cursor-pointer hover:text-text shrink-0" onClick={() => setMobileSidebarOpen(true)} aria-label="Open sessions">
                  <svg viewBox="0 0 24 24" className="w-5 h-5 stroke-current fill-none" strokeWidth={2} strokeLinecap="round" strokeLinejoin="round"><line x1="3" y1="12" x2="21" y2="12" /><line x1="3" y1="6" x2="21" y2="6" /><line x1="3" y1="18" x2="21" y2="18" /></svg>
                </button>
                {editingHeader ? (
                  <input className="text-sm font-semibold bg-transparent border border-accent rounded px-1 py-0 text-text-strong outline-none min-w-[80px] max-w-[200px] font-body" aria-label="Edit session title" autoFocus maxLength={200} value={editingTitle} onChange={e => setEditingTitle(e.target.value)} onBlur={() => { if (!cancelEditRef.current && editingTitle.trim() && editingTitle !== title) { dispatch(sseSlotTitle({ key: activeSlot!, title: editingTitle.trim() })); api.renameSlot(activeSlot!, editingTitle.trim()).catch(() => {}) } cancelEditRef.current = false; setEditingHeader(false) }} onKeyDown={e => { if (e.key === 'Enter') { (e.target as HTMLInputElement).blur() } else if (e.key === 'Escape') { cancelEditRef.current = true; setEditingHeader(false) } }} />
                ) : (
                  <TypewriterText className="text-sm font-semibold text-text font-body truncate" text={title} onDoubleClick={() => { setEditingHeader(true); setEditingTitle(title) }} />
                )}
                {!editingHeader && <span className="hidden md:inline text-2xs text-muted cursor-pointer opacity-40 hover:opacity-100 hover:text-accent transition" title="Rename session" onClick={() => { setEditingHeader(true); setEditingTitle(title) }}>✏️</span>}
                {/* Model badge, cwd badge & context pill moved to the status-line footer above the composer (StatusLine.tsx). Mobile keeps a compact model button. */}
                {currentSlot?.model && <button className="md:hidden px-2 py-0.5 rounded-md text-2xs font-mono bg-bg-elevated border border-border text-muted shrink-0 cursor-pointer hover:border-accent hover:text-accent transition-colors max-w-[120px] truncate" title={currentSlot.model} onClick={() => setShowOverflowMenu(v => !v)}>{modelDisplay}</button>}
                {/* cwd badge moved to status-line footer */}
              </div>
              {/* Desktop toolbar */}
              <div className="hidden md:flex gap-1.5 shrink-0">
                {slotRunning && <button className="bg-transparent border border-border text-muted rounded-md px-3 py-[5px] text-body-s font-medium cursor-pointer hover:text-text hover:border-border-strong hover:bg-bg-hover transition font-body" aria-label={slotStopping ? 'Skip queue' : 'Stop generation'} onClick={() => { if (activeSlot) api.stopChatSlot(activeSlot) }}>{slotStopping ? '■ Skip Queue' : '■ Stop'}</button>}
                {/* Panels dropdown — groups Tree, Refs, Files, Terminal */}
                <div className="relative">
                  <button
                    className={`bg-transparent border rounded-md px-3 py-[5px] text-body-s font-medium cursor-pointer transition font-body ${showTree || showRefs || showFiles || showTerminal ? 'border-accent text-accent bg-accent-subtle' : 'border-border text-muted hover:text-text hover:border-border-strong hover:bg-bg-hover'}`}
                    onClick={() => setShowOverflowMenu(v => !v)}
                    aria-label="Toggle panels"
                  >
                    ☰ Panels{(showTree || showRefs || showFiles || showTerminal) ? ' ·' : ''}
                  </button>
                  {showOverflowMenu && (
                    <>
                      <div className="fixed inset-0 z-40" onClick={() => setShowOverflowMenu(false)} />
                      <div className="absolute right-0 top-full mt-1 z-50 bg-card border border-border rounded-lg shadow-lg py-1 min-w-[180px]">
                        <button className={`w-full text-left px-3 py-2 text-body-s hover:bg-bg-hover flex items-center gap-2 ${showTree ? 'text-accent' : 'text-text'}`} onClick={() => { setShowTree(t => !t); setShowOverflowMenu(false) }}>🌳 Tree{showTree ? ' ✓' : ''}</button>
                        <button className={`w-full text-left px-3 py-2 text-body-s hover:bg-bg-hover flex items-center gap-2 ${showRefs ? 'text-accent' : 'text-text'}`} onClick={() => { setShowRefs(t => !t); setShowOverflowMenu(false) }}>📎 Refs{referencedFiles.length > 0 ? ` (${referencedFiles.length})` : ''}{showRefs ? ' ✓' : ''}</button>
                        <button className={`w-full text-left px-3 py-2 text-body-s hover:bg-bg-hover flex items-center gap-2 ${showFiles ? 'text-accent' : 'text-text'}`} onClick={() => { setShowFiles(t => !t); setShowOverflowMenu(false) }}>📄 Files{showFiles ? ' ✓' : ''}</button>
                        <button className={`w-full text-left px-3 py-2 text-body-s hover:bg-bg-hover flex items-center gap-2 ${showTerminal ? 'text-accent' : 'text-text'}`} onClick={() => { setShowTerminal(t => !t); setShowOverflowMenu(false) }}>🖥️ Terminal{showTerminal ? ' ✓' : ''}</button>
                      </div>
                    </>
                  )}
                </div>
                {/* Split view button + picker */}
                <div className="relative">
                  <button
                    className={`hidden md:inline-flex bg-transparent border rounded-md px-3 py-[5px] text-body-s font-medium cursor-pointer transition font-body ${splitSlot ? 'border-accent text-accent bg-accent-subtle' : 'border-border text-muted hover:text-text hover:border-border-strong hover:bg-bg-hover'}`}
                    onClick={() => { if (splitSlot) { setSplitSlot(null) } else { setShowSplitPicker(v => !v) } }}
                    aria-label={splitSlot ? 'Close split view' : 'Split view'}
                    title={splitSlot ? 'Close split view' : 'View another session side-by-side'}
                  >
                    {splitSlot ? '◧ Unsplit' : '◧ Split'}
                  </button>
                  {showSplitPicker && (
                    <>
                      <div className="fixed inset-0 z-40" onClick={() => setShowSplitPicker(false)} />
                      <div className="absolute right-0 top-full mt-1 z-50 bg-card border border-border rounded-lg shadow-lg py-1 min-w-[220px] max-h-[300px] overflow-y-auto">
                        <div className="px-3 py-1.5 text-2xs text-muted font-semibold uppercase tracking-wider">Pick session to view</div>
                        {slots.filter(s => s.key !== activeSlot).length === 0 ? (
                          <div className="px-3 py-2 text-body-s text-muted italic">No other sessions open</div>
                        ) : (
                          slots.filter(s => s.key !== activeSlot).map(s => (
                            <button
                              key={s.key}
                              className="w-full text-left px-3 py-2 text-body-s hover:bg-bg-hover flex items-center gap-2 text-text"
                              onClick={() => { setSplitSlot(s.key); setShowSplitPicker(false) }}
                            >
                              {s.running && <span className="typing-dots-sm"><span /><span /><span /></span>}
                              <span className="truncate font-mono">{s.title !== s.key ? s.title : s.key}</span>
                            </button>
                          ))
                        )}
                      </div>
                    </>
                  )}
                </div>
                <ChatSettings activeSlot={activeSlot} currentModel={currentSlot?.model} currentThinking={currentSlot?.thinkingLevel} models={availableModels} />
                <button className="bg-transparent border border-border text-muted rounded-md px-3 py-[5px] text-body-s font-medium cursor-pointer hover:text-danger hover:border-danger transition font-body" aria-label="Close session" onClick={() => { if (activeSlot) dispatch(deleteSlot(activeSlot)) }}>✕</button>
              </div>
              {/* Mobile overflow menu */}
              <div className="md:hidden relative shrink-0 flex items-center gap-1.5">
                {/* Connection status dot */}
                <span role="status" aria-label={connected ? '连接正常' : '连接断开'} className={`w-2 h-2 rounded-full shrink-0 ${connected ? 'bg-ok' : 'bg-danger'}`} title={connected ? 'Connected' : 'Offline'} />
                <button className="bg-transparent border border-border text-muted rounded-md w-8 h-8 text-base cursor-pointer hover:text-text hover:border-border-strong" onClick={() => setShowOverflowMenu(v => !v)}>⋯</button>
                {showOverflowMenu && (
                  <>
                    <div className="fixed inset-0 z-40" onClick={() => setShowOverflowMenu(false)} />
                    <div className="absolute right-0 top-full mt-1 z-50 bg-card border border-border rounded-lg shadow-lg py-1 min-w-[220px] max-h-[80vh] overflow-y-auto">
                      {/* Per-slot settings */}
                      {activeSlot && (
                        <>
                          <div className="px-3 py-1.5 text-2xs text-muted font-semibold uppercase tracking-wider">Model</div>
                          <div className="px-3 pb-2">
                            <select
                              className="w-full bg-bg-elevated border border-border rounded-md px-2 py-1.5 text-body-s text-text font-mono cursor-pointer"
                              value={currentSlot?.model || ''}
                              onChange={e => {
                                const val = e.target.value
                                if (!val) { api.setSlotModel(activeSlot, '', ''); return }
                                const [provider, ...rest] = val.split('/')
                                api.setSlotModel(activeSlot, provider, rest.join('/'))
                              }}
                            >
                              <option value="">Default</option>
                              {availableModels.map(m => {
                                const id = modelFullId(m)
                                return <option key={id} value={id}>{modelLabel(m)}</option>
                              })}
                            </select>
                          </div>
                          <div className="px-3 py-1.5 text-2xs text-muted font-semibold uppercase tracking-wider">Thinking</div>
                          <div className="flex flex-wrap gap-1.5 px-3 pb-2">
                            {supportedThinkingLevels(availableModels.find(m => modelFullId(m) === currentSlot?.model) || null).map(level => (
                              <button
                                key={level}
                                className={`px-2.5 py-1 rounded-full text-meta font-medium border cursor-pointer transition ${
                                  currentSlot?.thinkingLevel === level
                                    ? 'bg-accent text-accent-fg border-accent'
                                    : 'bg-bg-elevated border-border text-muted hover:border-accent hover:text-accent'
                                }`}
                                onClick={() => api.setSlotThinking(activeSlot, level)}
                              >{level}</button>
                            ))}
                          </div>
                          {/* Permission gating (slice 11) — SDK-only. Pauses each
                              tool call for approve/deny/edit. Disabled on RPC
                              slots (can't gate in-process). */}
                          <div className="px-3 py-1.5 text-2xs text-muted font-semibold uppercase tracking-wider">Tool approval</div>
                          <div className="px-3 pb-2">
                            <label className={`flex items-center gap-2 text-body-s ${currentSlot?.transport === 'sdk' ? 'text-text cursor-pointer' : 'text-muted opacity-50 cursor-not-allowed'}`}>
                              <input
                                type="checkbox"
                                className="cursor-pointer disabled:cursor-not-allowed"
                                checked={!!currentSlot?.toolApproval}
                                disabled={currentSlot?.transport !== 'sdk'}
                                onChange={e => api.setSlotToolApproval(activeSlot, e.target.checked)}
                              />
                              <span>Approve tool calls{currentSlot?.transport !== 'sdk' ? ' (SDK only)' : ''}</span>
                            </label>
                          </div>
                          <div className="border-t border-border my-1" />
                        </>
                      )}
                      <button className="w-full text-left px-3 py-2 text-body-s text-text hover:bg-bg-hover" onClick={() => { setShowTree(t => !t); setShowOverflowMenu(false) }}>🌳 Tree</button>
                      <button className="w-full text-left px-3 py-2 text-body-s text-text hover:bg-bg-hover" onClick={() => { setShowRefs(t => !t); setShowOverflowMenu(false) }}>📎 Refs{referencedFiles.length > 0 ? ` (${referencedFiles.length})` : ''}</button>
                      <button className="w-full text-left px-3 py-2 text-body-s text-text hover:bg-bg-hover" onClick={() => { setShowFiles(t => !t); setShowOverflowMenu(false) }}>📄 Files</button>
                      {isNativeApp && (
                        <>
                          <div className="border-t border-border my-1" />
                          <button className="w-full text-left px-3 py-2 text-body-s text-text hover:bg-bg-hover" onClick={() => { navigate('/system'); setShowOverflowMenu(false) }}>🖥 System</button>
                          <button className="w-full text-left px-3 py-2 text-body-s text-text hover:bg-bg-hover" onClick={() => { navigate('/logs'); setShowOverflowMenu(false) }}>📋 Logs</button>
                          <button className="w-full text-left px-3 py-2 text-body-s text-text hover:bg-bg-hover" onClick={() => { navigate('/settings'); setShowOverflowMenu(false) }}>⚙️ Settings</button>
                          <button className="w-full text-left px-3 py-2 text-body-s text-muted hover:bg-bg-hover" onClick={() => { setShowOverflowMenu(false); (window as any).webkit?.messageHandlers?.piOpenSettings?.postMessage({}) }}>🔧 Pi Settings</button>
                        </>
                      )}
                      <div className="border-t border-border my-1" />
                      <button className="w-full text-left px-3 py-2 text-body-s text-danger hover:bg-bg-hover" onClick={() => { if (activeSlot) dispatch(deleteSlot(activeSlot)); setShowOverflowMenu(false) }}>✕ Close Session</button>
                    </div>
                  </>
                )}
              </div>
            </div>
            <div className="flex-1 min-h-0 flex">
              {/* Tree panel */}
              {showTree && activeSlot && (
                <div className="fixed inset-0 z-30 bg-bg-elevated overflow-hidden flex flex-col pt-[env(safe-area-inset-top)] pb-[env(safe-area-inset-bottom)] md:relative md:inset-auto md:z-auto md:w-[320px] md:shrink-0 md:border-r md:border-border md:pt-0 md:pb-0">
                  <SessionTree
                    slotKey={activeSlot}
                    onFork={(newSlotKey, text) => { setShowTree(false); dispatch(switchSlot(newSlotKey)); if (text) { setInput(text); setTimeout(() => inputRef.current?.focus(), 100) } }}
                    onClose={() => setShowTree(false)}
                  />
                </div>
              )}
              {showRefs && (
                <div className="fixed inset-0 z-30 bg-bg-elevated overflow-hidden flex flex-col pt-[env(safe-area-inset-top)] pb-[env(safe-area-inset-bottom)] md:relative md:inset-auto md:z-auto md:w-[320px] md:shrink-0 md:border-r md:border-border md:pt-0 md:pb-0">
                  <ReferencedFiles files={referencedFiles} onFileOpen={handleFileOpen} onClose={() => setShowRefs(false)} />
                </div>
              )}
              {showFiles && (
                <div className="fixed inset-0 z-30 bg-bg-elevated overflow-hidden flex flex-col pt-[env(safe-area-inset-top)] pb-[env(safe-area-inset-bottom)] md:relative md:inset-auto md:z-auto md:w-[320px] md:shrink-0 md:border-r md:border-border md:pt-0 md:pb-0">
                  <FileBrowser onFileOpen={handleFileOpen} onClose={() => setShowFiles(false)} startPath={currentSlot?.cwd || undefined} />
                </div>
              )}
              {showTerminal && (
                <div className="fixed inset-0 z-30 bg-bg-elevated overflow-hidden flex flex-col pt-[env(safe-area-inset-top)] pb-[env(safe-area-inset-bottom)] md:relative md:inset-auto md:z-auto md:w-[640px] md:shrink-0 md:border-r md:border-border md:pt-0 md:pb-0">
                  <TerminalPanel onClose={() => setShowTerminal(false)} />
                </div>
              )}
              <div className="flex-1 min-h-0 flex flex-col relative">
              {showSearch && (
                <MessageSearch
                  messages={messages}
                  onJumpToIndex={(msgIdx) => {
                    // When the target message sits inside a collapsed turn,
                    // expand that turn first, then scroll after the re-render.
                    const turnKey = turnKeyByIndex.get(msgIdx)
                    const scroll = () => {
                      const gIdx = renderItemsRef.current.findIndex(g =>
                        g.type === 'collapsed' ? false
                          : g.type === 'single' ? g.index === msgIdx
                            : g.tools.some(t => t.index === msgIdx)
                      )
                      if (gIdx >= 0) virtuosoRef.current?.scrollToIndex({ index: gIdx, behavior: 'smooth', align: 'center' })
                    }
                    if (turnKey && collapsibleTurnKeys.has(turnKey) && !expandedTurns.has(turnKey)) {
                      expandTurn(turnKey)
                      setTimeout(scroll, 60)
                    } else {
                      scroll()
                    }
                  }}
                  onClose={() => setShowSearch(false)}
                />
              )}
              {Object.keys(extensionStatuses).length > 0 && (
                <div className="hidden md:flex px-4 py-1 bg-accent-subtle text-accent text-2xs font-medium border-b border-border items-center gap-4 shrink-0">
                  {Object.entries(extensionStatuses).map(([key, text]) => (
                    <span key={key} className="opacity-80">{text}</span>
                  ))}
                </div>
              )}
              <div className="hidden md:block"><StatusBarSlot /></div>
              {slotSwitching && messages.length === 0 ? (
                <div className="flex-1 flex flex-col gap-4 px-5 py-6 animate-pulse">
                  {/* Skeleton: user message */}
                  <div className="flex gap-3 items-start flex-row-reverse">
                    <div className="w-8 h-8 rounded-md bg-bg-elevated shrink-0" />
                    <div className="flex flex-col gap-1.5 items-end max-w-[60%]">
                      <div className="skeleton h-10 w-48 rounded-lg" />
                    </div>
                  </div>
                  {/* Skeleton: tool calls */}
                  <div className="flex gap-3 items-start">
                    <div className="w-8 h-8 rounded-md bg-bg-elevated shrink-0" />
                    <div className="flex flex-col gap-1.5 max-w-[70%] w-full">
                      <div className="skeleton h-8 w-full rounded-md" />
                      <div className="skeleton h-8 w-[85%] rounded-md" />
                    </div>
                  </div>
                  {/* Skeleton: assistant response */}
                  <div className="flex gap-3 items-start">
                    <div className="w-8 h-8 rounded-md bg-bg-elevated shrink-0" />
                    <div className="flex flex-col gap-1.5 max-w-[70%] w-full">
                      <div className="skeleton h-24 w-full rounded-lg" />
                    </div>
                  </div>
                  {/* Skeleton: user message 2 */}
                  <div className="flex gap-3 items-start flex-row-reverse">
                    <div className="w-8 h-8 rounded-md bg-bg-elevated shrink-0" />
                    <div className="flex flex-col gap-1.5 items-end max-w-[60%]">
                      <div className="skeleton h-8 w-36 rounded-lg" />
                    </div>
                  </div>
                  {/* Skeleton: assistant response 2 */}
                  <div className="flex gap-3 items-start">
                    <div className="w-8 h-8 rounded-md bg-bg-elevated shrink-0" />
                    <div className="flex flex-col gap-1.5 max-w-[70%] w-full">
                      <div className="skeleton h-16 w-full rounded-lg" />
                    </div>
                  </div>
                </div>
              ) : (
              <Virtuoso
              key={activeSlot}
              ref={virtuosoRef}
              onTouchStart={() => { if (document.activeElement instanceof HTMLElement && document.activeElement.tagName === 'TEXTAREA') document.activeElement.blur() }}
              style={{ flex: 1, paddingBottom: 24 }}
              data={renderItems}
              // The list index space starts at a high value so prepends can
              // decrease it without going negative (react-virtuoso requires
              // firstItemIndex >= 0); the decrease keeps the viewport stable
              // while older messages are inserted at the top.
              firstItemIndex={FIRST_ITEM_INDEX_BASE - slotOldestIndex}
              followOutput={followOutput}
              atBottomThreshold={100}
              atBottomStateChange={handleAtBottom}
              initialTopMostItemIndex={renderItems.length - 1}
              atTopStateChange={(atTop) => {
                if (atTop && slotHasMore && slotOlderCursor && !loadingOlder) {
                  dispatch(loadOlderMessages())
                }
              }}
              components={virtuosoComponents}
              itemContent={(_i, item) => {
                if (item.type === 'collapsed') {
                  return (
                    <div className="px-5 py-1">
                      <CollapsedTurnRow item={item} onExpand={() => expandTurn(item.turnKey)} />
                    </div>
                  )
                }
                // Add turn separator before user messages (except the first
                // render item). NOTE: `_i` is react-virtuoso's absolute item
                // number (includes firstItemIndex), so compare indices instead.
                const isUserTurn = item.type === 'single' && item.message.role === 'user' && item.index !== firstRenderIndex
                return (
                  <div className="px-5 py-2">
                    {isUserTurn && <div className="border-t border-border mb-4 mt-2" />}
                    {item.type === 'group' ? (
                      <ToolGroup tools={item.tools} renderTool={renderMessage} />
                    ) : (
                      renderMessage(item.index, item.message)
                    )}
                  </div>
                )
              }}
            />
            )}
            {!isAtBottom && messages.length > 0 && (
              <div className="absolute bottom-2 right-4 z-10">
                <button
                  className="relative w-9 h-9 rounded-full bg-accent text-accent-fg shadow-lg cursor-pointer border-none hover:bg-accent-hover transition flex items-center justify-center"
                  onClick={() => { setNewMessageCount(0); setIsAtBottom(true); isAtBottomRef.current = true; scrollBottom() }}
                  aria-label="Scroll to bottom"
                >
                  <svg viewBox="0 0 24 24" className="w-4 h-4 stroke-current fill-none" strokeWidth={2.5} strokeLinecap="round" strokeLinejoin="round">
                    <polyline points="6 9 12 15 18 9" />
                  </svg>
                  {newMessageCount > 0 && (
                    <span className="absolute -top-1.5 -right-1.5 min-w-[18px] h-[18px] px-1 rounded-full bg-danger text-danger-fg text-2xs font-bold flex items-center justify-center leading-none">
                      {newMessageCount > 99 ? '99+' : newMessageCount}
                    </span>
                  )}
                </button>
              </div>
            )}
            {tokenStats && <StatChipRail stats={tokenStats} contextUsage={contextUsage} />}
            <StatusLine slot={currentSlot} modelDisplay={modelDisplay} running={slotRunning} />
            <SubagentDock />
            {activeSlot && <BackgroundCommandsDock slot={activeSlot} />}
            {activeSlot && showBtw && <BtwDrawer slot={activeSlot} onClose={() => setShowBtw(false)} onCopy={(text) => { setInput(text); setShowBtw(false); requestAnimationFrame(() => inputRef.current?.focus()) }} />}
            {activeSlot && showWorkbench && <WorkbenchPanel slot={activeSlot} onClose={() => setShowWorkbench(false)} />}
            {resizingImages && (
              <div className="flex items-center gap-1.5 px-5 py-2 text-muted text-body-s" role="status"><MaterialIcon name="sync" spin className="h-3.5 w-3.5" />图片过大，正在自动压缩…</div>
            )}
            {imageError && (
              <div className="flex items-center gap-2 px-5 py-2 bg-danger-subtle" role="alert">
                <span className="flex items-center gap-1 text-danger text-body-s"><MaterialIcon name="error" className="h-3.5 w-3.5" />{imageError}</span>
                <button className="text-muted text-meta hover:text-text ml-auto" onClick={() => setImageError(undefined)}>✕</button>
              </div>
            )}
            {!isNativeIOS && voiceInput.connecting && <div className="flex items-center gap-2 px-5 py-1 text-accent text-body-s" role="status">正在连接实时语音识别…</div>}
            {!isNativeIOS && voiceInput.interimTranscript && <div className="px-5 py-1 text-muted text-body-s" role="status" aria-live="polite">正在识别：{voiceInput.interimTranscript}</div>}
            {!isNativeIOS && voiceInput.transcribing && <div className="px-5 py-1 text-accent text-body-s" role="status">正在确认最终文字…</div>}
            {voiceInput.error && (
              <div className="flex items-center gap-2 px-5 py-2 bg-danger-subtle" role="alert">
                <span className="flex items-center gap-1 text-danger text-body-s"><MaterialIcon name="mic" className="h-3.5 w-3.5" />{voiceInput.error}</span>
                {voiceInput.transcribing && <span className="text-accent text-body-s">正在识别…</span>}
                <button className="text-muted text-meta hover:text-text ml-auto" onClick={voiceInput.clearError}>✕</button>
              </div>
            )}
            {prefillHint && (
              <div className="flex items-center gap-2 px-5 py-2 bg-accent-subtle border-t border-accent">
                <span className="text-accent text-body-s">📋 Plan pre-filled below — add your context then press Send</span>
                <button className="text-muted text-meta hover:text-text ml-auto" onClick={() => setPrefillHint(false)}>✕</button>
              </div>
            )}
            <div className={`pidash-compose flex flex-row gap-2 items-end px-3 md:px-5 pt-2.5 pb-[max(0.875rem,env(safe-area-inset-bottom,0.875rem))] md:pb-3.5 bg-chrome transition-colors relative border-t-0 shadow-[0_-8px_24px_rgba(0,0,0,0.15)] md:border-t md:border-border md:shadow-none ${dragOver ? 'bg-accent-subtle' : ''}`}
              onDragOver={e => { e.preventDefault(); e.stopPropagation(); setDragOver(true) }}
              onDragLeave={e => { if (e.currentTarget === e.target) setDragOver(false) }}
              onDrop={handleDrop}>
              {dragOver && (
                <div className="absolute inset-0 flex items-center justify-center bg-accent-subtle border-2 border-dashed border-accent rounded-lg z-10 pointer-events-none">
                  <span className="text-accent font-semibold text-sm">Drop files here — images, PDFs, documents</span>
                </div>
              )}
              {isMac && <button className="hidden md:flex w-[44px] h-[44px] rounded-lg border border-border bg-bg-elevated text-muted items-center justify-center shrink-0 cursor-pointer hover:text-text hover:border-border-strong hover:bg-bg-hover transition disabled:opacity-30" onClick={pickFiles} disabled={uploading} title="Attach file or folder">
                {uploading ? <span className="text-body-s animate-pulse">⏳</span> : <span className="text-base">📎</span>}
              </button>}
              {isMac && <button className="hidden md:flex w-[44px] h-[44px] rounded-lg border border-border bg-bg-elevated text-muted items-center justify-center shrink-0 cursor-pointer hover:text-text hover:border-border-strong hover:bg-bg-hover transition disabled:opacity-30" onClick={takeScreenshot} disabled={uploading} title="Screenshot (grant Screen Recording to your terminal app in System Settings)">
                <span className="text-base">📷</span>
              </button>}
              {/* "+" expandable attach menu */}
              <div className="relative shrink-0">
                {!isNativeApp && (
                  <input ref={mobileFileInputRef} type="file" accept="image/*,application/pdf,text/*" multiple className="hidden" onChange={handleMobileFileInput} />
                )}
                <button
                  className={`flex w-[40px] h-[40px] rounded-full items-center justify-center shrink-0 cursor-pointer transition text-xl font-light border ${
                    showAttachMenu ? 'bg-accent text-accent-fg border-accent rotate-45' : 'bg-bg-elevated border-border text-muted hover:text-text hover:border-accent'
                  }`}
                  onClick={() => setShowAttachMenu(v => !v)}
                  title="Attach"
                >+</button>
                {showAttachMenu && (
                  <>
                    <div className="fixed inset-0 z-40" onClick={() => setShowAttachMenu(false)} />
                    <div className="absolute left-0 bottom-full mb-2 z-50 bg-card border border-border rounded-xl shadow-xl overflow-hidden min-w-[160px]">
                      <button className="flex items-center gap-3 w-full px-4 py-3 text-sm text-text hover:bg-bg-hover border-none bg-transparent cursor-pointer" onClick={() => { setShowAttachMenu(false); isNativeApp ? (window as any).webkit?.messageHandlers?.piPickMedia?.postMessage({ type: 'photos' }) : mobileFileInputRef.current?.click() }}>
                        <span>🖼️</span> Photos
                      </button>
                      <button className="flex items-center gap-3 w-full px-4 py-3 text-sm text-text hover:bg-bg-hover border-none bg-transparent cursor-pointer" onClick={() => { setShowAttachMenu(false); isNativeApp ? (window as any).webkit?.messageHandlers?.piPickFile?.postMessage({}) : mobileFileInputRef.current?.click() }}>
                        <span>📄</span> Files
                      </button>
                      {isMac && <button className="flex items-center gap-3 w-full px-4 py-3 text-sm text-text hover:bg-bg-hover border-none bg-transparent cursor-pointer" onClick={() => { setShowAttachMenu(false); pickFiles() }}>
                        <span>📂</span> Folder
                      </button>}
                    </div>
                  </>
                )}
              </div>
              {/* Voice button — tap toggles voice mode on/off */}
              <button
                className={`flex w-[40px] h-[40px] rounded-full items-center justify-center shrink-0 cursor-pointer transition border select-none ${
                  voiceMode
                    ? 'bg-accent text-accent-fg border-accent'
                    : listeningVoice
                      ? 'bg-danger text-danger-fg border-danger animate-pulse'
                      : 'bg-bg-elevated border-border text-muted hover:text-text hover:border-border-strong'
                }`}
                onClick={handleVoiceClick}
                disabled={!isNativeIOS && (voiceInput.connecting || voiceInput.transcribing)}
                aria-label={listeningVoice ? '停止语音输入' : voiceInput.connecting ? '正在连接语音识别' : voiceInput.transcribing ? '正在确认识别文字' : '开始语音输入'}
                onPointerDown={handleVoicePressStart}
                onPointerUp={handleVoicePressEnd}
                onPointerLeave={handleVoicePressEnd}
                onTouchStart={handleVoicePressStart}
                onTouchEnd={handleVoicePressEnd}
                onTouchCancel={handleVoicePressEnd}
                onContextMenu={e => e.preventDefault()}
                title={voiceMode ? 'Voice mode on — tap to exit' : voiceInput.interimTranscript ? `正在识别：${voiceInput.interimTranscript}` : 'Tap: dictate  Hold: voice mode'}
              >
                {voiceMode && !listeningVoice ? (
                  <MaterialIcon name="graphic_eq" className="h-5 w-5" />
                ) : (
                  <MaterialIcon name={listeningVoice ? 'stop' : 'mic'} className="h-5 w-5" />
                )}
              </button>
              <SlashCommandMenu input={input} anchorRef={inputRef as React.RefObject<HTMLElement>} open={slashMenuOpen} onSelect={cmd => { setInput(cmd); setSlashMenuOpen(false) }} onClose={() => setSlashMenuOpen(false)} />
              {pathMenuOpen && <PathCompleteMenu input={input} cursorPos={cursorPos} anchorRef={inputRef as React.RefObject<HTMLElement>} onComplete={(before, completed, after) => { const val = before + completed + after; setInput(val); setPathMenuOpen(true); setTimeout(() => { if (inputRef.current) { const pos = before.length + completed.length; inputRef.current.selectionStart = inputRef.current.selectionEnd = pos; setCursorPos(pos) } }, 0) }} onClose={() => setPathMenuOpen(false)} />}
              <FileMentionMenu input={input} cursorPos={cursorPos} cwd={currentSlot?.cwd} anchorRef={inputRef as React.RefObject<HTMLElement>} onPick={handleMentionPick} onClose={() => {}} />
              <div className="flex-1 flex flex-col gap-1.5">
                <MemoryFlash slotKey={activeSlot} />
                {quotes.length > 0 && (
                  <div className="flex flex-wrap gap-2" aria-label="待发送引用">
                    {quotes.map(quote => (
                      <div key={quote.id} className="flex min-w-0 items-center gap-1.5 rounded-md border border-accent/40 bg-accent-subtle px-2 py-1 text-2xs text-text">
                        <span aria-hidden="true">↩</span>
                        <span className="max-w-72 truncate" title={quote.text}>{quote.text}</span>
                        <span className="shrink-0 text-muted">{selectionLabel(quote.role)}</span>
                        <button type="button" className="flex h-4 w-4 shrink-0 items-center justify-center rounded-full border-none bg-danger text-2xs text-danger-fg opacity-60 transition-opacity hover:opacity-100" aria-label={`移除引用：${quote.text.slice(0, 24)}`} onClick={() => setQuotes(previous => previous.filter(item => item.id !== quote.id))}>×</button>
                      </div>
                    ))}
                  </div>
                )}
                {chatComments.length > 0 && (
                  <div className="flex flex-wrap items-center gap-2 rounded-md border border-border bg-bg-elevated px-2 py-1 text-2xs text-muted" role="status">
                    <span>💬 {chatComments.length} 条批注待发送</span>
                    <span className="min-w-0 flex-1 truncate" title={chatComments.map(item => item.quote ?? '').join(' / ')}>{chatComments.map(item => item.quote ?? '').join(' / ')}</span>
                    <button type="button" className="shrink-0 rounded border border-border px-2 py-0.5 hover:border-danger hover:text-danger" onClick={() => setChatComments([])}>清空</button>
                    <button type="button" className="shrink-0 rounded border border-accent px-2 py-0.5 text-accent hover:bg-accent-subtle" onClick={handleChatCommentsReview}>发送批注</button>
                  </div>
                )}
                {pendingImages.length > 0 && (
                  <div className="flex gap-2 flex-wrap">
                    {pendingImages.map((img, i) => (
                      <div key={i} className="relative group">
                        <img src={img.preview} alt="Pasted" className="h-16 rounded-md border border-border object-cover" />
                        {img.resized && <span className="absolute bottom-0.5 left-0.5 rounded bg-black/60 px-1 text-2xs text-white" title={`原图 ${formatBytes(img.originalBytes)} 过大，已自动压缩到 ${img.width}×${img.height}（约 ${formatBytes(Math.round(img.bytes * 0.75))}）`}>已压缩</span>}
                        <button className="absolute -top-1.5 -right-1.5 w-5 h-5 rounded-full bg-danger text-danger-fg text-2xs border-none cursor-pointer opacity-40 group-hover:opacity-100 transition-opacity flex items-center justify-center" onClick={() => removeImage(i)}>✕</button>
                      </div>
                    ))}
                  </div>
                )}
                {pendingFiles.length > 0 && (
                  <div className="flex gap-2 flex-wrap">
                    {pendingFiles.map((f, i) => (
                      <div key={i} className="relative group flex items-center gap-1.5 px-2.5 py-1.5 rounded-md border border-border bg-bg-elevated text-sm text-text">
                        <span className="text-base">📄</span>
                        <span className="max-w-[200px] truncate">{f.name}</span>
                        <button className="w-4 h-4 rounded-full bg-danger text-danger-fg text-2xs border-none cursor-pointer opacity-40 group-hover:opacity-100 transition-opacity flex items-center justify-center shrink-0" onClick={() => removeFile(i)}>✕</button>
                      </div>
                    ))}
                  </div>
                )}
                {queuedMessages.length > 0 && (
                  <div className="flex gap-1.5 flex-wrap">
                    {queuedMessages.map(({ msg, idx }) => (
                      <div key={idx} className="flex items-center gap-1.5 px-2.5 py-1 rounded-full bg-warn-subtle border border-warn text-warn text-meta font-medium max-w-[280px] animate-scale-in" title="Queued in pi as a follow-up">
                        <span className="text-2xs opacity-70 shrink-0">{'\u23f3'}</span>
                        <span className="truncate">{msg.content.length > 40 ? msg.content.slice(0, 40) + '…' : msg.content}</span>
                      </div>
                    ))}
                  </div>
                )}
                <textarea ref={inputRef} aria-label="Message input" className={`bg-bg-elevated border border-border rounded-lg px-4 py-3 text-text text-base md:text-sm font-body shadow-inner outline-none min-h-[44px] leading-normal transition focus-ring placeholder:text-muted overflow-hidden ${prefillHint ? 'resize-y max-h-[50vh]' : 'resize-none max-h-[140px]'} ${slotStopping ? 'opacity-40 pointer-events-none' : ''}`} placeholder={slotStopping ? 'Stopping…' : pendingImages.length > 0 ? 'Add a message about the image(s)…' : pendingFiles.length > 0 ? 'Add a message about the file(s)…' : 'Message Pi…'} rows={1} value={input}
                onPaste={handlePaste}
                onDragOver={e => { e.preventDefault(); e.stopPropagation() }}
                onDrop={handleDrop}
                onChange={e => { const val = e.target.value; setInput(val); setCursorPos(e.target.selectionStart ?? 0); if (val.startsWith('/')) setSlashMenuOpen(true); else setSlashMenuOpen(false) }}
                onSelect={e => setCursorPos((e.target as HTMLTextAreaElement).selectionStart ?? 0)}
                onClick={e => setCursorPos((e.target as HTMLTextAreaElement).selectionStart ?? 0)}
                onCompositionStart={() => { (inputRef.current as any).__composing = true }}
                onCompositionEnd={() => { (inputRef.current as any).__composing = true; setTimeout(() => { if (inputRef.current) (inputRef.current as any).__composing = false }, 50) }}
                onKeyDown={e => { if (e.key === 'Tab' && !e.shiftKey && !input.startsWith('/')) { e.preventDefault(); setPathMenuOpen(true); setCursorPos(inputRef.current?.selectionStart ?? 0) } else if (e.key === 'Enter' && !e.shiftKey && !e.defaultPrevented && !e.nativeEvent.isComposing && !(inputRef.current as any)?.__composing) { e.preventDefault(); sendInput() } }}
                onInput={e => { const t = e.target as HTMLTextAreaElement; const cap = prefillHint ? 320 : 140; t.style.height = 'auto'; t.style.height = Math.min(t.scrollHeight, cap) + 'px' }} />
              </div>
              <button type="button" onClick={() => { void runQuickCommand('compact', '/compact') }} disabled={!activeSlot || slotRunning || !!quickAction || slotStopping} className="hidden md:inline-flex h-[44px] items-center rounded-lg border border-border bg-bg-elevated px-2.5 text-2xs text-muted hover:border-accent hover:text-accent disabled:opacity-40" title="压缩当前 session context">{quickAction === 'compact' ? '压缩中…' : 'Compact'}</button>
              <button type="button" onClick={() => { void runQuickCommand('clear', '/clear') }} disabled={!!quickAction || slotStopping} aria-label={clearArmed ? '确认 Clear' : 'Clear'} className={`hidden md:inline-flex h-[44px] items-center rounded-lg border border-danger bg-danger-subtle px-2.5 text-2xs text-danger hover:border-danger disabled:opacity-40${clearArmed ? ' ring-1 ring-danger font-semibold' : ''}`} title={!slotRunning ? '点击即开始新的空 session（旧对话保留在文件中）' : clearArmed ? '再点一次即放弃当前回合并开始新的空 session' : '当前回合正在运行：点击需二次确认才会放弃，第一次点击只是进入确认态'}>{quickAction === 'clear' ? '清理中…' : clearArmed ? '确认 Clear' : 'Clear'}</button>
              <div className="relative hidden md:block">
                <button type="button" onClick={() => setShowQuickModelMenu(value => !value)} disabled={!!quickAction || slotStopping} className="h-[44px] max-w-[180px] truncate rounded-lg border border-border bg-bg-elevated px-2.5 text-2xs text-muted hover:border-accent hover:text-accent disabled:opacity-40" title="切换当前模型">{currentSlot?.model ? `模型 · ${modelDisplay}` : '模型'}</button>
                {showQuickModelMenu && <div className="absolute bottom-full right-0 z-50 mb-2 max-h-72 w-[min(360px,calc(100vw-2rem))] overflow-auto rounded-lg border border-border bg-card p-2 shadow-xl">
                  <div className="mb-1 px-1 text-2xs font-semibold text-muted">当前 Dashboard 可用模型</div>
                  {availableModels.length === 0 && <div className="px-2 py-3 text-xs text-muted">当前没有可用模型。</div>}
                  {availableModels.map(model => {
                    const id = modelFullId(model)
                    const selected = currentSlot?.model === id
                    return <button key={id} type="button" onClick={() => { void selectQuickModel(model) }} className={`flex w-full items-start gap-2 rounded px-2 py-1.5 text-left hover:bg-bg-hover ${selected ? 'bg-accent-subtle' : ''}`}>
                      <span className={`mt-0.5 text-xs ${selected ? 'text-accent' : 'text-muted'}`}>{selected ? '✓' : '○'}</span>
                      <span className="min-w-0 flex-1"><span className="block truncate font-mono text-2xs text-text-strong">{id}</span><span className="block truncate text-2xs text-muted">{modelLabel(model)}{model.contextWindow ? ` · context ${model.contextWindow.toLocaleString()}` : ''}</span></span>
                    </button>
                  })}
                </div>}
              </div>
              {slotRunning
                ? <button
                    className="bg-danger-subtle border border-danger text-danger rounded-lg shrink-0 w-[40px] h-[40px] md:w-auto md:px-5 md:h-[44px] text-sm font-semibold cursor-pointer hover:bg-danger-subtle disabled:opacity-40 disabled:cursor-not-allowed transition font-body flex items-center justify-center"
                    onClick={() => { if (activeSlot) { ;(window as any).webkit?.messageHandlers?.piHaptic?.postMessage({ style: 'warning' }); api.stopChatSlot(activeSlot) } }}
                    disabled={slotStopping}
                  >
                    <span className="md:hidden">■</span><span className="hidden md:inline">{slotStopping ? 'Stopping…' : 'Stop'}</span>
                  </button>
                : <button className="btn-sweep bg-accent text-accent-fg border-none rounded-lg shrink-0 w-[40px] h-[40px] md:w-auto md:px-5 md:h-[44px] text-sm font-semibold cursor-pointer hover:bg-accent-hover hover:shadow-[0_0_20px_var(--accent-glow)] disabled:opacity-40 disabled:cursor-not-allowed transition font-body flex items-center justify-center" onClick={() => sendInput()} disabled={slotStopping}><span className="md:hidden">↑</span><span className="hidden md:inline">Send</span></button>
              }
            </div>
          </div>
            </div>
          </>
        )}
      </div>
      {splitSlot && slots.some(s => s.key === splitSlot) && (
        <SplitPane slotKey={splitSlot} onClose={() => setSplitSlot(null)} onFileOpen={handleFileOpen} />
      )}
      {activeSlot && (
        <div className="hidden md:flex flex-col items-center gap-2 shrink-0 w-11 pt-3 pb-3 border-l border-border bg-bg">
          <div className="relative">
            <button
              type="button"
              onClick={() => setShowQuickPrompts(v => !v)}
              disabled={!!quickAction || slotRunning || slotStopping}
              className="flex w-8 h-8 items-center justify-center rounded-md bg-transparent border-none text-muted cursor-pointer hover:text-accent hover:bg-bg-hover disabled:opacity-40 disabled:cursor-not-allowed transition-colors"
              title="快捷短语：一键发送常用的长指令（交接存档、收尾提交、验收检查等）"
              aria-label="快捷短语"
            >
              {quickAction === 'handoff'
                ? <span className="text-xs animate-pulse">…</span>
                : <span className="text-base leading-none">⚡</span>
              }
            </button>
            {showQuickPrompts && (
              <>
                <div className="fixed inset-0 z-40" onClick={() => setShowQuickPrompts(false)} />
                <div className="absolute right-full top-0 mr-2 z-50 w-60 bg-card border border-border rounded-lg shadow-lg py-1">
                  <div className="px-3 py-1.5 text-2xs text-muted font-semibold uppercase tracking-wider">快捷短语</div>
                  {QUICK_PROMPTS.map(p => (
                    <button
                      key={p.id}
                      type="button"
                      className="w-full text-left px-3 py-2 text-body-s text-text hover:bg-bg-hover cursor-pointer bg-transparent border-none"
                      title={p.text}
                      onClick={() => { setShowQuickPrompts(false); void sendQuickPrompt(p.text) }}
                    >
                      {p.label}
                    </button>
                  ))}
                </div>
              </>
            )}
          </div>
        </div>
      )}
      {panel.isOpen && (
        <ErrorBoundary key={`panel:${panel.filePath}`} fallback={<div className="flex-[0_0_40%] border-l border-border bg-bg flex flex-col items-center justify-center gap-3 p-6 text-center"><div className="text-sm text-danger">文件渲染失败</div><div className="max-w-full truncate text-xs text-muted" title={panel.filePath}>{panel.filePath}</div><div className="flex items-center gap-2"><a href={`/api/local-file/download?path=${encodeURIComponent(panel.filePath)}`} download className="rounded border border-accent px-3 py-1 text-xs text-accent no-underline hover:bg-accent hover:text-accent-fg">下载原文件</a><button type="button" onClick={() => window.location.reload()} className="rounded border border-border px-3 py-1 text-xs text-muted hover:border-accent hover:text-accent">重新加载</button><button type="button" onClick={requestPanelClose} className="rounded border border-border px-3 py-1 text-xs text-muted hover:border-accent hover:text-accent">关闭</button></div></div>}>
          <Suspense fallback={<div className="flex-[0_0_40%] border-l border-border bg-bg flex items-center justify-center"><span className="text-muted text-sm">Loading…</span></div>}>
            <DocumentPanel filePath={panel.filePath} content={panel.content} onContentChange={handleContentChange} onSave={handleFileSave} onClose={requestPanelClose} closeArmed={panelCloseConfirm.armed} dirty={panel.dirty} versions={panel.versions} selectedVersion={panel.selectedVersion} conflictContent={panel.conflictContent} onSelectVersion={panel.selectVersion} onResolveConflict={panel.resolveConflict} diffMode={panel.diffMode} onToggleDiff={panel.toggleDiffMode} comments={panel.comments} onAddComment={handleAddComment} onEditComment={handleEditComment} onDeleteComment={handleDeleteComment} onReviewComments={handleReviewComments} />
          </Suspense>
        </ErrorBoundary>
      )}
      {documentPreview && (
        <ErrorBoundary key={`preview:${documentPreview.filePath}`}>
          <DocumentPreviewModal
            filePath={documentPreview.filePath}
            content={documentPreview.content}
            loading={documentPreview.loading}
            error={documentPreview.error}
            onClose={() => setDocumentPreview(null)}
            comments={previewComments.comments}
            onAddComment={previewComments.addComment}
            onEditComment={previewComments.editComment}
            onDeleteComment={previewComments.deleteComment}
            onReviewComments={handlePreviewReview}
          />
        </ErrorBoundary>
      )}
      {reviewDraft && (
        <ErrorBoundary key={`review:${reviewDraft.label}`}>
          <ReviewCommentsDialog
            target={reviewDraft.label}
            items={reviewDraft.items}
            language={voiceSettings.sttLanguage}
            intro={reviewDraft.intro}
            onCancel={() => setReviewDraft(null)}
            onSend={handleReviewSend}
          />
        </ErrorBoundary>
      )}
      {quoteSelection.selection && !commentTarget && (
        <SelectionQuoteMenu
          target={quoteSelection.selection}
          onQuote={addQuote}
          onComment={target => setCommentTarget(target)}
        />
      )}
      {commentTarget && (
        <QuoteCommentPopover
          target={commentTarget}
          language={voiceSettings.sttLanguage}
          onSave={addChatComment}
          onCancel={() => { setCommentTarget(null); quoteSelection.clear() }}
        />
      )}
      <ExtensionUiModal />
      <ToolApprovalModal />
    </div>
  )
}

