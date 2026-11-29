import { useState } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import FullContentModal from '../components/FullContentModal'
import { ConversationCommentsProvider, ConversationCommentedContent, type ConversationComment } from '../components/ConversationComments'
import { QuoteCommentPopover, SelectionQuoteMenu } from '../components/SelectionQuoteMenu'
import { targetFromSelection, useChatQuoteSelection, type SelectionTarget } from '../hooks/useChatQuoteSelection'

vi.mock('../components/MarkdownRenderer', () => ({ default: ({ content }: { content: string }) => <p>{content}</p> }))
vi.mock('../components/VoiceInputButton', () => ({ VoiceInputButton: () => null }))

const sentence = 'This sentence needs a comment.'
const originalRects = Range.prototype.getClientRects
const originalBox = Range.prototype.getBoundingClientRect

beforeEach(() => {
  const rect = { x: 20, y: 40, left: 20, top: 40, width: 220, height: 20, right: 240, bottom: 60, toJSON: () => ({}) }
  Range.prototype.getClientRects = () => [rect] as unknown as DOMRectList
  Range.prototype.getBoundingClientRect = () => rect
})
afterEach(() => {
  cleanup()
  window.getSelection()?.removeAllRanges()
  Range.prototype.getClientRects = originalRects
  Range.prototype.getBoundingClientRect = originalBox
})

function Harness() {
  const [comments, setComments] = useState<ConversationComment[]>([])
  const [open, setOpen] = useState(true)
  const [target, setTarget] = useState<SelectionTarget | null>(null)
  const selection = useChatQuoteSelection()
  return <ConversationCommentsProvider value={{
    comments,
    onEdit: (id, content) => setComments(items => items.map(item => item.id === id ? { ...item, content } : item)),
    onDelete: id => setComments(items => items.filter(item => item.id !== id)),
  }}>
    <button onClick={() => setOpen(true)}>重新打开</button>
    <div data-testid="other-message"><ConversationCommentedContent entryId="other" role="assistant"><p>{sentence}</p></ConversationCommentedContent></div>
    {open && <FullContentModal content={sentence} anchorEntryId="reply-1" anchorRole="assistant" onClose={() => setOpen(false)} />}
    {selection.selection && !target && <SelectionQuoteMenu target={selection.selection} onComment={setTarget} onQuote={() => selection.clear()} />}
    {target && <QuoteCommentPopover target={target} onCancel={() => { setTarget(null); selection.clear() }} onSave={content => {
      setComments(items => [...items, { id: 'comment-1', quote: target.text, content, entryId: target.entryId, role: target.role, occurrence: target.occurrence }])
      setTarget(null)
      selection.clear()
    }} />}
  </ConversationCommentsProvider>
}

function selectSentence() {
  const dialog = screen.getByRole('dialog', { name: '完整内容' })
  const text = within(dialog).getByText(sentence).firstChild!
  const range = document.createRange()
  range.selectNodeContents(text)
  const selection = window.getSelection()!
  act(() => { selection.removeAllRanges(); selection.addRange(range) })
  fireEvent.mouseUp(text.parentElement!)
}

describe('reply comment markers', () => {
  it('adds from a reading window, reopens at the same source, edits, and deletes', () => {
    render(<Harness />)
    const originalText = within(screen.getByRole('dialog', { name: '完整内容' })).getByText(sentence)
    selectSentence()
    const menu = screen.getByRole('menuitem', { name: /批注$/ }).parentElement!
    expect(menu.parentElement).toBe(document.body)
    fireEvent.click(screen.getByRole('menuitem', { name: /批注$/ }))
    fireEvent.change(screen.getByRole('textbox', { name: '批注内容' }), { target: { value: 'Please clarify this.' } })
    fireEvent.click(screen.getByRole('button', { name: '添加批注' }))
    expect(screen.getAllByRole('button', { name: '查看批注' })).toHaveLength(1)
    expect(within(screen.getByRole('dialog', { name: '完整内容' })).getByText(sentence)).toBe(originalText)
    expect(within(screen.getByTestId('other-message')).queryByRole('button', { name: '查看批注' })).toBeNull()

    fireEvent.click(screen.getByRole('button', { name: '关闭' }))
    expect(screen.queryByRole('button', { name: '查看批注' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '重新打开' }))
    fireEvent.click(screen.getByRole('button', { name: '查看批注' }))
    fireEvent.change(screen.getByRole('textbox', { name: '批注内容' }), { target: { value: 'Updated feedback.' } })
    fireEvent.click(screen.getByRole('button', { name: '保存' }))
    expect(screen.getByRole('button', { name: '查看批注' })).toHaveAttribute('title', 'Updated feedback.')
    fireEvent.click(screen.getByRole('button', { name: '查看批注' }))
    screen.getByRole('textbox', { name: '批注内容' }).blur()
    fireEvent.keyDown(document.body, { key: 'Escape' })
    expect(screen.queryByRole('dialog', { name: '编辑批注' })).toBeNull()
    expect(screen.getByRole('dialog', { name: '完整内容' })).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '查看批注' }))
    fireEvent.click(screen.getByRole('button', { name: '删除' }))
    expect(screen.queryByRole('button', { name: '查看批注' })).toBeNull()
  })

  it.each([false, true])('Escape cancels a comment editor without closing the reading window (body focus: %s)', blur => {
    render(<Harness />)
    selectSentence()
    fireEvent.click(screen.getByRole('menuitem', { name: /批注$/ }))
    const textarea = screen.getByRole('textbox', { name: '批注内容' })
    if (blur) textarea.blur()
    fireEvent.keyDown(blur ? document.body : textarea, { key: 'Escape' })
    expect(screen.queryByRole('dialog', { name: '批注选中的内容' })).toBeNull()
    expect(screen.getByRole('dialog', { name: '完整内容' })).toBeInTheDocument()
  })

  it('records which repeated sentence the user actually selected', () => {
    const { container } = render(<div data-msg-anchor="" data-msg-id="reply-2">same same</div>)
    const text = container.firstElementChild!.firstChild!
    const range = document.createRange()
    range.setStart(text, 5)
    range.setEnd(text, 9)
    const selection = window.getSelection()!
    selection.removeAllRanges()
    selection.addRange(range)
    expect(targetFromSelection()).toMatchObject({ text: 'same', entryId: 'reply-2', occurrence: 1 })
  })
})
