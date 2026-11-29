import { act, renderHook, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { useDocumentComments } from '../hooks/useDocumentComments'

const fileCommentsApi = vi.hoisted(() => ({
  loadCurrentFileVersion: vi.fn(),
  loadFileComments: vi.fn(),
  saveFileComments: vi.fn(),
}))

vi.mock('../api/fileComments', () => fileCommentsApi)

describe('useDocumentComments', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    fileCommentsApi.loadFileComments.mockResolvedValue([])
    fileCommentsApi.loadCurrentFileVersion.mockResolvedValue(1)
    fileCommentsApi.saveFileComments.mockResolvedValue(undefined)
  })

  it('saves occurrence and keeps it when editing or deleting another comment', async () => {
    const filePath = '/tmp/spec.md'
    const { result } = renderHook(() => useDocumentComments(filePath))
    await waitFor(() => expect(fileCommentsApi.loadFileComments).toHaveBeenCalledWith(filePath))

    act(() => result.current.addComment(3, 3, 'first note', 'Repeated sentence', 1))
    await waitFor(() => expect(result.current.comments).toHaveLength(1))
    const positionedCommentId = result.current.comments[0].id
    expect(fileCommentsApi.saveFileComments).toHaveBeenLastCalledWith(
      filePath,
      [expect.objectContaining({ id: positionedCommentId, quote: 'Repeated sentence', occurrence: 1 })],
    )

    act(() => result.current.addComment(4, 4, 'second note', 'Repeated sentence', 0))
    await waitFor(() => expect(result.current.comments).toHaveLength(2))

    act(() => result.current.editComment(positionedCommentId, 'edited note'))
    expect(fileCommentsApi.saveFileComments).toHaveBeenLastCalledWith(filePath, [
      expect.objectContaining({ id: positionedCommentId, content: 'edited note', occurrence: 1 }),
      expect.objectContaining({ content: 'second note', occurrence: 0 }),
    ])

    const secondCommentId = result.current.comments.find(comment => comment.id !== positionedCommentId)!.id
    act(() => result.current.deleteComment(secondCommentId))
    expect(fileCommentsApi.saveFileComments).toHaveBeenLastCalledWith(filePath, [
      expect.objectContaining({ id: positionedCommentId, content: 'edited note', occurrence: 1 }),
    ])
  })

  it('omits occurrence when it is not defined', async () => {
    const filePath = '/tmp/without-occurrence.md'
    const { result } = renderHook(() => useDocumentComments(filePath))
    await waitFor(() => expect(fileCommentsApi.loadFileComments).toHaveBeenCalledWith(filePath))

    act(() => result.current.addComment(1, 1, 'note', 'Unique sentence'))
    await waitFor(() => expect(result.current.comments).toHaveLength(1))

    expect(result.current.comments[0]).not.toHaveProperty('occurrence')
    expect(fileCommentsApi.saveFileComments).toHaveBeenLastCalledWith(
      filePath,
      [expect.not.objectContaining({ occurrence: expect.anything() })],
    )
  })
})
