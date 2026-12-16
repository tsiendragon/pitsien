import { beforeEach, describe, expect, it, vi } from 'vitest'
import { loadSubagentHistoryWindow, saveSubagentHistoryWindow, SUBAGENT_HISTORY_WINDOW_EVENT } from '../features/live-sessions/subagentHistoryWindow'

beforeEach(() => localStorage.clear())

describe('subagent history window setting', () => {
  it('defaults to one hour', () => {
    expect(loadSubagentHistoryWindow()).toBe('1h')
  })

  it('reads a saved value and broadcasts to open views', () => {
    const listener = vi.fn()
    window.addEventListener(SUBAGENT_HISTORY_WINDOW_EVENT, listener)
    saveSubagentHistoryWindow('24h')
    expect(loadSubagentHistoryWindow()).toBe('24h')
    expect(listener).toHaveBeenCalledOnce()
    window.removeEventListener(SUBAGENT_HISTORY_WINDOW_EVENT, listener)
  })
})
