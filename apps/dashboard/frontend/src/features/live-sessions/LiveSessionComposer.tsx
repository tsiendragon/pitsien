import { useCallback, useEffect, useMemo, useRef, useState, type ClipboardEvent, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { LIVE_SESSION_MAX_IMAGES, type LiveSessionImage, type LiveSessionModelOption, type LiveSessionStatus } from '@shared/live-sessions'
import { buildQuoteReplyMessage, selectionLabel, type QuotedText } from '../../utils/reviewComments'
import { LIVE_SESSION_SLASH_MENU, LIVE_SESSION_TUI_ONLY, type LiveSessionSlashItem } from './liveSessionCommands'
import { MaterialIcon } from '../../components/MaterialIcon'
import { LineIcon } from '../../components/LineIcon'
import { loadTtsSettings, subscribeTtsSettings } from '../voice/ttsSettings'
import { appendVoiceTranscript, useVoiceInput } from '../voice/useVoiceInput'
import { clipboardFiles, pastedFileRef, splitFilesByKind } from '../../utils/clipboardFiles'
import { resolveFileRef, uploadAttachedFiles, withAttachedFile, type AttachedFile } from '../../utils/attachmentIntake'
import { formatBytes, imageBudgetForCount, prepareImageForAttach, type PreparedImage } from '../../utils/imageResize'

export interface LiveSessionActivity {
  label: string
  tone: 'muted' | 'accent' | 'ok' | 'danger'
  thinkingStartedAt?: number
}

interface LiveSessionComposerProps {
  status: LiveSessionStatus
  activity?: LiveSessionActivity
  /** Rendered on the right of the activity row (running-command chips). Keeps the row visible while present. */
  activityExtra?: ReactNode
  disabled?: boolean
  models?: LiveSessionModelOption[]
  currentModel?: { provider: string; id: string }
  modelsLoading?: boolean
  onLoadModels?: () => Promise<void>
  onSelectModel?: (model: LiveSessionModelOption) => Promise<void>
  /** Workspace cwd — used to resolve a pasted file name/path into a real file. */
  cwd?: string
  /** Owning live session id — keeps an unsent draft scoped to one session. */
  sessionKey?: string
  /** Thinking level (effort) the session currently runs at, e.g. `medium`. */
  currentThinkingLevel?: string
  /** Change the session's thinking level (effort) — pi's `/effort` command. */
  onSelectThinkingLevel?: (level: string) => Promise<void>
  /** Interrupt the running turn (claims the lease first). Omit to hide the control. */
  onInterrupt?: () => void
  /** An interrupt is in flight. */
  interrupting?: boolean
  onSubmit: (text: string, deliverAs?: 'steer' | 'followUp', images?: LiveSessionImage[]) => Promise<void>
  restoreDraft?: { id: string; text: string }
  onRestoreDraftApplied?: (id: string) => void
  onDraftStateChange?: (hasDraft: boolean) => void
  /** Quoted sentences from the transcript, sent together with the next message. */
  quotes?: QuotedText[]
  onRemoveQuote?: (id: string) => void
  onClearQuotes?: () => void
}

type PendingImage = LiveSessionImage & PreparedImage

/**
 * How a message sent while Pi is already working is delivered.
 *
 * `steer` interrupts the current turn and takes effect after the next tool call, which is what
 * people almost always mean — stopping a wrong direction early is cheaper than waiting it out.
 * `followUp` queues the message until the turn ends; it stays one click away in the picker.
 */
const DEFAULT_DELIVER_AS: 'steer' | 'followUp' = 'steer'

/** Downscale oversized pastes instead of rejecting them (see utils/imageResize). */
async function readImage(file: File, budgetBytes: number): Promise<PendingImage> {
  const prepared = await prepareImageForAttach(file, budgetBytes)
  return { type: 'image', ...prepared }
}

interface ComposerDraft {
  text: string
  images: PendingImage[]
  files: AttachedFile[]
  deliverAs: 'steer' | 'followUp'
}

function formatElapsed(milliseconds: number): string {
  const totalSeconds = Math.max(0, Math.floor(milliseconds / 1_000))
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = String(totalSeconds % 60).padStart(2, '0')
  return `${minutes}:${seconds}`
}

function ThinkingElapsed({ startedAt }: { startedAt?: number }) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (startedAt === undefined) return undefined
    const timer = setInterval(() => setNow(Date.now()), 1_000)
    return () => clearInterval(timer)
  }, [startedAt])
  return startedAt === undefined ? null : <span className="font-mono text-2xs text-muted">· {formatElapsed(now - startedAt)}</span>
}

function activityTextClass(tone: LiveSessionActivity['tone']): string {
  if (tone === 'danger') return 'text-danger'
  if (tone === 'accent') return 'text-accent'
  if (tone === 'ok') return 'text-ok'
  return 'text-muted'
}

/** Compact context size for the model picker: 1M / 262K / 128K. */
function formatContextWindow(tokens: number): string {
  if (tokens >= 1_000_000) {
    const millions = tokens / 1_000_000
    return `${Number.isInteger(millions) ? millions : millions.toFixed(1)}M`
  }
  if (tokens >= 1_000) return `${Math.round(tokens / 1_000)}K`
  return String(tokens)
}

