import { createContext, useContext, type ReactNode } from 'react'
import type { ReviewItem } from '../utils/reviewComments'
import CommentedContent from './CommentedContent'

export interface ConversationComment extends ReviewItem {
  entryId?: string
  role?: string
  occurrence?: number
}

interface ConversationCommentsValue {
  comments: ConversationComment[]
  onEdit: (id: string, content: string) => void
  onDelete: (id: string) => void
}

const ConversationCommentsContext = createContext<ConversationCommentsValue | null>(null)
export const ConversationCommentsProvider = ConversationCommentsContext.Provider

/** Share pending comments with the same message, including its reading-window portal. */
export function ConversationCommentedContent({
  children, entryId, role,
}: { children: ReactNode; entryId?: string; role?: string }) {
  const context = useContext(ConversationCommentsContext)
  const comments = context?.comments.filter(comment =>
    Boolean(entryId) && comment.entryId === entryId && (!comment.role || comment.role === role),
  ) ?? []

  if (!context || !entryId) return <>{children}</>
  return (
    <CommentedContent comments={comments} onEdit={context.onEdit} onDelete={context.onDelete}>
      {children}
    </CommentedContent>
  )
}
