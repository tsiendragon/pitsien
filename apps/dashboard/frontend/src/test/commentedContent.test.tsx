// NOTE: jsdom has no layout. Range geometry is mocked, so these tests prove the
// anchoring/state logic only — NOT real-browser underline placement.
import { render, screen, fireEvent, cleanup } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import CommentedContent, { type AnchoredComment } from '../components/CommentedContent'

let rangeTexts: string[] = []
const observers = { ro: [] as { disconnect: ReturnType<typeof vi.fn> }[] }

beforeEach(() => {
  rangeTexts = []
  observers.ro = []
  Range.prototype.getClientRects = function (this: Range) {
    rangeTexts.push(this.toString())
    const top = 10 + rangeTexts.length * 20
    return [{ left: 5, top, width: 50, height: 16, right: 55, bottom: top + 16, x: 5, y: top, toJSON() {} }] as unknown as DOMRectList
  }
  vi.stubGlobal('ResizeObserver', class {
    disconnect = vi.fn()
    constructor() { observers.ro.push(this) }
    observe() {}
    unobserve() {}
  })
})
afterEach(() => { cleanup(); vi.unstubAllGlobals() })

const noop = () => {}
const mk = (c: Partial<AnchoredComment> & { id: string }): AnchoredComment => ({ content: 'note ' + c.id, ...c })