function AgentActivityBar({ activity, extra }: { activity?: LiveSessionActivity; extra?: ReactNode }) {
  const idle = !activity || activity.label === '等待输入'
  if (idle && !extra) return null
  if (idle) return <div className="flex min-h-7 items-center gap-2 bg-card px-3 py-1 text-2xs">{extra}</div>
  const reconnecting = activity.label === '重连中'
  const compacting = activity.label === '压缩上下文'
  return (
    <div className="flex min-h-7 items-center gap-2 bg-card px-3 py-1 text-2xs">
      <div className={`flex items-center gap-2 ${extra ? 'shrink-0' : 'min-w-0'} ${activityTextClass(activity.tone)}`} role="status" aria-live="polite" aria-label={`Agent 状态：${activity.label}`}>
        {reconnecting
          ? <span aria-hidden="true">◐</span>
          : compacting
            ? <MaterialIcon name="sync" spin className="h-3.5 w-3.5 shrink-0" />
            : <span className="typing-dots shrink-0" aria-hidden="true"><span /><span /><span /></span>}
        <span className={extra ? 'whitespace-nowrap' : 'min-w-0 truncate'}>{activity.label}</span>
        {activity.label === '思考中' && <ThinkingElapsed startedAt={activity.thinkingStartedAt} />}
      </div>
      {extra && <><span className="h-4 w-px shrink-0 bg-border" aria-hidden="true" />{extra}</>}
    </div>
  )
}

