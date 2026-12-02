// Remove terminal-event payloads already published by their message and tool events.

import type { MessageUpdateEvent } from "@earendil-works/pi-coding-agent";

/** Remove the cumulative snapshot, retaining the tool identity for its opening delta. */
export function slimAssistantMessageEvent(event: MessageUpdateEvent["assistantMessageEvent"]) {
  if (event.type === "done" || event.type === "error") return event;
  const { partial, ...deltaEvent } = event;
  if (deltaEvent.type === "toolcall_start") {
    const toolCall = partial.content[deltaEvent.contentIndex];
    if (toolCall?.type !== "toolCall") {
      throw new Error(`toolcall_start content at index ${deltaEvent.contentIndex} is not a tool call`);
    }
    return { ...deltaEvent, type: "toolcall_start" as const, id: toolCall.id, toolName: toolCall.name };
  }
  return deltaEvent;
}

export function messageDelta(event: MessageUpdateEvent, messageId: string) {
  const block = slimAssistantMessageEvent(event.assistantMessageEvent);
  if (block.type === "start" || block.type === "done" || block.type === "error") return undefined;
  const usage = event.message.role === "assistant" ? event.message.usage : undefined;
  const base = { messageId, blockIndex: block.contentIndex, ...(usage ? { usage } : {}) };
  switch (block.type) {
    case "text_start": case "text_delta": case "text_end":
      return { ...base, blockType: "text", delta: block.type === "text_delta" ? block.delta : "" };
    case "thinking_start": case "thinking_delta": case "thinking_end":
      return { ...base, blockType: "thinking", delta: block.type === "thinking_delta" ? block.delta : "" };
    case "toolcall_start":
      return { ...base, blockType: "toolcall", delta: "", blockInfo: { id: block.id, name: block.toolName } };
    case "toolcall_delta": case "toolcall_end":
      return { ...base, blockType: "toolcall", delta: block.type === "toolcall_delta" ? block.delta : "" };
  }
}

export type MessageDelta = NonNullable<ReturnType<typeof messageDelta>>;

/** Select public payload fields, dropping only redundant agent/turn completion bodies. */
export function slimEventPayload(type: string, data: unknown): unknown {
  if (type === "agent_end") {
    // `AgentEndEvent.messages` is typed as required, but it is the whole
    // transcript prefix already delivered by the individual `message_end`
    // events, so only its size is public. Guard the read anyway: the payload is
    // built from an upstream event shape this package does not control.
    const payload = data as { readonly messages?: readonly unknown[] };
    return { messageCount: Array.isArray(payload.messages) ? payload.messages.length : 0 };
  }
  if (type !== "turn_end") return data;
  const payload = data as {
    readonly turnIndex: unknown;
    readonly messageEntryId?: unknown;
    readonly toolResultEntryIds?: unknown;
    readonly outcome?: unknown;
    readonly continue?: unknown;
  };
  return {
    turnIndex: payload.turnIndex,
    messageEntryId: payload.messageEntryId,
    toolResultEntryIds: payload.toolResultEntryIds,
    outcome: payload.outcome,
    continue: payload.continue,
  };
}
