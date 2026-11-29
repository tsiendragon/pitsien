import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import LiveErrorAlert from '../features/live-sessions/LiveErrorAlert'
import { deriveLiveError } from '../features/live-sessions/LiveSessionPage'

const errorMessage = (errorMessage: string, at = '2026-11-02T14:58:41.000Z') => ({
  type: 'message',
  id: `error-${at}`,
  message: { role: 'assistant', content: [], stopReason: 'error', errorMessage, timestamp: at },
})
const retryStart = (attempt: number, maxAttempts: number, delayMs: number, message: string, at = '2026-11-02T14:58:42.000Z') => ({
  type: 'auto_retry_start',
  data: { attempt, maxAttempts, delayMs, errorMessage: message },
  timestamp: at,
})
const retryEnd = (success: boolean, attempt: number, finalError?: string) => ({
  type: 'auto_retry_end',
  data: { success, attempt, ...(finalError ? { finalError } : {}) },
  timestamp: '2026-11-02T14:59:00.000Z',
})
const userTurn = (text: string) => ({
  type: 'message',
  id: `user-${text}`,
  message: { role: 'user', content: text, timestamp: '2026-11-02T15:00:00.000Z' },
})
const assistantReply = (text: string) => ({
  type: 'message',
  id: `reply-${text}`,
  message: { role: 'assistant', content: [{ type: 'text', text }], timestamp: '2026-11-02T14:59:30.000Z' },
})

const RATE_LIMIT = '429 status code (no body)'

describe('deriveLiveError', () => {
  it('says "retrying" while the model is still being retried', () => {
    const state = deriveLiveError([errorMessage(RATE_LIMIT), retryStart(1, 3, 4000, RATE_LIMIT)], 'running')

    expect(state?.phase).toBe('retrying')
    expect(state?.attempts).toBe(1)
    expect(state?.maxAttempts).toBe(3)
    expect(state?.delayMs).toBe(4000)
    expect(state?.fatal).toBe(false)
  })

  it('says "stopped" once the retry budget is spent', () => {
    const state = deriveLiveError([
      errorMessage(RATE_LIMIT, '2026-11-02T14:58:41.000Z'),
      retryStart(3, 3, 9000, RATE_LIMIT),
      retryEnd(false, 3, RATE_LIMIT),
    ], 'idle')

    expect(state?.phase).toBe('stopped')
    expect(state?.attempts).toBe(3)
    expect(state?.fatal).toBe(false)
  })

  it('counts the failures that were persisted before a refresh dropped the retry events', () => {
    const state = deriveLiveError([
      errorMessage(RATE_LIMIT, '2026-11-02T14:58:41.000Z'),
      errorMessage(RATE_LIMIT, '2026-11-02T14:58:43.000Z'),
      errorMessage(RATE_LIMIT, '2026-11-02T14:58:55.000Z'),
    ], 'idle')

    expect(state?.phase).toBe('stopped')
    expect(state?.attempts).toBe(3)
  })

  it('disappears when the retry finally succeeded', () => {
    expect(deriveLiveError([errorMessage(RATE_LIMIT), retryStart(1, 3, 4000, RATE_LIMIT), retryEnd(true, 1)], 'running')).toBeUndefined()
  })

  it('disappears once the agent produced real output after the error', () => {
    expect(deriveLiveError([errorMessage(RATE_LIMIT), assistantReply('分析结果如下')], 'idle')).toBeUndefined()
  })

  it('disappears when the user has already sent the next request', () => {
    expect(deriveLiveError([errorMessage(RATE_LIMIT), userTurn('换个思路再试')], 'running')).toBeUndefined()
  })

  it('flags errors that retrying cannot fix and keeps the last request for re-sending', () => {
    const state = deriveLiveError([
      userTurn('把阈值改成 0.82 再跑一遍'),
      errorMessage('401 Unauthorized: invalid api key', '2026-11-02T15:00:01.000Z'),
    ], 'idle')

    expect(state?.phase).toBe('stopped')
    expect(state?.fatal).toBe(true)
    expect(state?.lastRequest).toBe('把阈值改成 0.82 再跑一遍')
  })
})

describe('LiveErrorAlert', () => {
  it('shows the retry attempt, the countdown and both ways out', () => {
    const onDetail = vi.fn()
    const onInterrupt = vi.fn()
    render(<LiveErrorAlert
      view={{ phase: 'retrying', message: RATE_LIMIT, attempts: 2, maxAttempts: 3, delayMs: 6000 }}
      onDetail={onDetail}
      onInterrupt={onInterrupt}
    />)

    expect(screen.getByRole('alert')).toHaveTextContent('正在自动重试（第 2 / 3 次）')
    expect(screen.getByText('约 6 秒后重试')).toBeInTheDocument()
    expect(screen.getByRole('alert')).toHaveTextContent('模型服务限流')

    fireEvent.click(screen.getByRole('button', { name: '查看详情' }))
    expect(onDetail).toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: '打断' }))
    expect(onInterrupt).toHaveBeenCalled()
  })

  it('offers re-sending the same request only after it really stopped', () => {
    const onReapply = vi.fn()
    const onDismiss = vi.fn()
    render(<LiveErrorAlert
      view={{ phase: 'stopped', message: RATE_LIMIT, attempts: 4, fatal: false }}
      onReapply={onReapply}
      onDismiss={onDismiss}
    />)

    expect(screen.getByRole('alert')).toHaveTextContent('本次已停止')
    expect(screen.getByText('失败 4 次')).toBeInTheDocument()
    // 停止时没有「打断」（已经没有可打断的东西），只有重新输入与收起。
    expect(screen.queryByRole('button', { name: '打断' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '重新输入这条请求' }))
    expect(onReapply).toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: '知道了' }))
    expect(onDismiss).toHaveBeenCalled()
  })

  it('tells the user retrying is pointless for an unrecoverable error', () => {
    render(<LiveErrorAlert view={{ phase: 'stopped', message: '401 Unauthorized: invalid api key', attempts: 1, fatal: true }} />)

    expect(screen.getByRole('alert')).toHaveTextContent('重试没有用')
    expect(screen.getByRole('alert')).toHaveTextContent('需要先换模型或更新密钥')
  })

  it('fades out into a quiet note after recovering', () => {
    render(<LiveErrorAlert view={{ phase: 'recovered', attempts: 2 }} onDismiss={vi.fn()} />)

    expect(screen.getByRole('status')).toHaveTextContent('已恢复：刚才失败 2 次后成功')
  })
})