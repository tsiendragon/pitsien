import { fireEvent, render, screen } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import DocumentPreviewModal, { languageForPreview } from '../components/DocumentPreviewModal'
import type { Comment } from '../hooks/usePanelState'

function selectPreviewText(text: string) {
  const node = screen.getByTestId('markdown-preview').firstChild as Text
  const start = node.data.indexOf(text)
  const range = document.createRange()
  range.setStart(node, start)
  range.setEnd(node, start + text.length)
  const selection = window.getSelection()!
  selection.removeAllRanges()
  selection.addRange(range)
}

beforeEach(() => {
  vi.restoreAllMocks()
  window.getSelection()?.removeAllRanges()
  if (typeof Range.prototype.getClientRects !== 'function') {
    Object.defineProperty(Range.prototype, 'getClientRects', { configurable: true, value: () => [] })
  }
})

vi.mock('../components/MarkdownRenderer', () => ({
  default: ({ content, baseFilePath }: { content: string; baseFilePath?: string }) => (
    <div data-testid="markdown-preview" data-base={baseFilePath ?? ''}>{content}</div>
  ),
}))

describe('DocumentPreviewModal', () => {
  it('maps supported source files to their highlighting language', () => {
    expect(languageForPreview('/tmp/config.json')?.id).toBe('json')
    expect(languageForPreview('/tmp/config.yaml')?.label).toBe('YAML')
    expect(languageForPreview('/tmp/app.py')?.id).toBe('python')
    expect(languageForPreview('/tmp/app.ts')?.id).toBe('typescript')
    expect(languageForPreview('/tmp/run.sh')?.id).toBe('bash')
  })

  it('renders TypeScript source with a language-specific code class', () => {
    const { container } = render(
      <DocumentPreviewModal
        filePath="/tmp/app.ts"
        content="const answer: number = 42"
        onClose={() => {}}
      />,
    )

    expect(screen.getByText('TypeScript')).toBeInTheDocument()
    expect(container.querySelector('code.language-typescript')).toBeInTheDocument()
    expect(container.querySelector('code.language-typescript')).toHaveTextContent('const answer')
  })

  it('renders Markdown through the Markdown renderer', () => {
    render(
      <DocumentPreviewModal
        filePath="/tmp/README.md"
        content="# Hello"
        onClose={() => {}}
      />,
    )

    expect(screen.getByText('Markdown')).toBeInTheDocument()
    expect(screen.getByTestId('markdown-preview')).toHaveTextContent('# Hello')
  })

  it('gives the Markdown renderer the file path so relative images resolve', () => {
    render(
      <DocumentPreviewModal
        filePath="/tmp/docs/features.md"
        content="![shot](images/a.png)"
        onClose={() => {}}
      />,
    )

    expect(screen.getByTestId('markdown-preview')).toHaveAttribute('data-base', '/tmp/docs/features.md')
  })

  it('closes on Escape', () => {
    const onClose = vi.fn()
    render(<DocumentPreviewModal filePath="/tmp/a.json" content="{}" onClose={onClose} />)

    fireEvent.keyDown(document, { key: 'Escape' })
    expect(onClose).toHaveBeenCalledTimes(1)
  })

  it('copies the whole file content to the clipboard', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })

    render(<DocumentPreviewModal filePath="/tmp/notes.md" content="# Hello" onClose={() => {}} />)
    fireEvent.click(screen.getByRole('button', { name: '复制文件内容' }))

    await screen.findByText('✓ 已复制')
    expect(writeText).toHaveBeenCalledWith('# Hello')
  })

  describe('inline comments', () => {
    const emptyComments: Comment[] = []
    const commentHandlers = {
      onAddComment: vi.fn(),
      onEditComment: vi.fn(),
      onDeleteComment: vi.fn(),
      onReviewComments: vi.fn(),
    }

    it('keeps existing comments collapsed until opened and sends review separately', () => {
      const comments: Comment[] = [
        { id: 'c1', startLine: 3, endLine: 3, content: 'clarify this', quote: 'Some body text', version: 1, createdAt: '2026-04-14T10:00:00Z' },
      ]
      render(
        <DocumentPreviewModal
          filePath="/tmp/spec.md"
          content={'# Title\n\nSome body text'}
          onClose={() => {}}
          comments={comments}
          {...commentHandlers}
        />
      )
      expect(screen.getByText('1 条批注')).toBeTruthy()
      expect(screen.queryByText('clarify this')).toBeNull()
      expect(screen.queryByText('“Some body text”')).toBeNull()

      fireEvent.click(screen.getByRole('button', { name: '查看批注' }))
      expect(screen.getByText('clarify this')).toBeTruthy()
      expect(screen.getByText('“Some body text”')).toBeTruthy()
      expect(commentHandlers.onReviewComments).not.toHaveBeenCalled()
      fireEvent.click(screen.getByRole('button', { name: '检查并发送' }))
      expect(commentHandlers.onReviewComments).toHaveBeenCalledTimes(1)
    })

    it('adds a comment on the right-clicked sentence', () => {
      const content = '# Title\n\nSome body text'
      const onAddComment = vi.fn()
      const { container } = render(
        <DocumentPreviewModal filePath="/tmp/spec.md" content={content} onClose={() => {}} comments={emptyComments} {...commentHandlers} onAddComment={onAddComment} />
      )
      selectPreviewText('Some body text')
      const contentArea = container.querySelector('.min-h-0.flex-1.overflow-auto.p-4')
      expect(contentArea).toBeTruthy()

      fireEvent.contextMenu(contentArea!)
      fireEvent.click(screen.getByText(/Add Comment/))
      fireEvent.change(screen.getByPlaceholderText(/add a comment/i), { target: { value: 'clarify this' } })
      fireEvent.click(screen.getByRole('button', { name: /^save$/i }))

      expect(onAddComment).toHaveBeenCalledWith(3, 3, 'clarify this', 'Some body text', 0)
      vi.restoreAllMocks()
    })

    it('opens the Markdown selection menu in the document body after selecting text', () => {
      const { container } = render(
        <DocumentPreviewModal
          filePath="/tmp/spec.md"
          content="Some body text"
          onClose={() => {}}
          onAddComment={vi.fn()}
        />,
      )
      const contentArea = container.querySelector('.min-h-0.flex-1.overflow-auto.p-4')!
      const renderedText = screen.getByTestId('markdown-preview').firstChild as Text
      const selection = window.getSelection()!
      selection.removeAllRanges()

      fireEvent.mouseDown(contentArea)
      const range = document.createRange()
      range.setStart(renderedText, 0)
      range.setEnd(renderedText, renderedText.length)
      selection.addRange(range)
      fireEvent.mouseUp(contentArea, { clientX: 60, clientY: 70 })

      expect(screen.getByText(/Add Comment/)).toBeInTheDocument()
      const menu = document.body.querySelector('[data-quote-ui]')
      expect(menu?.parentElement).toBe(document.body)
      expect(menu).toHaveClass('z-[75]')
    })

    it('connects comment markers to the existing edit and delete callbacks', () => {
      const onEditComment = vi.fn()
      const onDeleteComment = vi.fn()
      const comments: Comment[] = [
        { id: 'marker-1', startLine: 1, endLine: 1, content: 'Review this', quote: 'Quoted body', version: 1, createdAt: '2026-04-14T10:00:00Z' },
      ]
      const originalGetClientRects = Object.getOwnPropertyDescriptor(Range.prototype, 'getClientRects')
      Object.defineProperty(Range.prototype, 'getClientRects', {
        configurable: true,
        value: () => [{ left: 20, top: 20, width: 40, height: 16 }],
      })
      const bounds = vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue({
        left: 20, top: 20, right: 40, bottom: 40, width: 20, height: 20, x: 20, y: 20, toJSON: () => ({}),
      } as DOMRect)
      try {
        render(
          <DocumentPreviewModal
            filePath="/tmp/spec.md"
            content="Quoted body"
            onClose={() => {}}
            comments={comments}
            onEditComment={onEditComment}
            onDeleteComment={onDeleteComment}
          />,
        )

        fireEvent.click(document.querySelector('[data-comment-icon="marker-1"]')!)
        fireEvent.change(screen.getByRole('textbox', { name: '批注内容' }), { target: { value: 'Updated review' } })
        fireEvent.click(screen.getByRole('button', { name: '保存' }))
        expect(onEditComment).toHaveBeenCalledWith('marker-1', 'Updated review')

        fireEvent.click(document.querySelector('[data-comment-icon="marker-1"]')!)
        fireEvent.click(screen.getByRole('button', { name: '删除' }))
        expect(onDeleteComment).toHaveBeenCalledWith('marker-1')
      } finally {
        bounds.mockRestore()
        if (originalGetClientRects) Object.defineProperty(Range.prototype, 'getClientRects', originalGetClientRects)
        else delete (Range.prototype as Partial<Range>).getClientRects
      }
    })

    it('does not close the modal when Escape is pressed in the comment textarea', () => {
      const onClose = vi.fn()
      const { container } = render(
        <DocumentPreviewModal
          filePath="/tmp/spec.md"
          content="Some body text"
          onClose={onClose}
          onAddComment={vi.fn()}
        />,
      )
      selectPreviewText('Some body text')
      fireEvent.contextMenu(container.querySelector('.min-h-0.flex-1.overflow-auto.p-4')!)
      fireEvent.click(screen.getByText(/Add Comment/))
      fireEvent.keyDown(screen.getByPlaceholderText(/add a comment/i), { key: 'Escape' })
      expect(onClose).not.toHaveBeenCalled()
      vi.restoreAllMocks()
    })

    it('does not offer commenting when the caller passes no handlers', () => {
      const { container } = render(<DocumentPreviewModal filePath="/tmp/spec.md" content="# Hello" onClose={() => {}} />)
      selectPreviewText('Hello')
      fireEvent.contextMenu(container.querySelector('.min-h-0.flex-1.overflow-auto.p-4')!)
      expect(screen.queryByText(/Add Comment/)).toBeNull()
      vi.restoreAllMocks()
    })
  })
  it('renders HTML artifacts as a live page in a sandboxed iframe with assets inlined as data URIs', async () => {
    vi.stubGlobal('fetch', vi.fn(async (input: any) => {
      const url = String(input)
      if (url.includes(encodeURIComponent('/tmp/report/images/a.png'))) {
        return { ok: true, blob: async () => new Blob(['PNG'], { type: 'image/png' }) } as Response
      }
      return { ok: false, blob: async () => new Blob([]) } as Response
    }))
    try {
      render(
        <DocumentPreviewModal
          filePath="/tmp/report/index.html"
          content={'<html><body><img src="images/a.png"><script>window.x = 1<' + '/script></body></html>'}
          onClose={() => {}}
        />,
      )

      expect(screen.getByText('HTML')).toBeInTheDocument()
      const iframe = await screen.findByTitle('HTML preview')
      expect(iframe.getAttribute('sandbox')).toContain('allow-scripts')
      expect(iframe.getAttribute('srcdoc')).toContain('data:image/png;base64,')
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('switches an HTML artifact between the rendered page and its source', async () => {
    const { container } = render(
      <DocumentPreviewModal
        filePath="/tmp/report/index.html"
        content={'<html><body><h1>Report</h1></body></html>'}
        onClose={() => {}}
      />,
    )

    await screen.findByTitle('HTML preview')
    fireEvent.click(screen.getByRole('button', { name: '源码' }))
    expect(screen.queryByTitle('HTML preview')).toBeNull()
    expect(container.querySelector('code.language-xml')).toHaveTextContent('Report')

    fireEvent.click(screen.getByRole('button', { name: '预览' }))
    expect(await screen.findByTitle('HTML preview')).toBeInTheDocument()
  })
})
