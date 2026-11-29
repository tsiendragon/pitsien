import { useCallback, useEffect, useRef, useState } from 'react'
import { normalizeQuote, quoteOccurrenceBefore, resolveSelectionToLines } from '../utils/reviewComments'

export interface CommentTarget {
  start: number
  end: number
  quote?: string
  occurrence?: number
}

export interface CommentContextMenu {
  x: number
  y: number
  target: CommentTarget
}

type MouseSelectionSnapshot = {
  kind: 'textarea'
  textarea: HTMLTextAreaElement
  start: number
  end: number
  text: string
} | {
  kind: 'page'
  anchorNode: Node | null
  anchorOffset: number
  focusNode: Node | null
  focusOffset: number
  text: string
}

/**
 * Selection → comment target plumbing shared by the side panel and the
 * full-screen preview: a selected sentence opens a menu whose target is the
 * source line range plus the quoted sentence. Callers own the pending comment
 * input state; the hook only resolves what the user selected.
 */
export function useCommentSelection(content: string) {
  const [contextMenu, setContextMenu] = useState<CommentContextMenu | null>(null)
  const mouseDownSelection = useRef<MouseSelectionSnapshot | null>(null)

  /** Absolute-positioned menu must not overflow the viewport. */
  const clampedMenuStyle = contextMenu
    ? { top: Math.max(12, Math.min(contextMenu.y, window.innerHeight - 160)), left: Math.max(12, Math.min(contextMenu.x, window.innerWidth - 260)) }
    : undefined

  /** Resolve a rendered selection text (HTML preview iframe bridge) to a target. */
  const targetFromText = useCallback((text: string, occurrence?: number): CommentTarget => {
    const { startLine, endLine } = resolveSelectionToLines(content, text, occurrence)
    return { start: startLine, end: endLine, quote: normalizeQuote(text), ...(occurrence === undefined ? {} : { occurrence }) }
  }, [content])

  const targetFromSelection = useCallback((container: HTMLElement, selection: Selection): CommentTarget => {
    const prefix = selection.getRangeAt(0).cloneRange()
    prefix.selectNodeContents(container)
    const range = selection.getRangeAt(0)
    prefix.setEnd(range.startContainer, range.startOffset)
    const text = selection.toString()
    return targetFromText(text, quoteOccurrenceBefore(prefix.toString(), normalizeQuote(text) ?? ''))
  }, [targetFromText])

  const handleContextMenu = useCallback((event: React.MouseEvent) => {
    const container = event.currentTarget as HTMLElement
    const textarea = container.querySelector('textarea')
    if (textarea && event.target === textarea && textarea.selectionStart !== textarea.selectionEnd) {
      const startOffset = textarea.selectionStart
      const endOffset = textarea.selectionEnd
      const selectedText = textarea.value.slice(startOffset, endOffset)
      if (!selectedText.trim()) return
      const start = textarea.value.slice(0, startOffset).split('\n').length
      const end = textarea.value.slice(0, endOffset).split('\n').length
      event.preventDefault()
      setContextMenu({ x: event.clientX, y: event.clientY, target: { start, end, quote: normalizeQuote(selectedText), occurrence: quoteOccurrenceBefore(textarea.value.slice(0, startOffset), normalizeQuote(selectedText) ?? '') } })
      return
    }

    const selection = window.getSelection()
    const selectedText = selection?.toString() ?? ''
    if (!selection || selection.isCollapsed || !selectedText.trim()) return
    if (!selection.anchorNode || !selection.focusNode || !container.contains(selection.anchorNode) || !container.contains(selection.focusNode)) return
    event.preventDefault()
    setContextMenu({ x: event.clientX, y: event.clientY, target: targetFromSelection(container, selection) })
  }, [targetFromSelection])

  const handleMouseDown = useCallback((event: React.MouseEvent) => {
    const container = event.currentTarget as HTMLElement
    const textarea = container.querySelector('textarea')
    if (textarea && event.target === textarea && textarea.selectionStart !== textarea.selectionEnd) {
      mouseDownSelection.current = {
        kind: 'textarea',
        textarea,
        start: textarea.selectionStart,
        end: textarea.selectionEnd,
        text: textarea.value.slice(textarea.selectionStart, textarea.selectionEnd),
      }
      return
    }
    const selection = window.getSelection()
    mouseDownSelection.current = selection ? {
      kind: 'page',
      anchorNode: selection.anchorNode,
      anchorOffset: selection.anchorOffset,
      focusNode: selection.focusNode,
      focusOffset: selection.focusOffset,
      text: selection.toString(),
    } : null
  }, [])

  const handleMouseUp = useCallback((event: React.MouseEvent) => {
    const container = event.currentTarget as HTMLElement
    const textarea = container.querySelector('textarea')
    let target: CommentTarget | null = null
    let textareaSelection: { start: number; end: number; text: string } | null = null

    if (textarea && event.target === textarea && textarea.selectionStart !== textarea.selectionEnd) {
      const startOffset = textarea.selectionStart
      const endOffset = textarea.selectionEnd
      const selectedText = textarea.value.slice(startOffset, endOffset)
      if (selectedText.trim()) {
        const start = textarea.value.slice(0, startOffset).split('\n').length
        const end = textarea.value.slice(0, endOffset).split('\n').length
        target = { start, end, quote: normalizeQuote(selectedText), occurrence: quoteOccurrenceBefore(textarea.value.slice(0, startOffset), normalizeQuote(selectedText) ?? '') }
        textareaSelection = { start: startOffset, end: endOffset, text: selectedText }
      }
    } else {
      const selection = window.getSelection()
      const selectedText = selection?.toString() ?? ''
      if (
        selection && !selection.isCollapsed && selectedText.trim() &&
        selection.anchorNode && selection.focusNode &&
        container.contains(selection.anchorNode) && container.contains(selection.focusNode)
      ) target = targetFromSelection(container, selection)
    }

    if (!target) return
    const previous = mouseDownSelection.current
    const selection = window.getSelection()
    const sameAsMouseDown = textareaSelection
      ? previous?.kind === 'textarea' && previous.textarea === textarea &&
        previous.start === textareaSelection.start && previous.end === textareaSelection.end &&
        previous.text === textareaSelection.text
      : previous?.kind === 'page' &&
        previous.anchorNode === selection?.anchorNode && previous.anchorOffset === selection?.anchorOffset &&
        previous.focusNode === selection?.focusNode && previous.focusOffset === selection?.focusOffset &&
        previous.text === (selection?.toString() ?? '')
    if (sameAsMouseDown) return

    event.preventDefault()
    setContextMenu({ x: event.clientX, y: event.clientY, target })
  }, [targetFromSelection])

  const closeContextMenu = useCallback(() => setContextMenu(null), [])

  useEffect(() => {
    if (!contextMenu) return
    const onClick = () => closeContextMenu()
    const onKeyDown = (event: KeyboardEvent) => { if (event.key === 'Escape') closeContextMenu() }
    document.addEventListener('mousedown', onClick)
    document.addEventListener('keydown', onKeyDown)
    return () => {
      document.removeEventListener('mousedown', onClick)
      document.removeEventListener('keydown', onKeyDown)
    }
  }, [contextMenu, closeContextMenu])

  return { contextMenu, clampedMenuStyle, targetFromText, handleContextMenu, handleMouseDown, handleMouseUp, closeContextMenu }
}
