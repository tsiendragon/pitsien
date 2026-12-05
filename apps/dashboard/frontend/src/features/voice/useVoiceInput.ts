import { useCallback, useEffect, useRef, useState } from 'react'
import { normalizeAsrLanguage } from '@shared/asr.js'

const REALTIME_PATH = '/api/asr/realtime'
const REALTIME_SAMPLE_RATE = 16_000
const CONNECT_TIMEOUT_MS = 15_000
/** How long a send waits for the final transcript after asking the service to finish. */
const FLUSH_TIMEOUT_MS = 4_000
/** How long a manual stop waits for `finished` before keeping what the user already saw. */
const FINISH_TIMEOUT_MS = 10_000

interface RealtimeCapture {
  socket?: WebSocket
  stream?: MediaStream
  context?: AudioContext
  source?: MediaStreamAudioSourceNode
  processor?: ScriptProcessorNode
  ready: boolean
  finishRequested: boolean
  finished: boolean
  cancelled: boolean
  hasTranscript: boolean
  hasError: boolean
  /** Latest uncommitted preview; survives errors, closes and timeouts so the draft can keep it. */
  visibleInterim: string
  /** Bounds a manual finish when the service never confirms it. */
  finishTimer?: ReturnType<typeof setTimeout>
  /** Set while a send waits for the last dictated words; final segments land here, not in the draft. */
  flush?: { texts: string[]; settle: (text: string) => void }
  resolveReady?: () => void
  rejectReady?: (error: Error) => void
}

/** Hand back whatever the flush collected so the caller can send it; safe to call twice. */
function settleFlush(capture: RealtimeCapture): void {
  const flush = capture.flush
  if (!flush) return
  capture.flush = undefined
  flush.settle(flush.texts.join(' '))
}

/**
 * Take the provisional tail — the words the user can see but the service never finalized.
 * Only the preview in flight is taken: a completed segment clears it, so a later preview
 * repeating earlier words is a new utterance and must be kept.
 */
function takeProvisionalTail(capture: RealtimeCapture): string {
  const tail = capture.visibleInterim.trim()
  capture.visibleInterim = ''
  return tail
}

function micErrorMessage(caught: unknown): string {
  const name = (caught as { name?: string } | undefined)?.name
  if (name === 'NotAllowedError' || name === 'SecurityError') return '麦克风权限被拒绝：请在浏览器地址栏的站点权限里允许麦克风。'
  if (name === 'NotFoundError' || name === 'OverconstrainedError') return '没有检测到麦克风设备。'
  if (name === 'NotReadableError') return '麦克风被其它程序占用，请关闭后重试。'
  return caught instanceof Error ? caught.message : '无法开始实时录音。'
}

function errorText(payload: Record<string, unknown>): string {
  if (typeof payload.message === 'string' && payload.message) return payload.message
  const error = payload.error
  if (error && typeof error === 'object' && 'message' in error) {
    const message = (error as { message?: unknown }).message
    if (typeof message === 'string' && message) return message
  }
  return '实时语音识别失败，请重试。'
}

function appendBase64(bytes: Uint8Array): string {
  let binary = ''
  for (let index = 0; index < bytes.length; index++) binary += String.fromCharCode(bytes[index])
  return btoa(binary)
}

/** Resample mono Float32 audio and encode signed little-endian PCM16 for DashScope. */
export function floatAudioToPcm16(samples: Float32Array, inputRate: number, outputRate = REALTIME_SAMPLE_RATE): Uint8Array {
  if (inputRate <= 0 || outputRate <= 0) throw new Error('音频采样率无效。')
  const ratio = inputRate / outputRate
  const outputLength = Math.floor(samples.length / ratio)
  const buffer = new ArrayBuffer(outputLength * 2)
  const view = new DataView(buffer)

  for (let index = 0; index < outputLength; index++) {
    const start = Math.floor(index * ratio)
    const end = Math.min(samples.length, Math.max(start + 1, Math.floor((index + 1) * ratio)))
    let sum = 0
    for (let sourceIndex = start; sourceIndex < end; sourceIndex++) sum += samples[sourceIndex]
    const value = Math.max(-1, Math.min(1, sum / (end - start)))
    view.setInt16(index * 2, Math.round(value < 0 ? value * 0x8000 : value * 0x7fff), true)
  }
  return new Uint8Array(buffer)
}

