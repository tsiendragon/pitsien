import { describe, it, expect, vi } from 'vitest'
import { render, fireEvent } from '@testing-library/react'
import MessageSearch from '../pages/chat/MessageSearch'
import type { ChatMessage } from '../types'

/**
 * Regression tests for the streaming "search keeps scrolling" bug: ChatPage
 * recreates `onJumpToIndex` on every render (and streaming re-renders it
 * constantly), so a callback-identity dependency in the jump effect made the
 * view scroll back to the same match over and over.
 */

const msg = (content: string): ChatMessage => ({ role: 'user', content, cls: 'user' })

const messages = [
  msg('alpha hit'),
  msg('nothing here'),
  msg('beta hit'),
  msg('gamma'),
]

const typeQuery = (input: HTMLInputElement, value: string) =>
  fireEvent.change(input, { target: { value } })

describe('MessageSearch jump effect', () => {
  it('does not scroll again when only the callback identity changes', () => {
    const first = vi.fn<(index: number) => void>()
    const { rerender, getByPlaceholderText } = render(
      <MessageSearch messages={messages} onJumpToIndex={first} onClose={vi.fn()} />,
    )

    typeQuery(getByPlaceholderText('Search messages…') as HTMLInputElement, 'hit')
    expect(first).toHaveBeenCalledTimes(1)
    expect(first).toHaveBeenLastCalledWith(0)

    // Fresh inline callbacks, exactly like ChatPage's render-prop.
    const replacements: Array<ReturnType<typeof vi.fn<(index: number) => void>>> = []
    for (let i = 0; i < 5; i++) {
      const next = vi.fn<(index: number) => void>()
      replacements.push(next)
      rerender(<MessageSearch messages={messages} onJumpToIndex={next} onClose={vi.fn()} />)
    }

    // No re-jump: neither the old nor any replacement callback fires again.
    expect(first).toHaveBeenCalledTimes(1)
    for (const spy of replacements) expect(spy).not.toHaveBeenCalled()
  })

  it('does not scroll again when streaming produces a new messages array with the same target', () => {
    const first = vi.fn<(index: number) => void>()
    const { rerender, getByPlaceholderText } = render(
      <MessageSearch messages={messages} onJumpToIndex={first} onClose={vi.fn()} />,
    )

    typeQuery(getByPlaceholderText('Search messages…') as HTMLInputElement, 'hit')
    expect(first).toHaveBeenCalledTimes(1)
    expect(first).toHaveBeenLastCalledWith(0)

    // Streaming: same logical content, new array/objects on every chunk.
    const streamSpies: Array<ReturnType<typeof vi.fn<(index: number) => void>>> = []
    for (let i = 0; i < 4; i++) {
      const chunk = messages.map(m => ({ ...m, content: i === 3 ? m.content + ' streamed' : m.content }))
      const next = vi.fn<(index: number) => void>()
      streamSpies.push(next)
      rerender(<MessageSearch messages={chunk} onJumpToIndex={next} onClose={vi.fn()} />)
    }

    // The first hit is still match 0 for every chunk, so no re-scroll happens.
    expect(first).toHaveBeenCalledTimes(1)
    for (const spy of streamSpies) expect(spy).not.toHaveBeenCalled()
  })

  it('calls the newest callback when the target match changes', () => {
    const first = vi.fn<(index: number) => void>()
    const latest = vi.fn<(index: number) => void>()

    const { rerender, getByPlaceholderText, getByLabelText } = render(
      <MessageSearch messages={messages} onJumpToIndex={first} onClose={vi.fn()} />,
    )

    typeQuery(getByPlaceholderText('Search messages…') as HTMLInputElement, 'hit')
    expect(first).toHaveBeenCalledTimes(1)
    expect(first).toHaveBeenLastCalledWith(0)

    // Parent re-renders while the target is unchanged: identity swap only.
    rerender(<MessageSearch messages={messages} onJumpToIndex={latest} onClose={vi.fn()} />)
    expect(latest).not.toHaveBeenCalled()
    expect(first).toHaveBeenCalledTimes(1)

    // Navigating to the next match must use the *latest* callback.
    fireEvent.click(getByLabelText('Next match'))
    expect(latest).toHaveBeenCalledTimes(1)
    expect(latest).toHaveBeenLastCalledWith(2)
    expect(first).toHaveBeenCalledTimes(1)

    // ...and back to the previous match, still through the latest callback.
    fireEvent.click(getByLabelText('Previous match'))
    expect(latest).toHaveBeenCalledTimes(2)
    expect(latest).toHaveBeenLastCalledWith(0)
    expect(first).toHaveBeenCalledTimes(1)
  })

  it('does not jump when there is no match', () => {
    const onJump = vi.fn<(index: number) => void>()
    const { rerender, getByPlaceholderText } = render(
      <MessageSearch messages={messages} onJumpToIndex={onJump} onClose={vi.fn()} />,
    )

    typeQuery(getByPlaceholderText('Search messages…') as HTMLInputElement, 'zzz')
    expect(onJump).not.toHaveBeenCalled()

    rerender(<MessageSearch messages={messages} onJumpToIndex={vi.fn()} onClose={vi.fn()} />)
    expect(onJump).not.toHaveBeenCalled()
  })
})