// The reducer stores raw tool argument fragments until message_end supplies parsed arguments.
interface Block {
  type: 'text' | 'thinking' | 'toolcall'
  text: string
  toolName?: string
  toolId?: string
}

interface StreamMessage {
  messageId: string
  blocks: Array<Block | null>
  usage?: unknown
}

function object(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined
}

export function startStream(data: unknown): StreamMessage | undefined {
  const record = object(data)
  const message = object(record?.message)
  const messageId = record?.messageId ?? message?.responseId
  if (message?.role !== 'assistant' || typeof messageId !== 'string') return undefined
  const content = message.content
  const blocks: StreamMessage['blocks'] = typeof content === 'string' ? [{ type: 'text', text: content }]
    : Array.isArray(content) ? content.map(value => {
      const part = object(value)
      if (part?.type === 'text') return { type: 'text', text: String(part.text ?? '') }
      if (part?.type === 'thinking') return { type: 'thinking', text: String(part.thinking ?? '') }
      if (part?.type === 'toolCall') {
        const args = object(part.arguments)
        // An empty argument object at start is a placeholder, not a JSON prefix.
        const text = typeof part.arguments === 'string' ? part.arguments : args && Object.keys(args).length ? JSON.stringify(args) : ''
        return { type: 'toolcall', text,
          ...(typeof part.id === 'string' ? { toolId: part.id } : {}),
          ...(typeof part.name === 'string' ? { toolName: part.name } : {}),
        }
      }
      return null
    }) : []
  return { messageId, blocks, ...(message.usage ? { usage: message.usage } : {}) }
}

export function appendStream(previous: StreamMessage | undefined, value: unknown): StreamMessage | undefined {
  const data = object(value)
  if (!data) return undefined
  const { messageId, blockIndex, blockType, delta, usage } = data
  if (typeof messageId !== 'string' || typeof blockIndex !== 'number' || !Number.isSafeInteger(blockIndex) || blockIndex < 0
    || (blockType !== 'text' && blockType !== 'thinking' && blockType !== 'toolcall') || typeof delta !== 'string') return undefined
  const blocks = previous?.blocks.slice() ?? []
  const block = blocks[blockIndex]
  const info = object(data.blockInfo)
  blocks[blockIndex] = { ...block, type: blockType, text: (block?.text ?? '') + delta,
    ...(typeof info?.name === 'string' ? { toolName: info.name } : {}), ...(typeof info?.id === 'string' ? { toolId: info.id } : {}) }
  return { ...previous, messageId, blocks, ...(usage ? { usage } : {}) }
}

export function accumulatedData(entry: unknown): StreamMessage | undefined {
  const row = object(entry)
  const data = object(row?.data)
  // Only locally reduced entries contain blocks; wire updates carry delta instead.
  return row?.type === 'message_update' && Array.isArray(data?.blocks) ? row.data as StreamMessage : undefined
}

export function streamMessageOf(entry: unknown) {
  const data = accumulatedData(entry)
  if (!data) return undefined
  return { role: 'assistant', content: data.blocks.flatMap((block): Record<string, unknown>[] => {
    if (!block) return []
    if (block.type === 'thinking') return [{ type: 'thinking', thinking: block.text }]
    if (block.type === 'toolcall') {
      let args: unknown = block.text
      try {
        args = JSON.parse(block.text)
      } catch {
        // Keep incomplete JSON visible until the next delta completes it.
      }
      return [{ type: 'toolCall', id: block.toolId, name: block.toolName, arguments: args }]
    }
    return [{ type: 'text', text: block.text }]
  }), usage: data.usage }
}
