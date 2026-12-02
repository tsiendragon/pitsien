// Verifies throttled stream updates preserve event order and continuous sequences.
import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { registerLiveSessionExtension } from "../src/index.ts";
import type { LiveSessionClientOptions } from "../src/client.ts";
import type { EventMessage, SnapshotMessage } from "../src/protocol.ts";

const FLUSH_WAIT_MS = 1_050;

type Frame = EventMessage | SnapshotMessage;

function harness() {
  const bus = new EventEmitter();
  const handlers = new Map<string, Array<(event: unknown, ctx: ExtensionContext) => unknown>>();
  const frames: Frame[] = [];
  let clientOptions: LiveSessionClientOptions | undefined;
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
    events: {
      on: (channel: string, handler: (data: unknown) => void) => {
        bus.on(channel, handler);
        return () => bus.off(channel, handler);
      },
      emit: (channel: string, data: unknown) => bus.emit(channel, data),
    },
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
    createClient: options => {
      clientOptions = options;
      return {
        start() { ready = true; },
        isReady: () => ready,
        publish: message => { if (ready) frames.push(message); },
        sendSnapshot() {
          if (!ready) return;
          frames.push(options.getSnapshot());
          options.afterSnapshot?.();
        },
        stop() { ready = false; },
      };
    },
  });
  const fire = async (name: string, event: unknown): Promise<void> => {
    for (const handler of handlers.get(name) ?? []) await handler(event, ctx);
  };
  return {
    frames,
    fire,
    start: () => fire("session_start", { reason: "startup" }),
    shutdown: () => fire("session_shutdown", { reason: "quit" }),
    sendSnapshot: () => {
      const snapshot = clientOptions?.getSnapshot();
      if (snapshot) frames.push(snapshot);
    },
    disconnect: () => {
      ready = false;
      clientOptions?.onDisconnected?.();
    },
    events: () => frames.flatMap(frame => frame.type === "event" ? [frame] : []),
  };
}

function messageUpdate(id: string, chunk: number): unknown {
  return {
    message: { role: "assistant", responseId: id, content: [{ type: "text", text: `chunk-${chunk}` }] },
    assistantMessageEvent: { type: "text_delta", contentIndex: 0, delta: `chunk-${chunk}` },
    id,
  };
}

test("ten same-key message updates flush once with a continuous sequence", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  await h.fire("turn_start", { turnIndex: 0 });
  for (let index = 0; index < 10; index += 1) {
    await h.fire("message_update", messageUpdate("message-a", index));
  }
  assert.equal(h.events().length, 1, "updates remain pending until the throttle expires");

  await delay(FLUSH_WAIT_MS);
  await h.fire("turn_end", { turnIndex: 0 });
  const events = h.events();
  assert.deepEqual(events.map(frame => frame.sequence), [1, 2, 3]);
  assert.deepEqual(events.map(frame => frame.event.type), ["turn_start", "message_update", "turn_end"]);
  assert.deepEqual(events[1]?.event.data, { messageId: "message-a", blockIndex: 0, blockType: "text",
    delta: Array.from({ length: 10 }, (_, i) => `chunk-${i}`).join("") });
});

test("a non-coalesced event flushes pending updates before taking its sequence", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  await h.fire("turn_start", { turnIndex: 0 });
  await h.fire("message_update", messageUpdate("message-a", 0));
  await h.fire("message_update", messageUpdate("message-a", 1));
  const message = { role: "assistant", responseId: "message-a", content: [{ type: "text", text: "corrected" }] };
  await h.fire("message_end", { message });
  const events = h.events();
  assert.deepEqual(events.map(frame => frame.sequence), events.map((_, i) => i + 1));
  assert.deepEqual(events.filter(f => f.event.type.startsWith("message_")).map(f => f.event.type), ["message_update", "message_end"]);
  assert.equal(events[1]?.event.data.delta, "chunk-0chunk-1");
  assert.deepEqual(events.at(-1)?.event.data, { messageId: "message-a", message });
});

test("different message keys retain one latest frame each", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  await h.fire("message_update", messageUpdate("message-a", 0));
  await h.fire("message_update", messageUpdate("message-b", 0));
  await h.fire("message_update", messageUpdate("message-a", 1));
  await h.fire("message_update", messageUpdate("message-b", 1));
  await delay(FLUSH_WAIT_MS);

  const events = h.events();
  assert.deepEqual(events.map(frame => frame.sequence), [1, 2]);
  assert.deepEqual(events.map(frame => frame.event.data.messageId), ["message-a", "message-b"]);
  for (const frame of events) {
    assert.equal(frame.event.data.delta, "chunk-0chunk-1");
  }
});

