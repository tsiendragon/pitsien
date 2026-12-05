import { randomUUID } from 'crypto'
import WebSocket, { type RawData } from 'ws'
import { ASR_REALTIME_MODEL, normalizeAsrLanguage } from '../shared/src/asr.js'
import { dashscopeApiKey, resolveDashscopeBaseUrl } from './dashscope.js'

export const ASR_REALTIME_PATH = '/api/asr/realtime'
const AUDIO_CHUNK_BASE64_LIMIT = 48 * 1024
const UPSTREAM_HANDSHAKE_TIMEOUT_MS = 15_000
const MAX_CONTEXT_CHARS = 400
/**
 * DashScope's documented default (range 200-6000 ms). It only decides when the service
 * closes a sentence; it never ends the task, so it cannot fix a broken transport.
 */
const MAX_SENTENCE_SILENCE_MS = 800

export function asrRealtimeUrl(baseUrl: string): string {
  const url = new URL(baseUrl)
  if (url.protocol !== 'http:' && url.protocol !== 'https:') {
    throw new Error('DashScope base URL must use HTTP or HTTPS')
  }
  url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
  url.pathname = '/api-ws/v1/inference'
  url.search = ''
  url.hash = ''
  return url.toString()
}

/** The opt-in text is a user/domain context, not a role-tagged conversation history. */
function normalizeContext(value: unknown): string | undefined {
  if (typeof value !== 'string') return undefined
  const text = value.replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/g, '').trim()
  return text ? text.slice(0, MAX_CONTEXT_CHARS) : undefined
}

function upstreamContext(context?: string): Record<string, unknown>[] {
  return context ? [{ role: 'user', content: [{ type: 'input_text', text: context }] }] : []
}

/** Starts Qwen's duplex PCM task; language `yue` is covered by its Chinese (`zh`) hint. */
export function asrRealtimeRunTask(
  language?: string,
  context?: string,
  taskId = randomUUID(),
): Record<string, unknown> {
  const normalizedLanguage = normalizeAsrLanguage(language)
  const parameters: Record<string, unknown> = {
    format: 'pcm',
    sample_rate: 16_000,
    max_sentence_silence: MAX_SENTENCE_SILENCE_MS,
  }
  if (normalizedLanguage) parameters.language_hints = [normalizedLanguage === 'yue' ? 'zh' : normalizedLanguage]
  return {
    header: { action: 'run-task', task_id: taskId, streaming: 'duplex' },
    payload: {
      task_group: 'audio',
      task: 'asr',
      function: 'recognition',
      model: ASR_REALTIME_MODEL,
      parameters,
      input: { context: upstreamContext(normalizeContext(context)) },
    },
  }
}

export interface AsrRealtimeBridgeOptions {
  apiKey?: string
  baseUrl?: string
  createUpstream?: (url: string, apiKey: string) => WebSocket
  /** Initial contextual-biasing text; the client may also send it as a `context` frame. */
  context?: string
}

function rawDataText(data: RawData): string {
  if (Buffer.isBuffer(data)) return data.toString('utf8')
  if (Array.isArray(data)) return Buffer.concat(data).toString('utf8')
  return Buffer.from(data).toString('utf8')
}

function record(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown>
    : undefined
}

