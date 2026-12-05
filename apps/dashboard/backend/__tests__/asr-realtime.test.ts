import { EventEmitter } from 'events'
import { describe, expect, it, vi } from 'vitest'
import WebSocket from 'ws'
import { asrRealtimeRunTask, asrRealtimeUrl, handleAsrRealtimeConnection } from '../asr-realtime.js'

class FakeSocket extends EventEmitter {
  readyState = WebSocket.OPEN
  readonly sent: (string | Buffer)[] = []
  closeCode?: number

  send(message: string | Buffer): void { this.sent.push(message) }
  close(code = 1000): void {
    this.closeCode = code
    this.readyState = WebSocket.CLOSED
    this.emit('close', code, Buffer.alloc(0))
  }
  terminate(): void { this.readyState = WebSocket.CLOSED }
}

function jsonMessages(socket: FakeSocket): Record<string, unknown>[] {
  return socket.sent
    .filter((message): message is string => typeof message === 'string')
    .map(message => JSON.parse(message) as Record<string, unknown>)
}

function receive(upstream: FakeSocket, event: string, payload: Record<string, unknown> = {}, error?: string): void {
  upstream.emit('message', Buffer.from(JSON.stringify({
    header: { task_id: 'test-task', event, attributes: {}, ...(error ? { error_message: error } : {}) },
    payload,
  })))
}

function result(text: string, sentenceEnd: boolean, sentenceId = 1): Record<string, unknown> {
  return { output: { sentence: { sentence_id: sentenceId, text, sentence_end: sentenceEnd } } }
}

function startBridge(language = 'zh', options: { context?: string } = {}): { client: FakeSocket; upstream: FakeSocket; createUpstream: ReturnType<typeof vi.fn> } {
  const client = new FakeSocket()
  const upstream = new FakeSocket()
  const createUpstream = vi.fn((_url: string, _apiKey: string) => upstream as unknown as WebSocket)
  handleAsrRealtimeConnection(client as unknown as WebSocket, language, {
    apiKey: 'test-key', // secret-guard:allow — dummy credential for the fake WebSocket assertion
    baseUrl: 'https://dashscope.aliyuncs.com',
    createUpstream,
    ...options,
  })
  return { client, upstream, createUpstream }
}

function clientAudio(socket: FakeSocket, bytes: number[]): void {
  socket.emit('message', Buffer.from(JSON.stringify({ type: 'audio', audio: Buffer.from(bytes).toString('base64') })))
}