function releaseAudio(capture: RealtimeCapture): void {
  if (capture.processor) {
    capture.processor.onaudioprocess = null
    capture.processor.disconnect()
    capture.processor = undefined
  }
  capture.source?.disconnect()
  capture.source = undefined
  capture.stream?.getTracks().forEach(track => track.stop())
  capture.stream = undefined
  if (capture.context && capture.context.state !== 'closed') {
    void capture.context.close().catch(() => {})
  }
  capture.context = undefined
}

/** Append a completed speech transcript without replacing the user's existing draft. */
export function appendVoiceTranscript(current: string, transcript: string): string {
  if (!current || !/\S/.test(current)) return `${current}${transcript}`
  return `${current}${/\s$/.test(current) ? '' : ' '}${transcript}`
}

export interface VoiceInputOptions {
  /** Short language code (see shared ASR_LANGUAGES); '' = auto-detect. */
  language?: string
  /** Called once with each completed speech segment. */
  onTranscript?: (text: string) => void
}

export interface VoiceInput {
  /** Microphone is recording right now. */
  listening: boolean
  /** The realtime connection is being established. */
  connecting: boolean
  /** Waiting for the final transcription after recording stopped. */
  transcribing: boolean
  /** Current provisional words; final text is delivered through onTranscript. */
  interimTranscript: string
  /** False when the browser cannot capture and stream audio. */
  supported: boolean
  error: string | undefined
  /** Start recording, or finish + transcribe when already recording. */
  toggle: () => void
  stop: () => void
  /** Stop and resolve with the segments still in flight (for "send stops dictation"). */
  stopAndFlush: () => Promise<string>
  clearError: () => void
}

