// Verify completion payloads shrink without changing rendered message or tool data.
import assert from "node:assert/strict";
import test from "node:test";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { registerLiveSessionExtension } from "../src/index.ts";
import { slimEventPayload } from "../src/payload.ts";
import type { EventMessage, SnapshotMessage } from "../src/protocol.ts";

type Frame = EventMessage | SnapshotMessage;

function harness() {
  const handlers = new Map<string, Array<(event: unknown, ctx: ExtensionContext) => unknown>>();
  const frames: Frame[] = [];
  let ready = false;
  const ctx = {
    mode: "rpc",
    cwd: "/tmp",
    isIdle: () => true,
    isProjectTrusted: () => true,
    getContextUsage: () => undefined,
    ui: { notify() {} },
    sessionManager: {
      getSessionId: () => "session-a",
      getCwd: () => "/tmp",
      getBranch: () => [],
      getEntries: () => [],
      getSessionName: () => undefined,
      getSessionFile: () => undefined,
    },
  } as unknown as ExtensionContext;
  const pi = {
    events: { on: () => () => {}, emit: () => {} },
    on: (name: string, handler: (event: unknown, ctx: ExtensionContext) => unknown) => {
      const registered = handlers.get(name) ?? [];
      registered.push(handler);
      handlers.set(name, registered);
    },
    registerCommand() {},
    registerTool() {},
    getCommands: () => [],
  } as unknown as ExtensionAPI;
  registerLiveSessionExtension(pi, {
    identity: { processInstanceId: "process-a", startedAt: 1 },
    statusHeartbeatMs: 60_000,
    createClient: options => ({
      start() { ready = true; },
      isReady: () => ready,
      publish: message => { if (ready) frames.push(message); },
      sendSnapshot() {
        if (!ready) return;
        frames.push(options.getSnapshot());
        options.afterSnapshot?.();
      },
      stop() { ready = false; },
    }),
  });
  const fire = async (name: string, event: unknown): Promise<void> => {
    for (const handler of handlers.get(name) ?? []) await handler(event, ctx);
  };
  const events = (): EventMessage[] => frames.flatMap(frame => frame.type === "event" ? [frame] : []);
  const event = (type: string): EventMessage => {
    const matches = events().filter(frame => frame.event.type === type);
    assert.equal(matches.length, 1);
    return matches[0] as EventMessage;
  };
  return {
    events,
    event,
    fire,
    start: () => fire("session_start", { reason: "startup" }),
    shutdown: () => fire("session_shutdown", { reason: "quit" }),
  };
}

test("agent_end keeps its signal and replaces messages with a count", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  await h.fire("agent_end", { messages: [{ role: "user" }, { role: "assistant" }] });

  const frame = h.event("agent_end");
  assert.equal(frame.sequence, 1);
  assert.deepEqual(frame.event.data, { messageCount: 2 });
  assert.equal("messages" in frame.event.data, false);
});

test("agent_end tolerates a missing messages field", () => {
  assert.deepEqual(slimEventPayload("agent_end", {}), { messageCount: 0 });
  assert.deepEqual(slimEventPayload("agent_end", { messages: undefined }), { messageCount: 0 });
  assert.deepEqual(slimEventPayload("agent_end", { messages: "not-an-array" }), { messageCount: 0 });
});

test("turn_end keeps only its identity and outcome fields", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  await h.fire("turn_end", {
    turnIndex: 3,
    message: { role: "assistant", content: [{ type: "text", text: "duplicate" }] },
    toolResults: [{ toolCallId: "tool-a", content: [{ type: "text", text: "duplicate" }] }],
    entries: [{ id: "entry-a" }],
    messageEntryId: "entry-a",
    toolResultEntryIds: ["entry-b"],
    outcome: "completed",
    continue: false,
  });

  const frame = h.event("turn_end");
  assert.equal(frame.sequence, 1);
  assert.deepEqual(frame.event.data, {
    turnIndex: 3,
    messageEntryId: "entry-a",
    toolResultEntryIds: ["entry-b"],
    outcome: "completed",
    continue: false,
  });
  assert.equal("message" in frame.event.data, false);
  assert.equal("toolResults" in frame.event.data, false);
  assert.equal("entries" in frame.event.data, false);
});

test("tool_execution_end retains its complete result", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  const payload = {
    toolCallId: "tool-a",
    toolName: "read",
    result: {
      content: [{ type: "text", text: "complete tool output" }],
      details: { path: "/tmp/example.ts", lines: 42 },
    },
    isError: false,
  };
  await h.fire("tool_execution_end", payload);

  assert.deepEqual(h.event("tool_execution_end").event.data, payload);
});

test("message_end retains thinking text verbatim", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  const thinking = "  First line.\n\nSecond line with trailing space. ";
  await h.fire("message_end", {
    message: {
      role: "assistant",
      content: [{ type: "thinking", thinking }, { type: "text", text: "answer" }],
    },
  });

  const message = h.event("message_end").event.data.message as {
    content: Array<{ type: string; thinking?: string }>;
  };
  assert.equal(message.content[0]?.thinking, thinking);
  assert.deepEqual(h.events().map(frame => frame.event.type), ["summary_update", "message_end"]);
});