test("tool execution updates are throttled by tool key", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  for (let index = 0; index < 10; index += 1) {
    await h.fire("tool_execution_update", { toolCallId: "tool-a", output: `output-${index}` });
  }
  assert.equal(h.events().length, 0);
  await delay(FLUSH_WAIT_MS);

  const events = h.events();
  assert.equal(events.length, 1);
  assert.equal(events[0]?.sequence, 1);
  assert.equal(events[0]?.event.type, "tool_execution_update");
  assert.equal(events[0]?.event.data.toolCallId, "tool-a");
  assert.equal(events[0]?.event.data.output, "output-9");
});

test("snapshot creation flushes updates and disconnect drops pending data", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  await h.fire("message_update", messageUpdate("message-a", 0));
  h.sendSnapshot();
  assert.deepEqual(h.events().map(frame => frame.sequence), [1]);
  assert.equal(h.frames[1]?.type, "snapshot");
  assert.equal(h.frames[1]?.sequence, 1);

  h.frames.length = 0;
  await h.fire("message_update", messageUpdate("message-b", 0));
  h.disconnect();
  await delay(FLUSH_WAIT_MS);
  assert.deepEqual(h.frames, []);
});

test("id-less provider uses a stable key through end; blocks retain their own deltas", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  const message = { role: "assistant", content: [{ type: "text", text: "Reading" },
    { type: "toolCall", id: "call-a", name: "read", arguments: {} }], usage: { output: 3 } };
  await h.fire("message_start", { message: { role: "assistant", content: [] } });
  for (const event of [
    { type: "text_delta", contentIndex: 0, delta: "Read" },
    { type: "toolcall_start", contentIndex: 1 },
    { type: "toolcall_delta", contentIndex: 1, delta: "{}" },
    { type: "text_delta", contentIndex: 0, delta: "ing" },
    { type: "text_end", contentIndex: 0, content: "Reading" },
  ]) await h.fire("message_update", { message, assistantMessageEvent: { ...event, partial: message } });
  await h.fire("message_end", { message });
  const messageId = h.events()[0]?.event.data.messageId;
  assert.equal(typeof messageId, "string");
  assert.deepEqual(h.events().filter(f => f.event.type === "message_update").map(f => f.event.data), [
    { messageId, blockIndex: 0, blockType: "text", delta: "Reading", usage: message.usage },
    { messageId, blockIndex: 1, blockType: "toolcall", blockInfo: { id: "call-a", name: "read" }, delta: "{}", usage: message.usage },
  ]);
  assert.equal(h.events().at(-1)?.event.data.messageId, messageId);
});

test("wire bytes for 20 updates of 500 ASCII characters", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  const delta = "x".repeat(500);
  const bytes = (frame: unknown) => Buffer.byteLength(JSON.stringify(frame));
  let original = 0, slim = 0, incremental = 0;
  for (let i = 1; i <= 20; i++) {
    const messageId = "message-a";
    const message = { role: "assistant", responseId: messageId, content: [{ type: "text", text: delta.repeat(i) }] };
    const block = { type: "text_delta", contentIndex: 0, delta };
    await h.fire("message_update", { message, assistantMessageEvent: { ...block, partial: message } });
    h.sendSnapshot(); // separate flush windows without wall-clock delays
    const frame = h.events().at(-1)!;
    assert.equal(frame.event.data.delta, delta);
    incremental += bytes(frame);
    const oldBytes = (assistantMessageEvent: unknown) => bytes({ ...frame, event: { ...frame.event, data: { messageId, message, assistantMessageEvent } } });
    original += oldBytes({ ...block, partial: message });
    slim += oldBytes(block);
  }
  t.diagnostic(JSON.stringify({ original, slim, incremental }));
  assert.ok(incremental < slim * 0.15);
});

test("tool execution updates without a tool call id are sent individually", async t => {
  const h = harness();
  t.after(h.shutdown);
  await h.start();
  await h.fire("tool_execution_update", { output: "output-0" });
  await h.fire("tool_execution_update", { output: "output-1" });

  const events = h.events();
  assert.equal(events.length, 2);
  assert.deepEqual(events.map(frame => frame.sequence), [1, 2]);
  assert.deepEqual(events.map(frame => frame.event.data.output), ["output-0", "output-1"]);
  await delay(FLUSH_WAIT_MS);
  assert.equal(h.events().length, 2, "nothing left pending after the window");
});