export function useVoiceInput({ language, onTranscript }: VoiceInputOptions = {}): VoiceInput {
  const [supported] = useState(() => (
    typeof window !== 'undefined'
    && typeof window.AudioContext === 'function'
    && typeof WebSocket !== 'undefined'
    && typeof navigator !== 'undefined'
    && typeof navigator.mediaDevices?.getUserMedia === 'function'
  ))
  const [listening, setListening] = useState(false)
  const [connecting, setConnecting] = useState(false)
  const [transcribing, setTranscribing] = useState(false)
  const [interimTranscript, setInterimTranscript] = useState('')
  const [error, setError] = useState<string>()
  const captureRef = useRef<RealtimeCapture | null>(null)
  const startingRef = useRef(false)
  const callbacksRef = useRef(onTranscript)
  callbacksRef.current = onTranscript
  const languageRef = useRef(language)
  languageRef.current = language

  /**
   * Keep the last visible words when a capture ends without finalizing them
   * (socket error/close, `finished` without a final, or a finish/flush timeout).
   * `emit` sends them to the draft, `flush` only hands them to a waiting send, `drop` discards.
   */
  const preserveProvisionalTail = useCallback((capture: RealtimeCapture, recovery: 'emit' | 'flush' | 'drop') => {
    if (recovery === 'drop') {
      capture.visibleInterim = ''
      return
    }
    const tail = takeProvisionalTail(capture)
    if (!tail) return
    if (capture.flush) {
      capture.flush.texts.push(tail)
      return
    }
    if (recovery === 'emit') callbacksRef.current?.(tail)
  }, [])

  const finishCapture = useCallback((capture: RealtimeCapture, closeSocket: boolean, recovery: 'emit' | 'flush' | 'drop' = 'emit') => {
    releaseAudio(capture)
    if (capture.finishTimer) {
      clearTimeout(capture.finishTimer)
      capture.finishTimer = undefined
    }
    if (captureRef.current === capture) captureRef.current = null
    preserveProvisionalTail(capture, recovery)
    settleFlush(capture)
    if (closeSocket && capture.socket && capture.socket.readyState < WebSocket.CLOSING) {
      capture.socket.close(1000, 'voice input finished')
    }
  }, [preserveProvisionalTail])

  const receiveServerMessage = useCallback((capture: RealtimeCapture, data: unknown) => {
    // Late events from a capture we already finished or replaced must not touch the draft.
    if (capture.finished || captureRef.current !== capture) return
    if (typeof data !== 'string') return
    let payload: Record<string, unknown>
    try {
      const parsed: unknown = JSON.parse(data)
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return
      payload = parsed as Record<string, unknown>
    } catch {
      return
    }

    if (payload.type === 'ready') {
      capture.ready = true
      capture.resolveReady?.()
      return
    }
    if (payload.type === 'error' || payload.type === 'conversation.item.input_audio_transcription.failed') {
      capture.hasError = true
      const message = errorText(payload)
      setError(message)
      setInterimTranscript('')
      if (!capture.ready) capture.rejectReady?.(new Error(message))
      else {
        capture.finished = true
        setListening(false)
        setConnecting(false)
        setTranscribing(false)
        finishCapture(capture, true)
      }
      return
    }
    if (payload.type === 'conversation.item.input_audio_transcription.text') {
      const text = typeof payload.text === 'string' ? payload.text : ''
      const stash = typeof payload.stash === 'string' ? payload.stash : ''
      capture.visibleInterim = `${text}${stash}`
      setInterimTranscript(capture.visibleInterim)
      return
    }
    if (payload.type === 'conversation.item.input_audio_transcription.completed') {
      const transcript = typeof payload.transcript === 'string' ? payload.transcript.trim() : ''
      // An empty completion says nothing happened; keep the preview the user can still see.
      if (!transcript) return
      setInterimTranscript('')
      capture.visibleInterim = ''
      capture.hasTranscript = true
      // A pending send owns these words; otherwise they belong in the draft.
      if (capture.flush) capture.flush.texts.push(transcript)
      else callbacksRef.current?.(transcript)
      return
    }
    if (payload.type === 'finished') {
      const tail = capture.visibleInterim.trim()
      capture.finished = true
      setInterimTranscript('')
      if (!capture.hasTranscript && !capture.hasError && !tail) setError('没有识别到语音内容，请靠近麦克风再说一次。')
      setListening(false)
      setConnecting(false)
      setTranscribing(false)
      finishCapture(capture, true)
    }
  }, [finishCapture])

  const start = useCallback(async () => {
    if (!supported || startingRef.current || captureRef.current) {
      if (!supported) setError('当前浏览器不支持实时录音（需要麦克风、AudioContext 和 WebSocket）。')
      return
    }
    startingRef.current = true
    setError(undefined)
    setInterimTranscript('')
    setConnecting(true)
    setTranscribing(false)

    const capture: RealtimeCapture = {
      ready: false,
      finishRequested: false,
      finished: false,
      cancelled: false,
      hasTranscript: false,
      hasError: false,
      visibleInterim: '',
    }
    captureRef.current = capture

    try {
      const AudioContextConstructor = window.AudioContext
      if (!AudioContextConstructor) throw new Error('当前浏览器不支持 AudioContext。')
      capture.context = new AudioContextConstructor()
      const streamPromise = navigator.mediaDevices.getUserMedia({ audio: true })
      const resumePromise = capture.context.resume()
      capture.stream = await streamPromise
      await resumePromise
      if (captureRef.current !== capture) {
        releaseAudio(capture)
        return
      }

      const url = new URL(REALTIME_PATH, window.location.href)
      url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
      const normalizedLanguage = normalizeAsrLanguage(languageRef.current)
      if (normalizedLanguage) url.searchParams.set('language', normalizedLanguage)
      capture.socket = new WebSocket(url.toString())

      const ready = new Promise<void>((resolve, reject) => {
        const timeout = setTimeout(() => reject(new Error('连接实时语音识别服务超时。')), CONNECT_TIMEOUT_MS)
        capture.resolveReady = () => { clearTimeout(timeout); resolve() }
        capture.rejectReady = reason => { clearTimeout(timeout); reject(reason) }
      })
      capture.socket.onmessage = event => receiveServerMessage(capture, event.data)
      capture.socket.onerror = () => {
        if (capture.finished) return
        if (!capture.ready) capture.rejectReady?.(new Error('实时语音连接失败，请检查网络后重试。'))
      }
      capture.socket.onclose = () => {
        if (capture.finished || captureRef.current !== capture) return
        if (!capture.ready) capture.rejectReady?.(new Error('实时语音连接已中断，请重试。'))
        if (!capture.hasError) setError('实时语音连接已中断，请重试。')
        setInterimTranscript('')
        setListening(false)
        setConnecting(false)
        setTranscribing(false)
        capture.finished = true
        finishCapture(capture, false)
      }

      await ready
      if (captureRef.current !== capture || !capture.context || !capture.stream) return

      capture.source = capture.context.createMediaStreamSource(capture.stream)
      capture.processor = capture.context.createScriptProcessor(2048, 1, 1)
      capture.processor.onaudioprocess = event => {
        const output = event.outputBuffer.getChannelData(0)
        output.fill(0)
        if (!capture.ready || capture.finishRequested || capture.socket?.readyState !== WebSocket.OPEN) return
        const pcm = floatAudioToPcm16(event.inputBuffer.getChannelData(0), capture.context!.sampleRate)
        if (pcm.length === 0) return
        capture.socket.send(JSON.stringify({ type: 'audio', audio: appendBase64(pcm) }))
      }
      capture.source.connect(capture.processor)
      capture.processor.connect(capture.context.destination)
      setConnecting(false)
      setListening(true)
    } catch (caught) {
      capture.finished = true
      setConnecting(false)
      setListening(false)
      setTranscribing(false)
      if (!capture.cancelled) setError(micErrorMessage(caught))
      finishCapture(capture, true)
    } finally {
      startingRef.current = false
    }
  }, [finishCapture, receiveServerMessage, supported])

  /** A manual stop must not wait forever: keep the visible words if `finished` never arrives. */
  const armFinishTimeout = useCallback((capture: RealtimeCapture) => {
    if (capture.finishTimer) clearTimeout(capture.finishTimer)
    capture.finishTimer = setTimeout(() => {
      capture.finishTimer = undefined
      if (capture.finished) return
      const keptTail = !!capture.visibleInterim.trim()
      capture.finished = true
      setInterimTranscript('')
      setListening(false)
      setConnecting(false)
      setTranscribing(false)
      setError(keptTail
        ? '识别服务没有及时返回最终结果，已把最后一段文字放进草稿，请确认。'
        : '识别服务没有及时返回最终结果，请重新录音。')
      finishCapture(capture, true)
    }, FINISH_TIMEOUT_MS)
  }, [finishCapture])

  const stop = useCallback(() => {
    const capture = captureRef.current
    if (!capture || capture.finishRequested || capture.finished) return
    if (!capture.ready) {
      capture.cancelled = true
      capture.finished = true
      capture.rejectReady?.(new Error('Realtime capture cancelled.'))
      setInterimTranscript('')
      setConnecting(false)
      setListening(false)
      setTranscribing(false)
      finishCapture(capture, true)
      return
    }
    capture.finishRequested = true
    setListening(false)
    setTranscribing(true)
    releaseAudio(capture)
    if (capture.socket?.readyState === WebSocket.OPEN) {
      capture.socket.send(JSON.stringify({ type: 'finish' }))
      armFinishTimeout(capture)
    } else {
      capture.hasError = true
      capture.finished = true
      setInterimTranscript('')
      setError('实时语音连接已断开，请重新录音。')
      setTranscribing(false)
      finishCapture(capture, true)
    }
  }, [armFinishTimeout, finishCapture])

  /**
   * Stop recording and hand back the words still being transcribed, so a send can
   * carry the whole sentence instead of dropping whatever was in flight.
   * Resolves with '' when nothing was recording or no extra segment arrived.
   */
  const stopAndFlush = useCallback((): Promise<string> => {
    const capture = captureRef.current
    if (!capture || capture.finished) return Promise.resolve('')
    return new Promise<string>(resolve => {
      const timer = setTimeout(() => {
        // Sending must not hang on the service: keep what the user could already see and stop waiting.
        if (capture.finished) return
        capture.finished = true
        setTranscribing(false)
        finishCapture(capture, true, 'flush')
      }, FLUSH_TIMEOUT_MS)
      capture.flush = {
        texts: [],
        settle: text => { clearTimeout(timer); resolve(text) },
      }
      stop()
    })
  }, [stop])

  const toggle = useCallback(() => {
    const capture = captureRef.current
    if (capture) {
      if (capture.ready && !capture.finishRequested) stop()
      return
    }
    void start()
  }, [start, stop])

  useEffect(() => () => {
    const capture = captureRef.current
    if (!capture) return
    capture.finished = true
    // Unmounting drops the draft, but a send already waiting on the flush still gets the words.
    finishCapture(capture, true, 'flush')
  }, [finishCapture])

  const clearError = useCallback(() => setError(undefined), [])

  return { listening, connecting, transcribing, interimTranscript, supported, error, toggle, stop, stopAndFlush, clearError }
}