describe('DashScope realtime ASR', () => {
  it('builds the inference URL without model or context query parameters', () => {
    expect(asrRealtimeUrl('https://dashscope-intl.aliyuncs.com/compatible-mode/v1?old=value'))
      .toBe('wss://dashscope-intl.aliyuncs.com/api-ws/v1/inference')
  })

  it('sends exact run-task parameters and supported language hints', () => {
    expect(asrRealtimeRunTask('zh-CN', undefined, 'test-task')).toEqual({
      header: { action: 'run-task', task_id: 'test-task', streaming: 'duplex' },
      payload: {
        task_group: 'audio',
        task: 'asr',
        function: 'recognition',
        model: 'qwen-audio-3.1-asr-flash-streaming',
        // 800 ms is DashScope's documented default (range 200-6000), used instead of a
        // custom short value so ordinary pauses split sentences the way the service expects.
        parameters: { format: 'pcm', sample_rate: 16_000, max_sentence_silence: 800 },
        input: { context: [] },
      },
    })
    expect(asrRealtimeRunTask('en', undefined, 'test-task')).toMatchObject({
      payload: { parameters: { language_hints: ['en'] } },
    })
    expect(asrRealtimeRunTask('yue', undefined, 'test-task')).toMatchObject({
      payload: { parameters: { language_hints: ['zh'] } },
    })
    expect(asrRealtimeRunTask('zh', 'API、session、Pi Dashboard', 'test-task')).toMatchObject({
      payload: { input: { context: [{ role: 'user', content: [{ type: 'input_text', text: 'API、session、Pi Dashboard' }] }] } },
    })
    const task = asrRealtimeRunTask('zh', 'x'.repeat(450), 'test-task')
    expect(JSON.stringify(task.payload)).not.toContain('x'.repeat(401))
  })

  it('keeps the key server-side, sends binary PCM, and translates sentence results without duplication', () => {
    const { client, upstream, createUpstream } = startBridge()
    expect(createUpstream).toHaveBeenCalledWith('wss://dashscope.aliyuncs.com/api-ws/v1/inference', 'test-key')
    upstream.emit('open')
    expect(jsonMessages(upstream)[0]).toMatchObject({
      header: { action: 'run-task' },
      payload: { model: 'qwen-audio-3.1-asr-flash-streaming', parameters: { language_hints: ['zh'] } },
    })

    receive(upstream, 'task-started')
    expect(jsonMessages(client)).toEqual([{ type: 'ready' }])
    clientAudio(client, [0, 1, 255, 127])
    expect(upstream.sent.at(-1)).toEqual(Buffer.from([0, 1, 255, 127]))

    receive(upstream, 'result-generated', result('hel', false))
    receive(upstream, 'result-generated', result('hello', false))
    receive(upstream, 'result-generated', result('hello.', true))
    receive(upstream, 'result-generated', result('world', false, 2))
    receive(upstream, 'result-generated', result('world.', true, 2))
    expect(jsonMessages(client).slice(1)).toEqual([
      { type: 'conversation.item.input_audio_transcription.text', text: 'hel', stash: '' },
      { type: 'conversation.item.input_audio_transcription.text', text: 'hello', stash: '' },
      { type: 'conversation.item.input_audio_transcription.completed', transcript: 'hello.' },
      { type: 'conversation.item.input_audio_transcription.text', text: 'world', stash: '' },
      { type: 'conversation.item.input_audio_transcription.completed', transcript: 'world.' },
    ])
  })

  it('keeps both sides open after a final segment and forwards PCM and the next final', () => {
    const { client, upstream } = startBridge()
    upstream.emit('open')
    receive(upstream, 'task-started')
    clientAudio(client, [0, 1])
    receive(upstream, 'result-generated', result('first segment.', true))
    expect(jsonMessages(client).at(-1)).toEqual({
      type: 'conversation.item.input_audio_transcription.completed',
      transcript: 'first segment.',
    })
    // A final segment only closes one sentence. Closing the bridge here is what turns an
    // ordinary pause into a dropped recording, so assert both sockets are still usable.
    expect(client.closeCode).toBeUndefined()
    expect(upstream.closeCode).toBeUndefined()
    expect(jsonMessages(client).filter(message => message.type !== 'ready')).toEqual([
      { type: 'conversation.item.input_audio_transcription.completed', transcript: 'first segment.' },
    ])

    clientAudio(client, [2, 3])
    expect(upstream.sent.at(-1)).toEqual(Buffer.from([2, 3]))
    receive(upstream, 'result-generated', result('second segment.', true, 2))
    expect(jsonMessages(client).at(-1)).toEqual({
      type: 'conversation.item.input_audio_transcription.completed',
      transcript: 'second segment.',
    })
    expect(client.closeCode).toBeUndefined()
    expect(upstream.closeCode).toBeUndefined()
  })

  it('ignores documented sentence-begin and heartbeat results instead of failing the session', () => {
    const { client, upstream } = startBridge()
    upstream.emit('open')
    receive(upstream, 'task-started')
    receive(upstream, 'result-generated', {
      output: { sentence: { sentence_id: 1, sentence_begin: true, sentence_end: false, text: '', words: [] } },
    })
    receive(upstream, 'result-generated', {
      output: {
        sentence: { sentence_id: 0, heartbeat: true, speaker_id: null, text: '', sentence_end: false },
        usage: { duration: 6 },
      },
    })
    expect(jsonMessages(client)).toEqual([{ type: 'ready' }])
    expect(client.closeCode).toBeUndefined()
    expect(upstream.closeCode).toBeUndefined()
    clientAudio(client, [4, 5])
    expect(upstream.sent.at(-1)).toEqual(Buffer.from([4, 5]))
  })

  it('reports an unsolicited task-finished as a premature provider termination', () => {
    const { client, upstream } = startBridge()
    upstream.emit('open')
    receive(upstream, 'task-started')
    clientAudio(client, [0, 1])
    receive(upstream, 'result-generated', result('half a sentence.', true))

    // No finish-task was sent: the provider ended the task on its own mid-recording.
    receive(upstream, 'task-finished')
    const last = jsonMessages(client).at(-1) as { type: string; message: string }
    expect(last.type).toBe('error')
    expect(last.message).toContain('task-finished')
    expect(last.message).toContain('中断')
    expect(jsonMessages(client).some(message => message.type === 'finished')).toBe(false)
    expect(client.closeCode).toBe(1011)
  })

  it('waits for tail results and task-finished, sends finish once, and does not accept more audio', () => {
    const { client, upstream } = startBridge()
    upstream.emit('open')
    receive(upstream, 'task-started')
    client.emit('message', Buffer.from(JSON.stringify({ type: 'finish' })))
    client.emit('message', Buffer.from(JSON.stringify({ type: 'finish' })))
    const taskId = (jsonMessages(upstream)[0].header as { task_id: string }).task_id
    expect(jsonMessages(upstream).slice(1)).toEqual([{
      header: { action: 'finish-task', task_id: taskId, streaming: 'duplex' },
      payload: { input: {} },
    }])

    clientAudio(client, [0, 1])
    expect(client.closeCode).toBeUndefined()
    receive(upstream, 'result-generated', result('last words.', true))
    expect(jsonMessages(client).at(-1)).toMatchObject({ transcript: 'last words.' })
    expect(jsonMessages(client)).not.toContainEqual({ type: 'finished' })
    receive(upstream, 'task-finished')
    expect(jsonMessages(client).at(-1)).toEqual({ type: 'finished' })
    expect(client.closeCode).toBe(1000)
  })

  it('sends changed context exactly once before ready and forwards later updates after task-started', () => {
    const { client, upstream, createUpstream } = startBridge('zh', { context: 'initial' })
    client.emit('message', Buffer.from(JSON.stringify({ type: 'context', text: 'API session 路径' })))
    upstream.emit('open')
    const runTask = JSON.stringify(jsonMessages(upstream)[0])
    expect(runTask).toContain('API session 路径')
    expect(runTask).not.toContain('initial')

    client.emit('message', Buffer.from(JSON.stringify({ type: 'context', text: '璇枢系统' })))
    expect(jsonMessages(upstream)).toHaveLength(1)
    receive(upstream, 'task-started')
    expect(jsonMessages(upstream)).toHaveLength(2)
    expect(jsonMessages(upstream)[1]).toMatchObject({
      header: { action: 'continue-task' },
      payload: { input: { context: [{ role: 'user', content: [{ type: 'input_text', text: '璇枢系统' }] }] } },
    })
    client.emit('message', Buffer.from(JSON.stringify({ type: 'context', text: '最新上下文' })))
    expect(jsonMessages(upstream)).toHaveLength(3)
    expect(jsonMessages(upstream)[2]).toMatchObject({
      header: { action: 'continue-task' },
      payload: { input: { context: [{ role: 'user', content: [{ type: 'input_text', text: '最新上下文' }] }] } },
    })
    client.emit('message', Buffer.from(JSON.stringify({ type: 'context', text: '最新上下文' })))
    expect(jsonMessages(upstream)).toHaveLength(3)
    expect(createUpstream.mock.calls[0][0]).not.toContain('API')
    expect(JSON.stringify(jsonMessages(client))).not.toContain('璇枢')
  })

  it('surfaces task failures and rejects malformed or premature base64 audio', () => {
    const { client, upstream } = startBridge()
    upstream.emit('open')
    clientAudio(client, [0, 1])
    expect(jsonMessages(client).at(-1)?.type).toBe('error')
    expect(client.closeCode).toBe(1011)

    const second = startBridge()
    second.upstream.emit('open')
    receive(second.upstream, 'task-started')
    second.client.emit('message', Buffer.from(JSON.stringify({ type: 'audio', audio: 'not base64!' })))
    expect(jsonMessages(second.client).at(-1)?.type).toBe('error')
    expect(second.upstream.sent.filter(message => Buffer.isBuffer(message))).toEqual([])

    const third = startBridge()
    third.upstream.emit('open')
    receive(third.upstream, 'task-failed', {}, 'upstream rejected the task')
    expect(jsonMessages(third.client).at(-1)).toEqual({ type: 'error', message: 'upstream rejected the task' })
    expect(third.client.closeCode).toBe(1011)
  })

  it('rejects the client cleanly when the backend has no API key', () => {
    const client = new FakeSocket()
    const createUpstream = vi.fn()
    handleAsrRealtimeConnection(client as unknown as WebSocket, undefined, {
      apiKey: '',
      createUpstream,
    })
    expect(jsonMessages(client)[0].type).toBe('error')
    expect(client.closeCode).toBe(1011)
    expect(createUpstream).not.toHaveBeenCalled()
  })
})