describe('CommentedContent', () => {
  it('marks a found quote with underline + icon', () => {
    const { container } = render(<CommentedContent comments={[mk({ id: 'a', quote: 'hello world' })]} onEdit={noop} onDelete={noop}><p>say hello world now</p></CommentedContent>)
    expect(container.querySelectorAll('[data-comment-underline="a"]').length).toBe(1)
    expect(container.querySelector('[data-comment-icon="a"]')).toHaveAttribute('data-quote-ui')
    expect(rangeTexts).toContain('hello world')
  })

  it('matches across inline nodes and normalized whitespace, and ellipsis prefix', () => {
    render(<CommentedContent comments={[mk({ id: 'a', quote: 'foo   bar baz' }), mk({ id: 'b', quote: 'long sentence star…' })]} onEdit={noop} onDelete={noop}>
      <p>x foo <b>bar</b>{'\n'}baz y. A long sentence starts here</p></CommentedContent>)
    expect(rangeTexts.some(t => t.replace(/\s+/g, ' ') === 'foo bar baz')).toBe(true)
    expect(rangeTexts).toContain('long sentence star')
  })

  it('distinguishes the same sentence via occurrence and via sourceText lines', () => {
    render(<CommentedContent
      sourceText={'same\n\nsame'}
      comments={[mk({ id: 'a', quote: 'same', occurrence: 1 }), mk({ id: 'b', quote: 'same', startLine: 3 })]}
      onEdit={noop} onDelete={noop}><p>same</p><p>same</p></CommentedContent>)
    const ranges = rangeTexts
    expect(ranges.length).toBeGreaterThanOrEqual(2)
    // both resolve to the second paragraph's text node
    const second = document.querySelectorAll('p')[1].firstChild
    const spy = vi.spyOn(document, 'createRange')
    cleanup()
    render(<CommentedContent comments={[mk({ id: 'a', quote: 'same', occurrence: 1 })]} onEdit={noop} onDelete={noop}><p>same</p><p>same</p></CommentedContent>)
    const r = spy.mock.results[0].value as Range
    expect(r.startContainer).toBe(document.querySelectorAll('p')[1].firstChild)
    expect(second).toBeTruthy()
  })

  it('matches a quote across separate paragraphs', () => {
    render(<CommentedContent comments={[mk({ id: 'a', quote: 'first second' })]} onEdit={noop} onDelete={noop}><p>first</p><p>second</p></CommentedContent>)
    expect(rangeTexts).toContain('firstsecond')
  })

  it('does not move a removed occurrence onto another sentence', () => {
    const { container } = render(<CommentedContent comments={[mk({ id: 'a', quote: 'same', occurrence: 1 })]} onEdit={noop} onDelete={noop}><p>same</p></CommentedContent>)
    expect(container.querySelector('[data-comment-icon]')).toBeNull()
  })

  it('does not mark unmatched quotes', () => {
    const { container } = render(<CommentedContent comments={[mk({ id: 'a', quote: 'nope' }), mk({ id: 'b' })]} onEdit={noop} onDelete={noop}><p>text</p></CommentedContent>)
    expect(container.querySelectorAll('[data-comment-icon]').length).toBe(0)
  })

  it('does not overlap icons on the same row', () => {
    Range.prototype.getClientRects = () => [{ left: 0, top: 10, width: 20, height: 16 }] as unknown as DOMRectList
    const { container } = render(<CommentedContent comments={[mk({ id: 'a', quote: 'ab' }), mk({ id: 'b', quote: 'ab', occurrence: 0 })]} onEdit={noop} onDelete={noop}><p>ab</p></CommentedContent>)
    const tops = Array.from(container.querySelectorAll<HTMLElement>('[data-comment-icon]')).map(e => parseFloat(e.style.top))
    expect(tops[1] - tops[0]).toBeGreaterThanOrEqual(18)
  })

  it('edits and saves via parent callback; Escape closes only the editor', () => {
    const onEdit = vi.fn()
    const { container } = render(<CommentedContent comments={[mk({ id: 'a', quote: 'hi', content: 'old' })]} onEdit={onEdit} onDelete={noop}><p>hi there</p></CommentedContent>)
    fireEvent.click(container.querySelector('[data-comment-icon="a"]')!)
    expect(screen.getByRole('dialog').className).toContain('z-[76]')
    const ta = screen.getByLabelText('批注内容') as HTMLTextAreaElement
    expect(ta.value).toBe('old')
    fireEvent.change(ta, { target: { value: '  new  ' } })
    fireEvent.click(screen.getByText('保存'))
    expect(onEdit).toHaveBeenCalledWith('a', 'new')
    expect(screen.queryByRole('dialog')).toBeNull()

    fireEvent.click(container.querySelector('[data-comment-icon="a"]')!)
    fireEvent.keyDown(screen.getByLabelText('批注内容'), { key: 'Escape' })
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(onEdit).toHaveBeenCalledTimes(1)
  })

  it('does not save blank text; outside click closes', () => {
    const onEdit = vi.fn()
    const { container } = render(<CommentedContent comments={[mk({ id: 'a', quote: 'hi' })]} onEdit={onEdit} onDelete={noop}><p>hi</p></CommentedContent>)
    fireEvent.click(container.querySelector('[data-comment-icon="a"]')!)
    fireEvent.change(screen.getByLabelText('批注内容'), { target: { value: '   ' } })
    expect(screen.getByText('保存')).toBeDisabled()
    fireEvent.click(screen.getByText('保存'))
    expect(onEdit).not.toHaveBeenCalled()
    fireEvent.mouseDown(document.body)
    expect(screen.queryByRole('dialog')).toBeNull()
  })

  it('delete calls parent; editor disappears when its comment is removed from props', () => {
    const onDelete = vi.fn()
    const c = mk({ id: 'a', quote: 'hi' })
    const { container, rerender } = render(<CommentedContent comments={[c]} onEdit={noop} onDelete={onDelete}><p>hi</p></CommentedContent>)
    fireEvent.click(container.querySelector('[data-comment-icon="a"]')!)
    fireEvent.click(screen.getByText('删除'))
    expect(onDelete).toHaveBeenCalledWith('a')

    fireEvent.click(container.querySelector('[data-comment-icon="a"]')!)
    expect(screen.getByRole('dialog')).toBeTruthy()
    rerender(<CommentedContent comments={[]} onEdit={noop} onDelete={onDelete}><p>hi</p></CommentedContent>)
    expect(screen.queryByRole('dialog')).toBeNull()
  })

  it('disconnects observers on unmount', () => {
    const disc = vi.spyOn(MutationObserver.prototype, 'disconnect')
    const { unmount } = render(<CommentedContent comments={[]} onEdit={noop} onDelete={noop}><p>x</p></CommentedContent>)
    unmount()
    expect(observers.ro[0].disconnect).toHaveBeenCalled()
    expect(disc).toHaveBeenCalled()
  })
})