/** Bridges browser audio chunks to DashScope without exposing the API key to the browser. */
export function handleAsrRealtimeConnection(
  client: WebSocket,
  language: string | null,
  options: AsrRealtimeBridgeOptions = {},
): void {
  const apiKey = options.apiKey ?? dashscopeApiKey()
  if (!apiKey) {
    client.send(JSON.stringify({ type: 'error', message: '后端未配置 DASHSCOPE_API_KEY，实时语音识别不可用。' }))
    client.close(1011, 'ASR API key missing')
    return
  }

  let upstream: WebSocket
  try {
    const url = asrRealtimeUrl(options.baseUrl ?? resolveDashscopeBaseUrl())
    upstream = options.createUpstream
      ? options.createUpstream(url, apiKey)
      : new WebSocket(url, {
          headers: { Authorization: `Bearer ${apiKey}` },
          handshakeTimeout: UPSTREAM_HANDSHAKE_TIMEOUT_MS,
        })
  } catch (error) {
    client.send(JSON.stringify({
      type: 'error',
      message: error instanceof Error ? error.message : '无法连接实时语音识别服务。',
    }))
    client.close(1011, 'ASR connection setup failed')
    return
  }

  const taskId = randomUUID()
  let ready = false
  let finishSent = false
  let closed = false
  let taskStarted = false
  let pendingContext = normalizeContext(options.context)
  let sentContext: string | undefined

  const sendClient = (message: unknown): void => {
    if (client.readyState === WebSocket.OPEN) client.send(JSON.stringify(message))
  }
  const fail = (message: string): void => {
    if (closed) return
    closed = true
    sendClient({ type: 'error', message })
    if (client.readyState === WebSocket.OPEN) client.close(1011, 'ASR upstream failed')
    if (upstream.readyState === WebSocket.OPEN) upstream.close(1011, 'ASR upstream failed')
    else if (upstream.readyState === WebSocket.CONNECTING) upstream.terminate()
  }

  const sendContext = (): void => {
    if (sentContext === pendingContext) return
    sentContext = pendingContext
    upstream.send(JSON.stringify({
      header: { action: 'continue-task', task_id: taskId, streaming: 'duplex' },
      payload: { input: { context: upstreamContext(pendingContext) } },
    }))
  }

  upstream.on('open', () => {
    upstream.send(JSON.stringify(asrRealtimeRunTask(language ?? undefined, pendingContext, taskId)))
    sentContext = pendingContext
  })
  upstream.on('message', (data: RawData) => {
    let message: Record<string, unknown> | undefined
    try {
      message = record(JSON.parse(rawDataText(data)))
    } catch {
      fail('实时语音服务返回了无法解析的消息。')
      return
    }
    const header = record(message?.header)
    if (!message || !header || typeof header.event !== 'string') return

    if (header.event === 'task-started') {
      taskStarted = true
      sendContext()
      ready = true
      sendClient({ type: 'ready' })
      return
    }
    if (header.event === 'task-failed') {
      fail(typeof header.error_message === 'string' && header.error_message
        ? header.error_message
        : '实时语音识别服务返回错误。')
      return
    }
    if (header.event === 'task-finished') {
      // A task-finished that does not answer our finish-task means the service ended the
      // task on its own mid-recording; reporting it as a normal end would hide the cut.
      if (!finishSent) {
        fail('实时语音识别服务在本次录音结束前自行结束了任务（task-finished），录音已中断，请重新录音。')
        return
      }
      closed = true
      sendClient({ type: 'finished' })
      if (client.readyState === WebSocket.OPEN) client.close(1000, 'ASR task finished')
      if (upstream.readyState === WebSocket.OPEN) upstream.close(1000, 'ASR task finished')
      return
    }
    if (header.event === 'result-generated') {
      const payload = record(message.payload)
      const output = record(payload?.output)
      const sentence = record(output?.sentence)
      // Besides transcripts, result-generated also carries documented sentence_begin and heartbeat
      // results. They hold no words and are a normal part of a live session, not a failure.
      if (!sentence || sentence.heartbeat === true) return
      const text = typeof sentence.text === 'string' ? sentence.text : ''
      if (!text) return
      if (sentence.sentence_end === true) {
        sendClient({ type: 'conversation.item.input_audio_transcription.completed', transcript: text })
      } else {
        // Qwen revises the current sentence; stash describes the next one, not extra transcript text.
        sendClient({ type: 'conversation.item.input_audio_transcription.text', text, stash: '' })
      }
    }
  })
  upstream.on('unexpected-response', (_request, response) => {
    response.resume()
    fail(`实时语音服务连接失败（HTTP ${response.statusCode ?? 'unknown'}），请检查 DashScope 模型权限和地域配置。`)
  })
  upstream.on('error', () => fail('实时语音服务连接失败，请检查 DashScope 配置后重试。'))
  upstream.on('close', () => {
    if (!closed) fail('实时语音连接已中断。')
  })

  client.on('message', (data: RawData, isBinary: boolean) => {
    if (closed) return
    if (isBinary) {
      fail('实时语音连接只接受 JSON 音频消息。')
      return
    }

    let message: Record<string, unknown> | undefined
    try {
      message = record(JSON.parse(rawDataText(data)))
    } catch {
      fail('实时语音消息格式无效。')
      return
    }
    if (!message || typeof message.type !== 'string') {
      fail('实时语音消息格式无效。')
      return
    }
    if (message.type === 'context') {
      const text = message.text
      if (typeof text !== 'string') {
        fail('语音上下文格式无效。')
        return
      }
      pendingContext = normalizeContext(text)
      if (taskStarted) sendContext()
      // The context frame can race the upstream handshake. Re-send the session
      // configuration when needed rather than putting potentially sensitive
      // conversation text in the WebSocket URL/access logs.

      return
    }
    if (message.type === 'audio') {
      const audio = message.audio
      if (finishSent) return
      if (!ready || typeof audio !== 'string' || !audio
        || audio.length > AUDIO_CHUNK_BASE64_LIMIT || audio.length % 4 !== 0
        || !/^[A-Za-z0-9+/]*={0,2}$/.test(audio)) {
        fail('实时音频数据无效或连接尚未就绪。')
        return
      }
      const pcm = Buffer.from(audio, 'base64')
      if (pcm.length === 0 || pcm.length % 2 !== 0 || pcm.toString('base64') !== audio) {
        fail('实时音频必须是完整的 base64 PCM16 数据。')
        return
      }
      // Browser/Android use base64 JSON; this upstream accepts only raw mono PCM binary frames.
      upstream.send(pcm)
      return
    }
    if (message.type === 'finish') {
      if (!ready || finishSent) return
      finishSent = true
      // Keep the sockets open: result-generated tail sentences precede task-finished.
      upstream.send(JSON.stringify({
        header: { action: 'finish-task', task_id: taskId, streaming: 'duplex' },
        payload: { input: {} },
      }))
      return
    }
    fail('实时语音消息类型不受支持。')
  })

  client.on('close', () => {
    if (upstream.readyState === WebSocket.OPEN) upstream.close(1000, 'browser disconnected')
    else if (upstream.readyState === WebSocket.CONNECTING) upstream.terminate()
  })
  client.on('error', () => {
    if (upstream.readyState === WebSocket.OPEN) upstream.close(1011, 'browser socket error')
    else if (upstream.readyState === WebSocket.CONNECTING) upstream.terminate()
  })
}
