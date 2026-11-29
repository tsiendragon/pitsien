import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { stripMd } from '../utils/reviewComments'
import { MaterialIcon } from './MaterialIcon'

export interface AnchoredComment {
  id: string
  content: string
  quote?: string
  /** Zero-based matching occurrence within the rendered content. */
  occurrence?: number
  startLine?: number
  endLine?: number
}

interface CommentedContentProps {
  children: ReactNode
  comments: AnchoredComment[]
  onEdit: (id: string, content: string) => void
  onDelete: (id: string) => void
  sourceText?: string
  className?: string
}

interface Rect { left: number; top: number; width: number; height: number }
interface Placed { id: string; rects: Rect[]; iconTop: number }

const GUTTER = 32
const ICON = 24
const QUOTE_UI = 'data-quote-ui'
const ELLIPSIS = /(…|\.{3})\s*$/

/** Collapse whitespace; map each normalized char back to its (node, offset). */
function flatten(root: HTMLElement) {
  const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT)
  let text = ''
  const map: { node: Text; offset: number }[] = []
  let previousBlock: Element | null = null
  for (let n = walker.nextNode() as Text | null; n; n = walker.nextNode() as Text | null) {
    if (n.parentElement?.closest(`[${QUOTE_UI}],button,textarea,script,style,svg,[aria-hidden="true"]`)) continue
    const block = n.parentElement?.closest('p,li,div,pre,h1,h2,h3,h4,h5,h6,td,th,blockquote') ?? null
    if (n.data.trim() && previousBlock && block !== previousBlock && !text.endsWith(' ')) {
      text += ' '
      map.push({ node: n, offset: 0 })
    }
    if (n.data.trim()) previousBlock = block
    const raw = n.data
    for (let i = 0; i < raw.length; i++) {
      if (/\s/.test(raw[i])) {
        if (text.length === 0 || text.endsWith(' ')) continue
        text += ' '
      } else text += raw[i]
      map.push({ node: n, offset: i })
    }
  }
  return { text, map }
}

function normalizeQuote(quote: string) {
  const trimmed = quote.trim()
  const prefixOnly = ELLIPSIS.test(trimmed)
  const body = (prefixOnly ? trimmed.replace(ELLIPSIS, '') : trimmed).replace(/\s+/g, ' ').trim()
  return body
}

function allIndexes(hay: string, needle: string) {
  const out: number[] = []
  if (!needle) return out
  for (let i = hay.indexOf(needle); i >= 0; i = hay.indexOf(needle, i + 1)) out.push(i)
  return out
}

/** Which occurrence (0-based) of the quote in sourceText sits on the given lines. */
function occurrenceFromLines(sourceText: string, needle: string, start: number, end: number) {
  let text = ''
  const lineAt: number[] = []
  for (const [index, line] of sourceText.split('\n').entries()) {
    const clean = stripMd(line).replace(/\s+/g, ' ').trim()
    if (!clean) continue
    if (text) { text += ' '; lineAt.push(index + 1) }
    text += clean
    for (let offset = 0; offset < clean.length; offset++) lineAt.push(index + 1)
  }
  return allIndexes(text, needle).findIndex(at => lineAt[at] >= start && lineAt[at] <= end)
}

function locate(root: HTMLElement, c: AnchoredComment, sourceText?: string): Range | null {
  if (!c.quote) return null
  const needle = normalizeQuote(c.quote)
  if (!needle) return null
  const { text, map } = flatten(root)
  const hits = allIndexes(text, needle)
  if (!hits.length) return null
  let idx = 0
  if (c.occurrence !== undefined) idx = Math.max(0, c.occurrence)
  else if (sourceText && c.startLine !== undefined) {
    const p = occurrenceFromLines(sourceText, needle, c.startLine, c.endLine ?? c.startLine)
    if (p >= 0) idx = p
    else if (hits.length > 1) return null
  }
  const at = hits[idx]
  if (at === undefined) return null
  const first = map[at]
  const last = map[at + needle.length - 1]
  if (!first || !last) return null
  const range = document.createRange()
  range.setStart(first.node, first.offset)
  range.setEnd(last.node, last.offset + 1)
  return range
}

function layout(wrap: HTMLElement, content: HTMLElement, comments: AnchoredComment[], sourceText?: string): Placed[] {
  const base = wrap.getBoundingClientRect()
  const placed: Placed[] = []
  for (const c of comments) {
    const range = locate(content, c, sourceText)
    if (!range || typeof range.getClientRects !== 'function') continue
    const rects = Array.from(range.getClientRects())
      .filter(r => r.width > 0 || r.height > 0)
      .map(r => ({ left: r.left - base.left, top: r.top - base.top, width: r.width, height: r.height }))
    if (!rects.length) continue
    placed.push({ id: c.id, rects, iconTop: rects[0].top })
  }
  // Stack icons that would share a row so none covers another.
  placed.sort((a, b) => a.iconTop - b.iconTop)
  let nextFree = -Infinity
  for (const p of placed) {
    p.iconTop = Math.max(p.iconTop, nextFree)
    nextFree = p.iconTop + ICON + 2
  }
  return placed
}

interface EditorProps {
  comment: AnchoredComment
  anchor: { x: number; y: number }
  onSave: (content: string) => void
  onDelete: () => void
  onClose: () => void
}

