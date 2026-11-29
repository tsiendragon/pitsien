import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { useCommentSelection } from '../hooks/useCommentSelection'

function SelectionHarness() {
  const { contextMenu, handleContextMenu } = useCommentSelection('unrelated source')
  return (
    <div onContextMenu={handleContextMenu}>
      <textarea aria-label="Comment source" defaultValue={'first line\nselected quote\nlast line'} />
      <output>{contextMenu ? `${contextMenu.target.start}:${contextMenu.target.end}:${contextMenu.target.quote}` : 'closed'}</output>
    </div>
  )
}

function RepeatedSelectionHarness() {
  const { contextMenu, handleContextMenu } = useCommentSelection('same\n\nsame')
  return <div onContextMenu={handleContextMenu}>
    <p>same</p><p data-testid="second-occurrence">same</p>
    <output>{contextMenu ? `${contextMenu.target.start}:${contextMenu.target.occurrence}` : 'closed'}</output>
  </div>
}

describe('useCommentSelection', () => {
  it('keeps a repeated sentence attached to the selected paragraph and source line', () => {
    render(<RepeatedSelectionHarness />)
    const paragraph = screen.getByTestId('second-occurrence')
    const range = document.createRange()
    range.selectNodeContents(paragraph)
    const selection = window.getSelection()!
    selection.removeAllRanges()
    selection.addRange(range)
    fireEvent.contextMenu(paragraph)
    expect(screen.getByText('3:1')).toBeInTheDocument()
    selection.removeAllRanges()
  })

  it('uses the textarea range even when the page selection is collapsed', () => {
    render(<SelectionHarness />)
    const textarea = screen.getByRole('textbox', { name: 'Comment source' }) as HTMLTextAreaElement
    const start = textarea.value.indexOf('selected quote')
    textarea.setSelectionRange(start, start + 'selected quote'.length)
    vi.spyOn(window, 'getSelection').mockImplementation(() => { throw new Error('page selection should not be read') })

    fireEvent.contextMenu(textarea, { clientX: 12, clientY: 24 })

    expect(screen.getByText('2:2:selected quote')).toBeInTheDocument()
    vi.restoreAllMocks()
  })
})