export default function LiveSessionComposer({ status, activity, activityExtra, disabled, models = [], currentModel, modelsLoading = false, onLoadModels, onSelectModel, cwd, sessionKey, currentThinkingLevel, onSelectThinkingLevel, onInterrupt, interrupting = false, onSubmit, restoreDraft, onRestoreDraftApplied, onDraftStateChange, quotes, onRemoveQuote, onClearQuotes }: LiveSessionComposerProps) {
  const [text, setText] = useState('')
  const [pendingImages, setPendingImages] = useState<PendingImage[]>([])
  const [pendingFiles, setPendingFiles] = useState<AttachedFile[]>([])
  const [imageError, setImageError] = useState<string>()
  const [fileError, setFileError] = useState<string>()
  const [uploadingFiles, setUploadingFiles] = useState(false)
  const [deliverAs, setDeliverAs] = useState<'steer' | 'followUp'>(DEFAULT_DELIVER_AS)
  const [sending, setSending] = useState(false)
  /** Guards the async gap while dictation is flushed, so one click sends only once. */
  const sendingRef = useRef(false)
  const [expanded, setExpanded] = useState(false)
  const [resizingImages, setResizingImages] = useState(false)
  const [modelOpen, setModelOpen] = useState(false)
  const [effortOpen, setEffortOpen] = useState(false)
  const [modelQuery, setModelQuery] = useState('')
  const [modelCursor, setModelCursor] = useState(0)
  const [action, setAction] = useState<'model' | 'effort' | undefined>()
  const [slashDismissed, setSlashDismissed] = useState(false)
  const [slashSelected, setSlashSelected] = useState(0)
  const inputRef = useRef<HTMLTextAreaElement>(null)
  const fileInputRef = useRef<HTMLInputElement>(null)
  const selectedModelRef = useRef<HTMLButtonElement>(null)

  // Per-session draft: the composer is reused across live sessions, so an unsent
  // draft must be stashed under the previous session and restored for the next one.
  const draftsRef = useRef<Map<string, ComposerDraft>>(new Map())
  const activeDraftRef = useRef<ComposerDraft>({ text: '', images: [], files: [], deliverAs: DEFAULT_DELIVER_AS })
  const composerKeyRef = useRef(sessionKey)
  useEffect(() => {
    activeDraftRef.current = { text, images: pendingImages, files: pendingFiles, deliverAs }
  })
  useEffect(() => {
    const previousKey = composerKeyRef.current
    if (!sessionKey || sessionKey === previousKey) return
    if (previousKey) draftsRef.current.set(previousKey, activeDraftRef.current)
    const saved = draftsRef.current.get(sessionKey)
    setText(saved?.text ?? '')
    setPendingImages(saved?.images ?? [])
    setPendingFiles(saved?.files ?? [])
    setDeliverAs(saved?.deliverAs ?? DEFAULT_DELIVER_AS)
    setImageError(undefined)
    setFileError(undefined)
    setSlashDismissed(false)
    composerKeyRef.current = sessionKey
  }, [sessionKey])
  useEffect(() => {
    if (!restoreDraft) return
    setText(restoreDraft.text)
    setPendingImages([])
    setPendingFiles([])
    setDeliverAs(DEFAULT_DELIVER_AS)
    setImageError(undefined)
    setFileError(undefined)
    setSlashDismissed(true)
    requestAnimationFrame(() => {
      const input = inputRef.current
      input?.focus()
      input?.setSelectionRange(restoreDraft.text.length, restoreDraft.text.length)
    })
    onRestoreDraftApplied?.(restoreDraft.id)
  }, [restoreDraft, onRestoreDraftApplied])
  useEffect(() => {
    onDraftStateChange?.(!!text.trim() || pendingImages.length > 0 || pendingFiles.length > 0)
  }, [text, pendingImages.length, pendingFiles.length, onDraftStateChange])

  // Voice input (speech-to-text). Language follows Settings → Voice unless set.
  const [voiceSettings, setVoiceSettings] = useState(loadTtsSettings)
  useEffect(() => subscribeTtsSettings(() => setVoiceSettings(loadTtsSettings())), [])
  const voiceInput = useVoiceInput({
    language: voiceSettings.sttLanguage,
    onTranscript: text => { setText(current => appendVoiceTranscript(current, text)); setSlashDismissed(false) },
  })

  const intakeImages = (files: File[]): void => {
    if (files.length === 0) return
    const room = LIVE_SESSION_MAX_IMAGES - pendingImages.length
    if (room <= 0) {
      setImageError(`最多同时发送 ${LIVE_SESSION_MAX_IMAGES} 张图片`)
      return
    }
    const incoming = files.slice(0, room)
    const budget = imageBudgetForCount(pendingImages.length + incoming.length)
    setResizingImages(true)
    void Promise.all(incoming.map(file => readImage(file, budget))).then(images => {
      setImageError(undefined)
      setPendingImages(previous => [...previous, ...images].slice(0, LIVE_SESSION_MAX_IMAGES))
    }).catch(error => setImageError(error instanceof Error ? error.message : '图片读取失败'))
      .finally(() => setResizingImages(false))
  }

  /**
   * Upload files to the dashboard host so the message can carry their paths.
   * Files cannot ride along inside the live-session protocol — only paths can.
   */
  const intakeFiles = (files: File[]): void => {
    if (files.length === 0) return
    setUploadingFiles(true)
    void uploadAttachedFiles(files)
      .then(attached => {
        setFileError(undefined)
        setPendingFiles(previous => attached.reduce(withAttachedFile, previous))
      })
      .catch(() => setFileError('文件上传失败，请重试，或把文件拖到输入框。'))
      .finally(() => setUploadingFiles(false))
  }

  const intakeCandidateFiles = (files: File[]): void => {
    const { images, documents } = splitFilesByKind(files)
    intakeImages(images)
    intakeFiles(documents)
  }

  /** Restore the text the browser would have pasted when nothing resolved. */
  const insertPastedText = (value: string, start: number, end: number): void => {
    if (!value) return
    setText(previous => previous.slice(0, start) + value + previous.slice(end))
    const caret = start + value.length
    requestAnimationFrame(() => {
      const el = inputRef.current
      if (el) el.setSelectionRange(caret, caret)
    })
  }

  const handlePaste = (event: ClipboardEvent<HTMLTextAreaElement>): void => {
    const data = event.clipboardData
    const pastedFiles = clipboardFiles(data)
    if (pastedFiles.length > 0) {
      event.preventDefault()
      intakeCandidateFiles(pastedFiles)
      return
    }

    // Some platforms (macOS browsers most notably) put a copied file on the
    // clipboard as text only — a `file://` URL or the bare file name. Attach it
    // when it exists on the host; otherwise paste the text and say why.
    const pastedText = data.getData('text/plain') ?? ''
    const candidate = pastedFileRef({ uriList: data.getData('text/uri-list'), text: pastedText })
    if (!candidate) return

    const start = inputRef.current?.selectionStart ?? 0
    const end = inputRef.current?.selectionEnd ?? start
    event.preventDefault()
    void resolveFileRef(candidate, cwd).then(resolved => {
      if (resolved) {
        setFileError(undefined)
        setPendingFiles(previous => withAttachedFile(previous, resolved))
        return
      }
      insertPastedText(pastedText.trim() ? pastedText : candidate, start, end)
      const name = candidate.split('/').pop() || candidate
      setFileError(`没能把「${name}」当作附件：剪贴板里只有一个文件名，Pi 所在主机上找不到它。粘路径文字不受影响；想把文件当附件请拖进输入框，或用 📎 选择文件。`)
    })
  }

  const isFileDrag = (event: React.DragEvent): boolean => Array.from(event.dataTransfer.types).includes('Files')
  const handleDragOver = (event: React.DragEvent): void => {
    if (!isFileDrag(event) || disabled) return
    event.preventDefault()
    event.dataTransfer.dropEffect = 'copy'
  }
  const handleDrop = (event: React.DragEvent): void => {
    if (!isFileDrag(event) || disabled) return
    event.preventDefault()
    intakeCandidateFiles(Array.from(event.dataTransfer.files))
  }

  // 正在听写时也算有内容可发：点发送=结束录音并把最后一句一起发出去。
  const voicePending = voiceInput.listening || voiceInput.transcribing

  /**
   * Stop recording and carry the words still being transcribed into this send.
   */
  const submit = async (): Promise<void> => {
    if (sending || disabled || sendingRef.current) return
    sendingRef.current = true
    // Snapshot the draft this send started from, so text typed while dictation is flushed survives.
    const startedText = text
    try {
      // 点发送就结束听写：麦克风立刻关掉，等最后一句识别回来一起发，避免把话尾截掉。
      // 没在听写时不做任何 await，普通发送仍然是同步的。
      const dictated = voicePending
        ? await voiceInput.stopAndFlush()
        : ''
      const draft = dictated ? appendVoiceTranscript(startedText, dictated) : startedText
      const filePrefix = pendingFiles.map(file => file.path).join('\n')
      const quotePrefix = buildQuoteReplyMessage(quotes ?? [])
      const typed = [filePrefix, quotePrefix, draft.trim()].filter(Boolean).join('\n\n')
      const value = typed || (pendingImages.length > 0 ? '请分析这张图片。' : '')
      if (!value) return
      const images = pendingImages.map(image => ({ type: image.type, data: image.data, mimeType: image.mimeType }))
      setSending(true)
      let delivered = false
      try {
        if (images.length > 0) await onSubmit(value, status === 'running' ? deliverAs : undefined, images)
        else await onSubmit(value, status === 'running' ? deliverAs : undefined)
        delivered = true
        setText('')
        setPendingImages([])
        setPendingFiles([])
        onClearQuotes?.()
        setImageError(undefined)
        setFileError(undefined)
      } catch {
        // The page keeps the detailed error.
      } finally {
        setSending(false)
        // A rejected send must not swallow dictated words: put them back so the user can retry.
        // appendVoiceTranscript keeps whatever the user typed in the meantime.
        if (!delivered && dictated) setText(current => appendVoiceTranscript(current, dictated))
      }
    } finally {
      sendingRef.current = false
    }
  }

  const toggleModels = async (): Promise<void> => {
    if (action || disabled) return
    const next = !modelOpen
    setModelOpen(next)
    setEffortOpen(false)
    if (next && onLoadModels) {
      setAction('model')
      try { await onLoadModels() } catch {
        // The parent operation reports the actionable error in the session banner.
      } finally { setAction(undefined) }
    }
  }

  // 思考强度单独一个按钮：档位来自模型列表，没加载过就先加载一次。
  const toggleEffort = async (): Promise<void> => {
    if (action || disabled) return
    const next = !effortOpen
    setEffortOpen(next)
    setModelOpen(false)
    if (next && models.length === 0 && onLoadModels) {
      setAction('model')
      try { await onLoadModels() } catch {
        // The parent operation reports the actionable error in the session banner.
      } finally { setAction(undefined) }
    }
  }

  const chooseEffort = (level: string): void => {
    setEffortOpen(false)
    if (level === currentThinkingLevel || !onSelectThinkingLevel) return
    setAction('effort')
    void onSelectThinkingLevel(level).finally(() => setAction(undefined))
  }

  // Thinking levels (effort) the current model can run at; empty hides the row.
  const effortLevels = useMemo(() => {
    const option = models.find(model => model.provider === currentModel?.provider && model.id === currentModel?.id)
    return option?.thinkingLevels ?? []
  }, [models, currentModel])

  // Model picker: filterable, provider-grouped, and drivable from the keyboard.
  const pickerModels = useMemo(() => {
    const needle = modelQuery.trim().toLowerCase()
    if (!needle) return models
    return models.filter(model => `${model.provider}/${model.id} ${model.name}`.toLowerCase().includes(needle))
  }, [models, modelQuery])

  const pickerGroups = useMemo(() => {
    const groups = new Map<string, { model: LiveSessionModelOption; index: number }[]>()
    pickerModels.forEach((model, index) => {
      const bucket = groups.get(model.provider) ?? []
      bucket.push({ model, index })
      groups.set(model.provider, bucket)
    })
    return [...groups.entries()]
  }, [pickerModels])

  const chooseModel = (model: LiveSessionModelOption): void => {
    setModelOpen(false)
    if (!onSelectModel) return
    setAction('model')
    void onSelectModel(model).finally(() => setAction(undefined))
  }

  // Opening the picker starts a fresh search and puts the cursor on the model in use.
  useEffect(() => {
    if (!modelOpen) return
    setModelQuery('')
    const index = models.findIndex(model => model.provider === currentModel?.provider && model.id === currentModel?.id)
    setModelCursor(index >= 0 ? index : 0)
    const frame = requestAnimationFrame(() => {
      // jsdom has no scrollIntoView; a real browser does.
      const node = selectedModelRef.current
      if (node && typeof node.scrollIntoView === 'function') node.scrollIntoView({ block: 'nearest' })
    })
    return () => cancelAnimationFrame(frame)
    // Reopening resets the picker; the model list arriving mid-open must not.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [modelOpen])

  const slashQuery = useMemo(() => {
    const match = text.match(/^\/([a-z-]*)$/)
    return match ? (match[1] ?? '') : null
  }, [text])

  const slashMatches = useMemo(() => {
    if (slashQuery === null) return []
    return LIVE_SESSION_SLASH_MENU.filter(item => item.command.slice(1).startsWith(slashQuery))
  }, [slashQuery])

  const slashTuiMatches = useMemo(() => {
    if (slashQuery === null) return []
    return LIVE_SESSION_TUI_ONLY.filter(item => item.command.slice(1).startsWith(slashQuery))
  }, [slashQuery])

  const slashVisible = slashQuery !== null && !slashDismissed && (slashMatches.length > 0 || slashTuiMatches.length > 0)

  useEffect(() => { setSlashSelected(0) }, [slashQuery])

  const applySlashSelect = useCallback((item: LiveSessionSlashItem) => {
    setText(item.insert)
    setSlashDismissed(true)
    requestAnimationFrame(() => {
      const el = inputRef.current
      if (el) { el.focus(); const end = el.value.length; el.setSelectionRange(end, end) }
    })
  }, [])

  useEffect(() => {
    if (!slashVisible) return
    const onKey = (event: KeyboardEvent) => {
      if (slashMatches.length > 0) {
        if (event.key === 'ArrowDown') { event.preventDefault(); setSlashSelected(i => (i + 1) % slashMatches.length); return }
        if (event.key === 'ArrowUp') { event.preventDefault(); setSlashSelected(i => (i - 1 + slashMatches.length) % slashMatches.length); return }
        if (event.key === 'Enter' || event.key === 'Tab') { event.preventDefault(); applySlashSelect(slashMatches[slashSelected >= slashMatches.length ? 0 : slashSelected]); return }
      }
      if (event.key === 'Escape') { event.preventDefault(); setSlashDismissed(true); inputRef.current?.focus() }
    }
    document.addEventListener('keydown', onKey, true)
    return () => document.removeEventListener('keydown', onKey, true)
  }, [slashVisible, slashMatches, slashSelected, applySlashSelect])

  return (
    <>
      <AgentActivityBar activity={activity} extra={activityExtra} />
      <div className="border-t border-border bg-card p-2" onDragOver={handleDragOver} onDrop={handleDrop}>
        {(quotes?.length ?? 0) > 0 && <div className="mb-2 flex flex-wrap gap-2" aria-label="待发送引用">
          {(quotes ?? []).map(quote => <div key={quote.id} className="flex min-w-0 items-center gap-1.5 rounded-md border border-accent/40 bg-accent-subtle px-2 py-1 text-2xs text-text">
            <span aria-hidden="true">↩</span>
            <span className="max-w-72 truncate" title={quote.text}>{quote.text}</span>
            <span className="shrink-0 text-muted">{selectionLabel(quote.role)}</span>
            <button type="button" onClick={() => onRemoveQuote?.(quote.id)} className="flex h-4 w-4 shrink-0 items-center justify-center rounded-full border-none bg-danger text-2xs text-danger-fg opacity-60 transition-opacity hover:opacity-100" aria-label={`移除引用：${quote.text.slice(0, 24)}`}>×</button>
          </div>)}
        </div>}
        {pendingFiles.length > 0 && <div className="mb-2 flex flex-wrap gap-2" aria-label="待发送文件">
          {pendingFiles.map((file, index) => <div key={`${file.path}-${index}`} className="group flex items-center gap-1.5 rounded-md border border-border bg-bg px-2 py-1 text-2xs text-text">
            <span aria-hidden="true">📄</span>
            <span className="max-w-52 truncate" title={file.path}>{file.name}</span>
            <button type="button" onClick={() => setPendingFiles(previous => previous.filter((_, itemIndex) => itemIndex !== index))} className="flex h-4 w-4 shrink-0 items-center justify-center rounded-full border-none bg-danger text-2xs text-danger-fg opacity-60 transition-opacity hover:opacity-100" aria-label={`移除文件 ${file.name}`}>×</button>
          </div>)}
        </div>}
        {uploadingFiles && <div className="mb-2 text-2xs text-muted" role="status">文件上传中…</div>}
        {fileError && <div className="mb-2 text-2xs text-danger" role="alert">{fileError}</div>}
        {pendingImages.length > 0 && <div className="mb-2 flex flex-wrap gap-2" aria-label="待发送图片">
          {pendingImages.map((image, index) => <div key={`${image.mimeType}-${index}`} className="group relative">
            <img src={image.preview} alt={`待发送图片 ${index + 1}`} className="h-16 max-w-28 rounded-md border border-border object-cover" />
            {image.resized && <span className="absolute bottom-0.5 left-0.5 rounded bg-black/60 px-1 text-2xs text-white" title={`原图 ${formatBytes(image.originalBytes ?? 0)} 过大，已自动压缩到 ${image.width}×${image.height}（约 ${formatBytes(Math.round((image.bytes ?? 0) * 0.75))}）`}>已压缩</span>}
            <button type="button" onClick={() => setPendingImages(previous => previous.filter((_, itemIndex) => itemIndex !== index))} className="absolute -right-1.5 -top-1.5 flex h-5 w-5 items-center justify-center rounded-full border-none bg-danger text-2xs text-danger-fg opacity-60 transition-opacity hover:opacity-100" aria-label={`移除第 ${index + 1} 张图片`}>×</button>
          </div>)}
        </div>}
        {resizingImages && <div className="mb-2 flex items-center gap-1.5 text-2xs text-muted" role="status"><MaterialIcon name="sync" spin className="h-3.5 w-3.5" />图片过大，正在压缩…</div>}
        {imageError && <div className="mb-2 text-2xs text-danger" role="alert">{imageError}</div>}
        {voiceInput.connecting && <div className="mb-2 flex items-center gap-1.5 text-2xs text-accent" role="status"><MaterialIcon name="sync" spin className="h-3.5 w-3.5" />正在连接实时语音识别…</div>}
        {voiceInput.interimTranscript && <div className="mb-2 text-2xs text-muted" role="status" aria-live="polite">正在识别：{voiceInput.interimTranscript}</div>}
        {voiceInput.transcribing && <div className="mb-2 flex items-center gap-1.5 text-2xs text-accent" role="status"><MaterialIcon name="sync" spin className="h-3.5 w-3.5" />正在确认最终文字…</div>}
        {voiceInput.error && <div className="mb-2 flex items-center gap-2 text-2xs text-danger" role="alert">
          <span className="min-w-0 flex-1">{voiceInput.error}</span>
          <button type="button" onClick={voiceInput.clearError} className="shrink-0 rounded border border-border bg-bg px-1.5 py-0.5 text-muted">关闭</button>
        </div>}
        <div className="group/composer relative flex flex-col rounded-2xl border border-border bg-card shadow-sm transition-[border-color,box-shadow] focus-within:border-accent/50 focus-within:shadow-[0_0_0_4px_var(--accent-subtle)]">
        <textarea
          ref={inputRef}
          value={text}
          onChange={event => { setText(event.target.value); setSlashDismissed(false) }}
          onKeyDown={event => {
            if (event.key === 'Enter' && !event.shiftKey && !event.defaultPrevented && !event.nativeEvent.isComposing) {
              event.preventDefault()
              void submit()
            }
          }}
          disabled={disabled}
          maxLength={128 * 1024}
          rows={1}
          onPaste={handlePaste}
          placeholder={(quotes?.length ?? 0) > 0 ? '针对引用的说明…' : pendingFiles.length > 0 ? '补充文件说明，或直接发送…' : pendingImages.length > 0 ? '补充图片说明，或直接发送…' : '发送到运行中的 Pi…'}
          className="block min-h-11 w-full resize-none border-none bg-transparent px-4 pb-1 pt-3 text-body-s leading-relaxed text-text outline-none [&:focus-visible]:outline-none placeholder:text-muted disabled:opacity-50"
        />
        <button
          type="button"
          onClick={() => setExpanded(true)}
          disabled={disabled}
          aria-label="展开编辑"
          title="在大窗口里编辑"
          className="absolute -top-3 left-3 z-10 flex h-6 w-6 items-center justify-center rounded-full border border-border bg-card text-muted opacity-0 shadow-sm transition hover:text-text focus-visible:opacity-100 group-hover/composer:opacity-100 group-focus-within/composer:opacity-100 disabled:hidden"
        >
          <MaterialIcon name="open_in_full" className="h-3 w-3" />
        </button>
        {expanded && createPortal(
          <div className="fixed inset-0 z-[9998] flex items-center justify-center bg-black/40 p-3" onMouseDown={event => { if (event.target === event.currentTarget) { setExpanded(false); inputRef.current?.focus() } }}>
            <div role="dialog" aria-label="展开编辑" className="flex h-[85vh] w-full max-w-4xl flex-col overflow-hidden rounded-xl border border-border bg-card shadow-2xl">
              <div className="flex items-center justify-between border-b border-border px-3 py-2 text-sm">
                <span className="text-muted">Ctrl/⌘+Enter 发送 · Esc 收起</span>
                <button type="button" aria-label="收起" onClick={() => { setExpanded(false); inputRef.current?.focus() }} className="flex h-8 w-8 items-center justify-center rounded-full text-muted hover:bg-bg-hover hover:text-text"><MaterialIcon name="close" /></button>
              </div>
              <textarea
                autoFocus
                value={text}
                maxLength={128 * 1024}
                onChange={event => { setText(event.target.value); setSlashDismissed(false) }}
                onPaste={handlePaste}
                onKeyDown={event => {
                  if (event.key === 'Escape') { event.preventDefault(); setExpanded(false); inputRef.current?.focus() }
                  else if (event.key === 'Enter' && (event.ctrlKey || event.metaKey) && !event.nativeEvent.isComposing) { event.preventDefault(); setExpanded(false); void submit() }
                }}
                className="flex-1 resize-none border-none bg-bg px-4 py-3 font-mono text-sm leading-6 text-text outline-none"
              />
              <div className="flex justify-end gap-2 border-t border-border px-3 py-2">
                <button type="button" onClick={() => { setExpanded(false); inputRef.current?.focus() }} className="rounded border border-border px-3 py-1.5 text-sm text-text hover:bg-bg-hover">收起</button>
                <button type="button" disabled={sending} onClick={() => { setExpanded(false); void submit() }} className="rounded bg-accent px-3 py-1.5 text-sm text-accent-fg disabled:opacity-40">发送</button>
              </div>
            </div>
          </div>,
          document.body,
        )}
        <div className="flex items-center gap-0.5 px-2 pb-2 pt-1">
        <button
          type="button"
          onClick={() => fileInputRef.current?.click()}
          disabled={disabled || sending || uploadingFiles}
          aria-label="选择文件"
          title="选择文件（会上传到 Pi 所在主机，再把路径发给 Pi）"
          className="flex h-[30px] w-[30px] shrink-0 items-center justify-center rounded-lg border-none transition disabled:opacity-40 bg-transparent text-muted hover:bg-bg-hover hover:text-text"
        >
          {uploadingFiles ? <LineIcon name="refresh" className="h-4 w-4 animate-spin" /> : <LineIcon name="attach" />}
        </button>
        <input
          ref={fileInputRef}
          type="file"
          multiple
          className="hidden"
          onChange={event => {
            intakeCandidateFiles(Array.from(event.target.files ?? []))
            event.target.value = ''
          }}
        />
        <button
          type="button"
          onClick={() => { setSlashDismissed(false); voiceInput.toggle() }}
          disabled={disabled || sending || voiceInput.connecting || voiceInput.transcribing}
          aria-pressed={voiceInput.listening}
          aria-label={voiceInput.listening ? '停止录音并识别' : voiceInput.connecting ? '正在连接语音识别' : voiceInput.transcribing ? '正在确认最终文字' : '开始语音输入'}
          title={voiceInput.supported
            ? (voiceInput.listening ? '正在实时录音…点一下结束并确认文字' : '语音输入：点一下开始实时录音，再点一下结束并确认文字')
            : '当前浏览器不支持实时录音（需要麦克风、AudioContext 和 WebSocket）'}
          className={`flex h-[30px] w-[30px] shrink-0 items-center justify-center rounded-lg border-none transition disabled:opacity-40 ${voiceInput.listening
            ? 'bg-danger text-danger-fg animate-pulse'
            : voiceInput.supported
              ? 'bg-transparent text-muted hover:bg-bg-hover hover:text-text'
              : 'bg-transparent text-muted opacity-50'}`}
        >
          {voiceInput.connecting || voiceInput.transcribing
            ? <LineIcon name="refresh" className="h-4 w-4 animate-spin" />
            : <LineIcon name={voiceInput.listening ? 'stop' : 'mic'} />}
        </button>
        <span className="mx-1.5 h-4 w-px shrink-0 bg-border" aria-hidden="true" />
        {status === 'running' && (
          <select value={deliverAs} onChange={event => setDeliverAs(event.target.value as 'steer' | 'followUp')} className="h-7 rounded-lg border-none bg-transparent px-2 text-2xs text-muted transition hover:bg-bg-hover hover:text-text">
            <option value="followUp">追加</option>
            <option value="steer">插话</option>
          </select>
        )}
        <div className="relative">
          <button type="button" onClick={() => { void toggleModels() }} disabled={sending || !!action || disabled} className="flex h-7 max-w-64 items-center gap-1.5 rounded-lg border-none bg-transparent px-2 text-meta text-muted transition hover:bg-bg-hover hover:text-text disabled:opacity-50" title="切换当前模型">
            <LineIcon name="cpu" className="h-4 w-4" />
            <span className="truncate font-mono text-2xs font-medium text-text">{currentModel ? currentModel.id : '模型'}</span>
            <LineIcon name="chevronDown" className="h-3 w-3" />
          </button>
          {modelOpen && <div className="absolute bottom-full right-0 z-50 mb-3 flex max-h-[min(31rem,72vh)] w-[min(440px,calc(100vw-1.5rem))] flex-col overflow-hidden rounded-2xl border border-border bg-card shadow-[0_16px_50px_rgba(0,0,0,0.22)] animate-scale-in">
            <div className="flex items-center justify-between gap-3 border-b border-border bg-bg-elevated/70 px-3 py-2">
              <div className="flex min-w-0 items-center gap-3">
                <span className="grid h-8 w-8 shrink-0 place-items-center rounded-lg bg-accent-subtle text-accent">
                  <LineIcon name="cpu" className="h-4 w-4" />
                </span>
                <div className="min-w-0">
                  <div className="text-body-s font-semibold text-text-strong">选择模型</div>
                  <div className="truncate text-meta text-muted">当前：{currentModel?.id ?? '尚未选择'}</div>
                </div>
              </div>
              <span className="shrink-0 rounded-full border border-border bg-card px-2 py-0.5 text-2xs font-medium text-muted">{models.length} 个模型</span>
            </div>
            <div className="border-b border-border bg-bg px-3 py-1.5">
              <div className="flex items-center gap-2 rounded-lg border border-border bg-card px-2.5 transition focus-within:border-accent focus-within:ring-4 focus-within:ring-accent/10">
                <LineIcon name="search" className="h-4 w-4 text-muted" />
                <input
                  autoFocus
                  value={modelQuery}
                  onChange={event => { setModelQuery(event.target.value); setModelCursor(0) }}
                  onKeyDown={event => {
                    if (event.key === 'Escape') { event.stopPropagation(); setModelOpen(false); return }
                    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
                      event.preventDefault()
                      if (pickerModels.length === 0) return
                      setModelCursor(current => (current + (event.key === 'ArrowDown' ? 1 : pickerModels.length - 1)) % pickerModels.length)
                      return
                    }
                    if (event.key === 'Enter') {
                      event.preventDefault()
                      const model = pickerModels[modelCursor]
                      if (model) chooseModel(model)
                    }
                  }}
                  placeholder="搜索模型或 Provider…"
                  aria-label="搜索模型"
                  className="min-w-0 flex-1 border-none bg-transparent py-1.5 text-body-s text-text outline-none placeholder:text-muted/70"
                />
                {modelQuery && <button type="button" onClick={() => { setModelQuery(''); setModelCursor(0) }} aria-label="清除搜索" className="grid h-6 w-6 shrink-0 place-items-center rounded-full text-muted hover:bg-bg-hover hover:text-text">
                  <MaterialIcon name="close" className="h-3.5 w-3.5" />
                </button>}
              </div>
            </div>
            <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain p-2">
              {modelsLoading && <div className="flex items-center gap-2 px-3 py-5 text-body-s text-muted"><MaterialIcon name="sync" spin className="h-4 w-4" />读取模型列表…</div>}
              {!modelsLoading && models.length === 0 && <div className="px-3 py-6 text-center"><div className="text-body-s font-medium text-text-strong">当前没有可用模型</div><div className="mt-1 text-meta text-muted">请检查 Pi 的 Provider 配置</div></div>}
              {!modelsLoading && models.length > 0 && pickerModels.length === 0 && <div className="px-3 py-6 text-center"><div className="text-body-s font-medium text-text-strong">没有找到匹配模型</div><div className="mt-1 text-meta text-muted">试试其他关键词，或清除搜索条件</div></div>}
              {!modelsLoading && pickerGroups.map(([provider, items]) => (
                <section key={provider} className="mb-1.5 last:mb-0">
                  <div className="flex items-center gap-2 px-2 pb-1 pt-1.5">
                    <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-accent/70" />
                    <span className="min-w-0 flex-1 truncate text-2xs font-bold tracking-wide text-text-strong">{provider}</span>
                    <span className="rounded-full bg-bg-elevated px-2 py-0.5 text-2xs tabular-nums text-muted">{items.length}</span>
                  </div>
                  <div className="space-y-0.5">
                    {items.map(({ model, index }) => {
                      const selected = currentModel?.provider === model.provider && currentModel.id === model.id
                      return <button
                        key={`${model.provider}/${model.id}`}
                        ref={selected ? selectedModelRef : undefined}
                        type="button"
                        aria-current={selected ? 'true' : undefined}
                        onMouseEnter={() => setModelCursor(index)}
                        onClick={() => chooseModel(model)}
                        title={`${model.provider}/${model.id}`}
                        className={`group flex w-full items-center gap-2.5 rounded-lg border px-2.5 py-1.5 text-left transition-all duration-150 ${selected ? 'border-accent/40 bg-accent-subtle shadow-sm' : index === modelCursor ? 'border-border bg-bg-hover' : 'border-transparent hover:border-border hover:bg-bg-hover'}`}
                      >
                        <span className={`grid h-4 w-4 shrink-0 place-items-center rounded-full border transition-colors ${selected ? 'border-accent bg-accent text-accent-fg' : 'border-border bg-card text-transparent group-hover:border-muted'}`}>
                          <MaterialIcon name="check" className="h-2.5 w-2.5" />
                        </span>
                        <span className="min-w-0 flex-1">
                          <span className="flex min-w-0 items-center gap-2">
                            <span className={`truncate text-body-s font-semibold ${selected ? 'text-accent' : 'text-text-strong'}`}>{model.name}</span>
                            {selected && <span className="shrink-0 rounded-full bg-accent px-1.5 py-0.5 text-[9px] font-semibold leading-none text-accent-fg">当前</span>}
                            {model.thinkingLevels.length > 0 && <span className="shrink-0 rounded border border-border bg-card px-1 py-0.5 text-2xs text-muted" title={`支持的思考档位：${model.thinkingLevels.join(' / ')}`}>思考 {model.thinkingLevels.length} 档</span>}
                          </span>
                          <span className="block truncate font-mono text-meta text-muted">{model.provider}/{model.id}</span>
                        </span>
                        <span className="shrink-0 rounded-md border border-border bg-card px-1.5 py-0.5 font-mono text-2xs tabular-nums text-muted" title={`context ${model.contextWindow.toLocaleString()} tokens`}>{formatContextWindow(model.contextWindow)}</span>
                      </button>
                    })}
                  </div>
                </section>
              ))}
            </div>
            <div className="border-t border-border bg-bg-elevated/60 px-3 py-1.5 text-center text-2xs text-muted">↑ ↓ 浏览 <span className="mx-1 text-border">·</span> Enter 选择 <span className="mx-1 text-border">·</span> Esc 关闭</div>
          </div>}
        </div>
        {onSelectThinkingLevel && <div className="relative">
          <button
            type="button"
            onClick={() => { void toggleEffort() }}
            disabled={sending || !!action || disabled}
            aria-expanded={effortOpen}
            title="切换思考强度（effort）"
            className="flex h-7 items-center gap-1 rounded-lg border-none bg-transparent px-2 text-2xs text-muted transition hover:bg-bg-hover hover:text-text disabled:opacity-50"
          >
            <LineIcon name="bolt" className="h-3.5 w-3.5" />
            <span className="font-mono font-medium text-accent">{currentThinkingLevel ?? '思考强度'}</span>
            <LineIcon name="chevronDown" className="h-3 w-3" />
          </button>
          {effortOpen && <>
            <div className="fixed inset-0 z-40" aria-hidden="true" onClick={() => setEffortOpen(false)} />
            <div role="menu" aria-label="思考强度" onKeyDown={event => { if (event.key === 'Escape') setEffortOpen(false) }} className="absolute bottom-full right-0 z-50 mb-3 w-52 overflow-hidden rounded-xl border border-border bg-card py-1 shadow-[0_16px_50px_rgba(0,0,0,0.22)] animate-scale-in">
              <div className="px-3 pb-1 pt-1.5 text-2xs font-medium text-muted">思考强度 · {currentModel?.id ?? '当前模型'}</div>
              {effortLevels.length === 0
                ? <div className="px-3 py-2 text-meta text-muted">{action === 'model' ? '正在读取模型…' : '当前模型不支持调节思考强度'}</div>
                : effortLevels.map(level => {
                  const active = level === currentThinkingLevel
                  return <button
                    key={level}
                    type="button"
                    role="menuitemradio"
                    aria-checked={active}
                    aria-pressed={active}
                    autoFocus={active}
                    onClick={() => chooseEffort(level)}
                    title={active ? `当前思考强度：${level}` : `把思考强度设为 ${level}`}
                    className={`flex w-full items-center gap-2 border-none px-3 py-1.5 text-left font-mono text-meta transition hover:bg-bg-hover ${active ? 'bg-accent-subtle text-accent' : 'bg-transparent text-text'}`}
                  >
                    <span className="flex-1">{level}</span>
                    {active && <LineIcon name="check" className="h-3.5 w-3.5" />}
                  </button>
                })}
            </div>
          </>}
        </div>}
        <span className="min-w-0 flex-1" />
        <span className="mr-2 hidden shrink-0 text-2xs text-muted/70 sm:inline">Enter 发送 · Shift+Enter 换行</span>
        {/* Interrupt lives next to send: it is the one control you reach for while
            the agent is working, and it used to be two clicks away in the header. */}
        {status === 'running' && onInterrupt && (
          <button
            type="button"
            onClick={() => onInterrupt()}
            disabled={interrupting}
            aria-label="中止当前回合"
            title="中止当前回合：Pi 会停下来，已完成的步骤保留（不是可恢复的暂停）"
            className="flex h-[30px] shrink-0 items-center gap-1.5 rounded-[9px] border border-danger/40 bg-card px-3 text-meta font-medium text-danger transition hover:bg-danger-subtle disabled:opacity-50"
          >
            {interrupting ? <LineIcon name="refresh" className="h-3.5 w-3.5 animate-spin" /> : <LineIcon name="stop" className="h-3 w-3 fill-current stroke-none" />}
            <span className="hidden sm:inline">{interrupting ? '中止中…' : '中止'}</span>
          </button>
        )}
        <button type="button" onClick={() => void submit()} disabled={(!text.trim() && !voicePending && pendingImages.length === 0 && pendingFiles.length === 0 && (quotes?.length ?? 0) === 0) || sending || !!action || disabled} aria-label="发送" title={voicePending ? '发送（会先结束语音输入）' : '发送（Enter）'} className="ml-1.5 flex h-[30px] w-[30px] shrink-0 items-center justify-center rounded-[9px] border-none bg-accent text-accent-fg transition hover:bg-accent-hover disabled:opacity-40">
          {sending ? <LineIcon name="refresh" className="h-4 w-4 animate-spin" /> : <LineIcon name="sendUp" />}
        </button>
        </div>
        </div>
      </div>
      {slashVisible && inputRef.current && createPortal((() => {
        const rect = inputRef.current!.getBoundingClientRect()
        const rows = slashMatches.length + slashTuiMatches.length
        const menuHeight = Math.min(rows * 38 + 8, 400)
        const top = rect.top - menuHeight - 4 > 0 ? rect.top - menuHeight - 4 : rect.bottom + 4
        return (
          <div className="fixed z-[9999] overflow-y-auto rounded-lg border border-border bg-card py-1 shadow-lg animate-slide-up" style={{ top, left: rect.left, width: Math.min(rect.width, 440), maxHeight: 400 }}>
            {slashMatches.map((item, index) => (
              <button key={item.command} type="button" onMouseEnter={() => setSlashSelected(index)} onMouseDown={event => { event.preventDefault(); applySlashSelect(item) }} className={`flex w-full items-center gap-2 px-3 py-1.5 text-left ${index === slashSelected ? 'bg-accent-subtle' : 'hover:bg-bg-hover'}`}>
                <span className="shrink-0 font-mono text-body-s font-semibold text-accent">{item.command}</span>
                <span className="min-w-0 flex-1 truncate text-meta text-text">{item.description}</span>
                {item.kind === 'lease' && <span className="shrink-0 rounded-full bg-warn-subtle px-1.5 py-0.5 text-2xs font-semibold text-warn">需控制</span>}
              </button>
            ))}
            {slashTuiMatches.length > 0 && slashMatches.length > 0 && <div className="my-1 border-t border-border" />}
            {slashTuiMatches.map(item => (
              <div key={item.command} className="flex items-center gap-2 px-3 py-1.5 opacity-60">
                <span className="shrink-0 font-mono text-body-s font-semibold text-muted">{item.command}</span>
                <span className="min-w-0 flex-1 truncate text-meta text-muted">{item.description}</span>
                <span className="shrink-0 rounded-full bg-bg-elevated px-1.5 py-0.5 text-2xs font-semibold text-muted">仅 TUI</span>
              </div>
            ))}
          </div>
        )
      })(), document.body)}
    </>
  )
}
