import { act, fireEvent, render, renderHook, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { appendVoiceTranscript, floatAudioToPcm16, useVoiceInput } from '../features/voice/useVoiceInput'
import LiveSessionComposer from '../features/live-sessions/LiveSessionComposer'

class FakeProcessor {
  onaudioprocess: ((event: AudioProcessingEvent) => void) | null = null
  connect = vi.fn()
  disconnect = vi.fn()

  process(samples = new Float32Array([0, 0.25, -0.25, 1])): void {
    const inputBuffer = { getChannelData: () => samples } as unknown as AudioBuffer
    const outputBuffer = { getChannelData: () => new Float32Array(samples.length) } as unknown as AudioBuffer
    this.onaudioprocess?.({ inputBuffer, outputBuffer } as AudioProcessingEvent)
  }
}

class FakeAudioContext {
  static instances: FakeAudioContext[] = []
  readonly sampleRate = 16_000
  readonly destination = {} as AudioDestinationNode
  state: AudioContextState = 'running'
  processor?: FakeProcessor
  readonly source = { connect: vi.fn(), disconnect: vi.fn() } as unknown as MediaStreamAudioSourceNode

  constructor() { FakeAudioContext.instances.push(this) }
  createMediaStreamSource(): MediaStreamAudioSourceNode { return this.source }
  createScriptProcessor(): ScriptProcessorNode {
    this.processor = new FakeProcessor()
    return this.processor as unknown as ScriptProcessorNode
  }
  resume = vi.fn(async () => {})
  close = vi.fn(async () => { this.state = 'closed' })
}

class FakeWebSocket {
  static readonly CONNECTING = 0
  static readonly OPEN = 1
  static readonly CLOSING = 2
  static readonly CLOSED = 3
  static instances: FakeWebSocket[] = []

  readyState = FakeWebSocket.CONNECTING
  onopen: ((event: Event) => void) | null = null
  onmessage: ((event: MessageEvent) => void) | null = null
  onerror: ((event: Event) => void) | null = null
  onclose: ((event: CloseEvent) => void) | null = null
  readonly sent: string[] = []

  constructor(readonly url: string) {
    FakeWebSocket.instances.push(this)
    queueMicrotask(() => {
      if (this.readyState !== FakeWebSocket.CONNECTING) return
      this.readyState = FakeWebSocket.OPEN
      this.onopen?.(new Event('open'))
      this.receive({ type: 'ready' })
    })
  }

  send(message: string): void {
    if (this.readyState !== FakeWebSocket.OPEN) throw new Error('socket is not open')
    this.sent.push(message)
  }

  receive(message: Record<string, unknown>): void {
    this.onmessage?.({ data: JSON.stringify(message) } as MessageEvent)
  }

  close(): void {
    if (this.readyState >= FakeWebSocket.CLOSING) return
    this.readyState = FakeWebSocket.CLOSED
    this.onclose?.({} as CloseEvent)
  }
}

const stopTrack = vi.fn()
const getUserMedia = vi.fn(async () => ({ getTracks: () => [{ stop: stopTrack }] } as unknown as MediaStream))

function stubBrowserEnvironment(options: { audioContext?: boolean } = {}): void {
  if (options.audioContext !== false) {
    Object.defineProperty(window, 'AudioContext', { value: FakeAudioContext, configurable: true })
    vi.stubGlobal('AudioContext', FakeAudioContext)
  } else {
    Reflect.deleteProperty(window, 'AudioContext')
  }
  vi.stubGlobal('WebSocket', FakeWebSocket)
  Object.defineProperty(navigator, 'mediaDevices', {
    value: { getUserMedia },
    configurable: true,
  })
}

function latestSocket(): FakeWebSocket {
  const socket = FakeWebSocket.instances.at(-1)
  if (!socket) throw new Error('No realtime ASR socket was created')
  return socket
}

beforeEach(() => {
  FakeAudioContext.instances = []
  FakeWebSocket.instances = []
  stopTrack.mockClear()
  getUserMedia.mockReset()
  getUserMedia.mockImplementation(async () => ({ getTracks: () => [{ stop: stopTrack }] } as unknown as MediaStream))
})

afterEach(() => {
  vi.unstubAllGlobals()
  Reflect.deleteProperty(window, 'AudioContext')
  Reflect.deleteProperty(navigator, 'mediaDevices')
})

describe('voice text helpers', () => {
  it('preserves existing draft text and separates successive transcripts', () => {
    expect(appendVoiceTranscript('', 'first')).toBe('first')
    expect(appendVoiceTranscript('typed text', 'first')).toBe('typed text first')
    expect(appendVoiceTranscript('typed text ', 'first')).toBe('typed text first')
  })

  it('resamples mono audio to signed little-endian PCM16', () => {
    const bytes = floatAudioToPcm16(new Float32Array([-1, -0.5, 0, 0.5, 1]), 16_000)
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
    expect(Array.from({ length: 5 }, (_, index) => view.getInt16(index * 2, true)))
      .toEqual([-32768, -16384, 0, 16384, 32767])
  })
})

describe('useVoiceInput realtime streaming', () => {
  it('streams PCM chunks and exposes interim and final text separately', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ language: 'zh', onTranscript }))

    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))
    expect(result.current.connecting).toBe(false)
    expect(latestSocket().url).toContain('/api/asr/realtime?language=zh')

    act(() => FakeAudioContext.instances[0].processor?.process())
    const audioMessage = latestSocket().sent.map(raw => JSON.parse(raw) as Record<string, unknown>)
      .find(message => message.type === 'audio')
    expect(audioMessage?.audio).toEqual(expect.any(String))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '今天天气',
      stash: '不错',
    }))
    expect(result.current.interimTranscript).toBe('今天天气不错')

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.completed',
      transcript: '今天天气不错',
    }))
    expect(onTranscript).toHaveBeenCalledWith('今天天气不错')
    expect(result.current.interimTranscript).toBe('')

    act(() => result.current.stop())
    expect(result.current.transcribing).toBe(true)
    expect(latestSocket().sent.map(raw => JSON.parse(raw).type)).toContain('finish')
    act(() => latestSocket().receive({ type: 'finished' }))
    expect(result.current.listening).toBe(false)
    expect(result.current.transcribing).toBe(false)
    expect(result.current.error).toBeUndefined()
    expect(stopTrack).toHaveBeenCalled()
  })

  it('cancels microphone setup when sending before the realtime connection is ready', async () => {
    stubBrowserEnvironment()
    let resolveStream: ((stream: MediaStream) => void) | undefined
    getUserMedia.mockImplementationOnce(() => new Promise(resolve => { resolveStream = resolve }))
    const { result } = renderHook(() => useVoiceInput())

    act(() => result.current.toggle())
    expect(result.current.connecting).toBe(true)
    act(() => result.current.stop())
    expect(result.current.connecting).toBe(false)

    await act(async () => {
      resolveStream?.({ getTracks: () => [{ stop: stopTrack }] } as unknown as MediaStream)
      await Promise.resolve()
    })
    await waitFor(() => expect(stopTrack).toHaveBeenCalled())
    expect(FakeWebSocket.instances).toHaveLength(0)
    expect(result.current.error).toBeUndefined()
  })

  it('explains when the browser cannot capture streaming audio', () => {
    stubBrowserEnvironment({ audioContext: false })
    const { result } = renderHook(() => useVoiceInput())
    expect(result.current.supported).toBe(false)

    act(() => result.current.toggle())
    expect(result.current.error).toContain('不支持实时录音')
  })

  it('surfaces realtime service errors', async () => {
    stubBrowserEnvironment()
    const { result } = renderHook(() => useVoiceInput())
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    act(() => latestSocket().receive({ type: 'error', message: 'Realtime model unavailable' }))
    expect(result.current.error).toBe('Realtime model unavailable')
    expect(result.current.listening).toBe(false)
  })

  it('stops recording and hands back the last words when a send flushes', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ language: 'zh', onTranscript }))
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    let flushed: Promise<string> = Promise.resolve('')
    act(() => { flushed = result.current.stopAndFlush() })
    expect(result.current.transcribing).toBe(true)
    expect(stopTrack).toHaveBeenCalled()
    expect(latestSocket().sent.map(raw => JSON.parse(raw).type)).toContain('finish')

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.completed',
      transcript: '最后一句话',
    }))
    act(() => latestSocket().receive({ type: 'finished' }))

    await expect(flushed).resolves.toBe('最后一句话')
    // The pending send owns those words, so they must not also land in the draft.
    expect(onTranscript).not.toHaveBeenCalled()
  })

  it('resolves an empty flush when nothing is recording', () => {
    stubBrowserEnvironment()
    const { result } = renderHook(() => useVoiceInput())
    return expect(result.current.stopAndFlush()).resolves.toBe('')
  })

  it('keeps the visible provisional tail when the socket really disconnects mid-sentence', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ onTranscript }))
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '这是还没说',
      stash: '完的一句',
    }))
    expect(result.current.interimTranscript).toBe('这是还没说完的一句')

    act(() => latestSocket().close())

    expect(onTranscript).toHaveBeenCalledTimes(1)
    expect(onTranscript).toHaveBeenCalledWith('这是还没说完的一句')
    expect(result.current.interimTranscript).toBe('')
    expect(result.current.listening).toBe(false)
    expect(result.current.transcribing).toBe(false)
    expect(result.current.error).toContain('中断')
    // A disconnect must not silently start a fresh recording.
    expect(FakeWebSocket.instances).toHaveLength(1)
  })

  it('keeps a repeated provisional after its text was already finalized in an earlier segment', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ onTranscript }))
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.completed',
      transcript: '重复的一句',
    }))
    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '重复的一句',
      stash: '',
    }))
    expect(result.current.interimTranscript).toBe('重复的一句')

    act(() => latestSocket().close())

    expect(onTranscript.mock.calls.map(call => call[0])).toEqual(['重复的一句', '重复的一句'])
    expect(result.current.interimTranscript).toBe('')
  })

  it('keeps the visible provisional when a completion arrives without text', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ onTranscript }))
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '还在说',
      stash: '的话',
    }))
    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.completed',
      transcript: '   ',
    }))

    expect(onTranscript).not.toHaveBeenCalled()
    expect(result.current.interimTranscript).toBe('还在说的话')

    act(() => latestSocket().close())

    expect(onTranscript.mock.calls.map(call => call[0])).toEqual(['还在说的话'])
    expect(result.current.interimTranscript).toBe('')
  })

  it('keeps confirmed segments and then the tail when the service reports an error', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ onTranscript }))
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.completed',
      transcript: '第一段已确认',
    }))
    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '第二段',
      stash: '预览',
    }))
    act(() => latestSocket().receive({ type: 'error', message: '识别失败' }))

    expect(onTranscript.mock.calls.map(call => call[0])).toEqual(['第一段已确认', '第二段预览'])
    expect(result.current.error).toBe('识别失败')
    expect(result.current.listening).toBe(false)
  })

  it('replaces the preview with the completed segment instead of appending both', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ onTranscript }))
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '今天天气',
      stash: '不错',
    }))
    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.completed',
      transcript: '今天天气不错。',
    }))
    act(() => result.current.stop())
    act(() => latestSocket().receive({ type: 'finished' }))

    expect(onTranscript).toHaveBeenCalledTimes(1)
    expect(onTranscript).toHaveBeenCalledWith('今天天气不错。')
    expect(result.current.error).toBeUndefined()
  })

  it('keeps the visible tail when the service finishes without a final segment', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ onTranscript }))
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '收尾',
      stash: '这句没定稿',
    }))
    act(() => result.current.stop())
    act(() => latestSocket().receive({ type: 'finished' }))

    expect(onTranscript.mock.calls.map(call => call[0])).toEqual(['收尾这句没定稿'])
    expect(result.current.listening).toBe(false)
    expect(result.current.transcribing).toBe(false)
    // Words were recovered, so it is not an empty-recognition failure.
    expect(result.current.error).toBeUndefined()
    expect(stopTrack).toHaveBeenCalled()
  })

  it('ignores stale events from a capture that already ended', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ onTranscript }))
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    const socket = latestSocket()
    act(() => socket.receive({ type: 'conversation.item.input_audio_transcription.completed', transcript: '唯一一句' }))
    act(() => result.current.stop())
    act(() => socket.receive({ type: 'finished' }))

    act(() => {
      socket.receive({ type: 'conversation.item.input_audio_transcription.text', text: '迟到', stash: '预览' })
      socket.receive({ type: 'conversation.item.input_audio_transcription.completed', transcript: '迟到的一句' })
      socket.receive({ type: 'finished' })
      socket.close()
    })

    expect(onTranscript).toHaveBeenCalledTimes(1)
    expect(result.current.interimTranscript).toBe('')
    expect(result.current.error).toBeUndefined()
  })

  it('bounds a manual finish and keeps the last preview when no confirmation arrives', async () => {
    stubBrowserEnvironment()
    const onTranscript = vi.fn()
    const { result } = renderHook(() => useVoiceInput({ onTranscript }))
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '停',
      stash: '在这里',
    }))
    vi.useFakeTimers()
    try {
      act(() => result.current.stop())
      expect(result.current.transcribing).toBe(true)
      act(() => { vi.advanceTimersByTime(10_001) })
    } finally {
      vi.useRealTimers()
    }

    expect(result.current.transcribing).toBe(false)
    expect(result.current.listening).toBe(false)
    expect(onTranscript.mock.calls.map(call => call[0])).toEqual(['停在这里'])
    expect(result.current.error).toContain('最后一段文字')
  })

  it('bounds a send flush and hands back the visible tail', async () => {
    stubBrowserEnvironment()
    const { result } = renderHook(() => useVoiceInput())
    act(() => result.current.toggle())
    await waitFor(() => expect(result.current.listening).toBe(true))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '发送',
      stash: '时收尾',
    }))
    let flushed: Promise<string> = Promise.resolve('')
    vi.useFakeTimers()
    try {
      act(() => { flushed = result.current.stopAndFlush() })
      act(() => { vi.advanceTimersByTime(4_001) })
    } finally {
      vi.useRealTimers()
    }

    await expect(flushed).resolves.toBe('发送时收尾')
    expect(result.current.transcribing).toBe(false)
  })
})