function CommentEditor({ comment, anchor, onSave, onDelete, onClose }: EditorProps) {
  const [value, setValue] = useState(comment.content)
  const box = useRef<HTMLDivElement>(null)
  const ta = useRef<HTMLTextAreaElement>(null)

  useEffect(() => { ta.current?.focus() }, [])
  useEffect(() => {
    const down = (e: MouseEvent) => { if (!box.current?.contains(e.target as Node)) onClose() }
    const key = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.preventDefault()
      e.stopPropagation()
      onClose()
    }
    document.addEventListener('mousedown', down)
    document.addEventListener('keydown', key, true)
    return () => {
      document.removeEventListener('mousedown', down)
      document.removeEventListener('keydown', key, true)
    }
  }, [onClose])

  const save = () => { if (value.trim()) onSave(value.trim()) }
  const left = Math.max(12, Math.min(anchor.x - 340, window.innerWidth - 372))
  return createPortal(
    <div
      ref={box}
      {...{ [QUOTE_UI]: '' }}
      role="dialog"
      aria-label="编辑批注"
      data-comment-editor=""
      style={{ position: 'fixed', left, top: Math.max(12, Math.min(anchor.y, window.innerHeight - 240)) }}
      className="z-[76] max-h-[calc(100dvh-24px)] w-[min(360px,calc(100vw-24px))] overflow-y-auto rounded-lg border border-border bg-card p-2 shadow-xl"
      onKeyDown={event => { if (event.key === 'Escape') { event.stopPropagation(); event.preventDefault(); onClose() } }}
    >
      {comment.quote && (
        <div className="mb-1 max-h-16 overflow-auto break-words text-2xs text-muted" title={comment.quote}>“{comment.quote}”</div>
      )}
      <textarea
        ref={ta}
        rows={3}
        aria-label="批注内容"
        className="w-full resize-none rounded border border-border bg-bg px-2 py-1 text-meta text-text outline-none focus:border-accent"
        value={value}
        onChange={e => setValue(e.target.value)}
      />
      <div className="mt-1 flex items-center gap-1">
        <button type="button" className="cursor-pointer rounded border border-border px-2 py-0.5 text-2xs text-muted" onClick={onDelete}>删除</button>
        <div className="ml-auto flex gap-1">
          <button type="button" className="cursor-pointer rounded border border-accent px-2 py-0.5 text-2xs text-accent disabled:opacity-40" disabled={!value.trim()} onClick={save}>保存</button>
          <button type="button" className="cursor-pointer rounded border border-border px-2 py-0.5 text-2xs text-muted" onClick={onClose}>取消</button>
        </div>
      </div>
    </div>,
    document.body,
  )
}

export default function CommentedContent({ children, comments, onEdit, onDelete, sourceText, className }: CommentedContentProps) {
  const wrapRef = useRef<HTMLDivElement>(null)
  const contentRef = useRef<HTMLDivElement>(null)
  const [placed, setPlaced] = useState<Placed[]>([])
  const [editing, setEditing] = useState<{ id: string; x: number; y: number } | null>(null)
  const latest = useRef({ comments, sourceText })
  latest.current = { comments, sourceText }

  const measure = useCallback(() => {
    const wrap = wrapRef.current
    const content = contentRef.current
    if (!wrap || !content) return
    const next = layout(wrap, content, latest.current.comments, latest.current.sourceText)
    setPlaced(prev => (JSON.stringify(prev) === JSON.stringify(next) ? prev : next))
  }, [])

  useLayoutEffect(() => { measure() }, [measure, comments, sourceText, children])

  useLayoutEffect(() => {
    const wrap = wrapRef.current
    const content = contentRef.current
    if (!wrap || !content) return
    const ro = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(() => measure())
    ro?.observe(wrap)
    // Observe only the body; the overlay lives outside it so our own marks never retrigger us.
    const mo = new MutationObserver(() => measure())
    mo.observe(content, { childList: true, subtree: true, characterData: true })
    content.addEventListener('scroll', measure, true)
    window.addEventListener('resize', measure)
    return () => {
      ro?.disconnect(); mo.disconnect()
      content.removeEventListener('scroll', measure, true)
      window.removeEventListener('resize', measure)
    }
  }, [measure])

  const byId = new Map(comments.map(c => [c.id, c]))
  const current = editing ? byId.get(editing.id) : undefined
  const close = useCallback(() => setEditing(null), [])

  return (
    <div ref={wrapRef} className={`relative ${className ?? ''}`} style={{ paddingRight: GUTTER }}>
      <div ref={contentRef}>{children}</div>
      <div aria-hidden={false} className="pointer-events-none absolute inset-0">
        {placed.map(p => p.rects.map((r, i) => (
          <span
            key={`${p.id}-${i}`}
            data-comment-underline={p.id}
            className="pointer-events-none absolute border-b-2 border-accent"
            style={{ left: r.left, top: r.top, width: r.width, height: r.height }}
          />
        )))}
        {placed.map(p => (
          <button
            key={`icon-${p.id}`}
            type="button"
            {...{ [QUOTE_UI]: '' }}
            data-comment-icon={p.id}
            aria-label="查看批注"
            title={byId.get(p.id)?.content}
            className="pointer-events-auto absolute flex cursor-pointer items-center justify-center rounded border border-accent bg-card text-2xs text-accent"
            style={{ right: 4, top: p.iconTop, width: ICON, height: ICON }}
            onClick={e => {
              const b = e.currentTarget.getBoundingClientRect()
              setEditing({ id: p.id, x: b.left, y: b.top })
            }}
          >
            <MaterialIcon name="edit" className="h-3.5 w-3.5" />
          </button>
        ))}
      </div>
      {editing && current && (
        <CommentEditor
          key={`${current.id}:${current.content}`}
          comment={current}
          anchor={editing}
          onClose={close}
          onSave={content => { onEdit(current.id, content); setEditing(null) }}
          onDelete={() => { onDelete(current.id); setEditing(null) }}
        />
      )}
    </div>
  )
}
