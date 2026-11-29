import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, fireEvent } from '@testing-library/react'
import InlineComments from '../components/InlineComments'
import type { Comment } from '../hooks/usePanelState'

const baseProps = {
  comments: [] as Comment[],
  onAdd: vi.fn(),
  onEdit: vi.fn(),
  onDelete: vi.fn(),
  currentVersion: 1,
  activeInputRange: null as { start: number; end: number } | null,
  onCancelInput: vi.fn(),
}

const makeComment = (id: string, content = `comment ${id}`, version = 1): Comment => ({
  id,
  startLine: 1,
  endLine: 1,
  content,
  version,
  createdAt: '2026-04-14T10:00:00Z',
})

beforeEach(() => { vi.clearAllMocks() })

describe('InlineComments', () => {
  it('keeps a long comment list collapsed by default', () => {
    const comments = Array.from({ length: 30 }, (_, i) => makeComment(`c${i}`, `comment body ${i}`))
    const { container } = render(<InlineComments {...baseProps} comments={comments} />)

    expect(screen.getByText('30 条批注')).toBeTruthy()
    expect(screen.getByRole('button', { name: '查看批注' }).getAttribute('aria-expanded')).toBe('false')
    expect(container.querySelector('[data-comment-id]')).toBeNull()
    expect(screen.queryByText('comment body 0')).toBeNull()
  })

  it('expands and collapses the named list with navigation, edit, and delete controls', () => {
    const comments = [makeComment('c1', 'Fix this typo'), makeComment('c2', 'second comment')]
    const { container } = render(<InlineComments {...baseProps} comments={comments} />)
    fireEvent.click(screen.getByRole('button', { name: '查看批注' }))

    const toggle = screen.getByRole('button', { name: '收起列表' })
    expect(toggle.getAttribute('aria-expanded')).toBe('true')
    expect(toggle.getAttribute('aria-controls')).toBe('inline-comments-list')
    expect(screen.getByRole('region', { name: '批注列表' })).toHaveClass('max-h-[min(20vh,12rem)]')
    expect(screen.getByText('Fix this typo')).toBeTruthy()
    expect(container.querySelector('[data-comment-id="c1"]')?.className).toMatch(/border-l.*cyan|border-cyan/)
    expect(screen.getByRole('button', { name: 'previous comment' })).toBeTruthy()
    expect(screen.getByRole('button', { name: 'next comment' })).toBeTruthy()

    const mockScroll = vi.fn()
    container.querySelectorAll('[data-comment-id]').forEach(el => {
      (el as HTMLElement).scrollIntoView = mockScroll
    })
    fireEvent.click(screen.getByRole('button', { name: 'next comment' }))
    expect(mockScroll).toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: 'edit comment c1' }))
    fireEvent.change(screen.getByDisplayValue('Fix this typo'), { target: { value: 'updated typo' } })
    fireEvent.click(screen.getByRole('button', { name: /^save$/i }))
    expect(baseProps.onEdit).toHaveBeenCalledWith('c1', 'updated typo')

    fireEvent.click(screen.getByRole('button', { name: 'delete comment c2' }))
    expect(baseProps.onDelete).toHaveBeenCalledWith('c2')

    fireEvent.click(toggle)
    expect(container.querySelector('[data-comment-id]')).toBeNull()
    expect(screen.getByRole('button', { name: '查看批注' }).getAttribute('aria-expanded')).toBe('false')
  })

  it('keeps review sending separate from expanding the list', () => {
    const onReviewComments = vi.fn()
    render(<InlineComments {...baseProps} comments={[makeComment('c1')]} onReviewComments={onReviewComments} />)

    fireEvent.click(screen.getByRole('button', { name: '查看批注' }))
    expect(onReviewComments).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: '检查并发送' }))
    expect(onReviewComments).toHaveBeenCalledTimes(1)
  })

  it('shows the new-comment input outside a collapsed list and does not expand after saving', () => {
    const comments = [makeComment('c1', 'old comment')]
    render(
      <InlineComments
        {...baseProps}
        comments={comments}
        activeInputRange={{ start: 10, end: 10 }}
      />,
    )
    expect(screen.getByPlaceholderText(/add a comment/i)).toBeTruthy()
    expect(screen.queryByText('old comment')).toBeNull()

    fireEvent.change(screen.getByPlaceholderText(/add a comment/i), { target: { value: 'new comment' } })
    fireEvent.click(screen.getByRole('button', { name: /^save$/i }))
    expect(baseProps.onAdd).toHaveBeenCalledWith(10, 10, 'new comment')
    expect(screen.queryByText('old comment')).toBeNull()
    expect(screen.getByRole('button', { name: '查看批注' }).getAttribute('aria-expanded')).toBe('false')
  })

  it('saves comments for a multi-line selection', () => {
    render(<InlineComments {...baseProps} activeInputRange={{ start: 10, end: 15 }} />)
    fireEvent.change(screen.getByPlaceholderText(/add a comment/i), { target: { value: 'fix this section' } })
    fireEvent.click(screen.getByRole('button', { name: /^save$/i }))
    expect(baseProps.onAdd).toHaveBeenCalledWith(10, 15, 'fix this section')
  })

  it('filters comments by current version before counting and expanding', () => {
    const comments = [makeComment('c1', 'v1 comment', 1), makeComment('c3', 'v3 comment', 3)]
    const { container } = render(<InlineComments {...baseProps} comments={comments} currentVersion={3} />)

    expect(screen.getByText('1 条批注')).toBeTruthy()
    expect(container.querySelector('[data-comment-id]')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '查看批注' }))
    expect(container.querySelector('[data-comment-id="c3"]')).toBeTruthy()
    expect(container.querySelector('[data-comment-id="c1"]')).toBeNull()
  })

  it('returns nothing when there are no matching comments or active input', () => {
    const { container } = render(<InlineComments {...baseProps} comments={[makeComment('c2', 'v2 only', 2)]} />)
    expect(container.firstChild).toBeNull()
  })

  it('calls onCancelInput when cancel is clicked', () => {
    render(<InlineComments {...baseProps} activeInputRange={{ start: 5, end: 5 }} />)
    fireEvent.click(screen.getByRole('button', { name: /^cancel$/i }))
    expect(baseProps.onCancelInput).toHaveBeenCalled()
  })
})