describe('LiveSessionComposer realtime voice input', () => {
  it('appends successive dictated segments to the existing composer draft', async () => {
    stubBrowserEnvironment()
    const user = userEvent.setup()
    render(<LiveSessionComposer status="idle" onSubmit={async () => {}} />)
    const input = screen.getByRole('textbox')
    await user.type(input, '已有草稿')

    const dictate = async (text: string): Promise<void> => {
      await user.click(screen.getByRole('button', { name: '开始语音输入' }))
      await waitFor(() => expect(screen.getByRole('button', { name: '停止录音并识别' })).toHaveAttribute('aria-pressed', 'true'))
      const socket = latestSocket()
      await user.click(screen.getByRole('button', { name: '停止录音并识别' }))
      act(() => {
        socket.receive({ type: 'conversation.item.input_audio_transcription.completed', transcript: text })
        socket.receive({ type: 'finished' })
      })
    }

    await dictate('第一段语音')
    await waitFor(() => expect(input).toHaveValue('已有草稿 第一段语音'))
    await dictate('第二段语音')
    await waitFor(() => expect(input).toHaveValue('已有草稿 第一段语音 第二段语音'))
  })

  it('shows interim text while recording', async () => {
    stubBrowserEnvironment()
    const user = userEvent.setup()
    render(<LiveSessionComposer status="idle" onSubmit={async () => {}} />)
    await user.click(screen.getByRole('button', { name: '开始语音输入' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '停止录音并识别' })).toHaveAttribute('aria-pressed', 'true'))

    act(() => latestSocket().receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '正在说',
      stash: '话',
    }))
    expect(screen.getByRole('status')).toHaveTextContent('正在识别：正在说话')
  })

  it('keeps the visible words in the draft when the socket really disconnects mid-sentence', async () => {
    stubBrowserEnvironment()
    const user = userEvent.setup()
    const onSubmit = vi.fn(async () => {})
    render(<LiveSessionComposer status="idle" onSubmit={onSubmit} />)
    const input = screen.getByRole('textbox')
    await user.type(input, '已有草稿')
    await user.click(screen.getByRole('button', { name: '开始语音输入' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '停止录音并识别' })).toHaveAttribute('aria-pressed', 'true'))
    const socket = latestSocket()

    act(() => socket.receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '说到一半',
      stash: '就断了',
    }))
    act(() => socket.close())

    await waitFor(() => expect(input).toHaveValue('已有草稿 说到一半就断了'))
    expect(screen.getByRole('alert')).toHaveTextContent('中断')
    // A disconnect is not a send and must not restart recording on its own.
    expect(onSubmit).not.toHaveBeenCalled()
    expect(FakeWebSocket.instances).toHaveLength(1)

    await user.click(screen.getByRole('button', { name: '发送' }))
    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith('已有草稿 说到一半就断了', undefined))
  })

  it('keeps dictated words when the send is rejected and sends them once on retry', async () => {
    stubBrowserEnvironment()
    const user = userEvent.setup()
    const onSubmit = vi.fn(async () => {})
    onSubmit.mockRejectedValueOnce(new Error('send failed')).mockResolvedValue(undefined)
    render(<LiveSessionComposer status="idle" onSubmit={onSubmit} />)
    const input = screen.getByRole('textbox')
    await user.type(input, '草稿')

    await user.click(screen.getByRole('button', { name: '开始语音输入' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '停止录音并识别' })).toHaveAttribute('aria-pressed', 'true'))
    const socket = latestSocket()
    await user.click(screen.getByRole('button', { name: '发送' }))
    await act(async () => {
      socket.receive({ type: 'conversation.item.input_audio_transcription.completed', transcript: '最后一句' })
      socket.receive({ type: 'finished' })
    })

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1))
    expect(onSubmit).toHaveBeenCalledWith('草稿 最后一句', undefined)
    // The rejected send put the dictated words back instead of swallowing them.
    await waitFor(() => expect(input).toHaveValue('草稿 最后一句'))

    await user.click(screen.getByRole('button', { name: '发送' }))
    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(2))
    expect(onSubmit).toHaveBeenLastCalledWith('草稿 最后一句', undefined)
    await waitFor(() => expect(input).toHaveValue(''))
    expect(FakeWebSocket.instances).toHaveLength(1)
  })

  it('does not overwrite text typed while the last words are still being confirmed', async () => {
    stubBrowserEnvironment()
    const user = userEvent.setup()
    const onSubmit = vi.fn(async () => {})
    render(<LiveSessionComposer status="idle" onSubmit={onSubmit} />)
    const input = screen.getByRole('textbox')
    await user.type(input, '草稿')

    await user.click(screen.getByRole('button', { name: '开始语音输入' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '停止录音并识别' })).toHaveAttribute('aria-pressed', 'true'))
    const socket = latestSocket()
    await user.click(screen.getByRole('button', { name: '发送' }))

    act(() => socket.receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '最后',
      stash: '一句',
    }))
    await user.type(input, ' 补充')
    expect(input).toHaveValue('草稿 补充')

    await act(async () => {
      socket.receive({ type: 'conversation.item.input_audio_transcription.completed', transcript: '最后一句' })
      socket.receive({ type: 'finished' })
    })

    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith('草稿 最后一句', undefined))
    expect(onSubmit).toHaveBeenCalledTimes(1)
  })

  it('sends the visible words when confirming the last segment times out', async () => {
    stubBrowserEnvironment()
    const user = userEvent.setup()
    const onSubmit = vi.fn(async () => {})
    render(<LiveSessionComposer status="idle" onSubmit={onSubmit} />)
    const input = screen.getByRole('textbox')
    await user.type(input, '草稿')

    await user.click(screen.getByRole('button', { name: '开始语音输入' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '停止录音并识别' })).toHaveAttribute('aria-pressed', 'true'))
    const socket = latestSocket()
    act(() => socket.receive({
      type: 'conversation.item.input_audio_transcription.text',
      text: '来不及',
      stash: '确认',
    }))
    const sendButton = screen.getByRole('button', { name: '发送' })

    // The service never confirms the last segment: sending must not hang on it.
    await act(async () => {
      vi.useFakeTimers()
      try {
        fireEvent.click(sendButton)
        await vi.advanceTimersByTimeAsync(4_100)
      } finally {
        vi.useRealTimers()
      }
    })

    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith('草稿 来不及确认', undefined))
    expect(onSubmit).toHaveBeenCalledTimes(1)
    expect(socket.sent.map(raw => JSON.parse(raw).type)).toContain('finish')
  })

  it('stops recording and sends the last dictated words when the user hits send', async () => {
    stubBrowserEnvironment()
    const user = userEvent.setup()
    const onSubmit = vi.fn(async () => {})
    render(<LiveSessionComposer status="idle" onSubmit={onSubmit} />)
    const input = screen.getByRole('textbox')
    await user.type(input, '草稿')

    await user.click(screen.getByRole('button', { name: '开始语音输入' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '停止录音并识别' })).toHaveAttribute('aria-pressed', 'true'))
    const socket = latestSocket()

    await user.click(screen.getByRole('button', { name: '发送' }))
    // Recording ends immediately; the tail of the sentence still rides along.
    expect(stopTrack).toHaveBeenCalled()
    expect(socket.sent.map(raw => JSON.parse(raw).type)).toContain('finish')

    await act(async () => {
      socket.receive({ type: 'conversation.item.input_audio_transcription.completed', transcript: '最后一句' })
      socket.receive({ type: 'finished' })
    })

    await waitFor(() => expect(onSubmit).toHaveBeenCalledWith('草稿 最后一句', undefined))
    expect(input).toHaveValue('')
  })
})
