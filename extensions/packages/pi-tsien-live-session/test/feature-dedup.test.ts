import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import { publishLiveFeature } from "pi-tsien-shared/src/lib/live-observer.ts";
import { registerLiveSessionExtension } from "../src/index.ts";
import type { JsonObject } from "../src/protocol.ts";

async function harness(t: TestContext) {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const handlers = new Map<string, (event: unknown, ctx: ExtensionContext) => unknown>();
  const frames: JsonObject[] = [];
  const ctx = {
    mode: "rpc", isIdle: () => true, sessionManager: { getSessionId: () => "session-a" },
  } as unknown as ExtensionContext;
  const pi = {
    on: (name: string, handler: (event: unknown, ctx: ExtensionContext) => unknown) => handlers.set(name, handler),
    events: { on: () => () => {}, emit() {} }, registerCommand() {}, registerTool() {},
  } as unknown as ExtensionAPI;
  let afterSnapshot: (() => void) | undefined;
  registerLiveSessionExtension(pi, {
    createClient: options => {
      afterSnapshot = options.afterSnapshot;
      return {
        start() {}, stop() {}, sendSnapshot() {},
        publish: ({ event }) => { if (event.type === "live_feature_snapshot") frames.push(event.data); },
      };
    },
  });
  t.after(() => { handlers.get("session_shutdown")!({ reason: "quit" }, ctx); });
  await handlers.get("session_start")!({ reason: "startup" }, ctx);
  return {
    flush: () => t.mock.timers.tick(250),
    snapshots: (feature: string) => frames.filter(frame => frame.feature === feature).map(frame => frame.snapshot),
    replay: () => afterSnapshot!(),
  };
}

test("ten equal snapshots across ten windows send once, then stay silent", async t => {
  const h = await harness(t);
  for (let i = 0; i < 10; i++) {
    const task = i % 2 ? { id: "a", count: 2 } : { count: 2, id: "a" };
    publishLiveFeature("schedule", { tasks: [task], generatedAt: i });
    h.flush();
  }
  t.mock.timers.tick(60_000);
  assert.deepEqual(h.snapshots("schedule"), [{ tasks: [{ id: "a", count: 2 }], generatedAt: 0 }]);
});

test("a producer can append to its previously published array", async t => {
  const h = await harness(t);
  const panel = { tasks: ["a"], generatedAt: 1 };
  publishLiveFeature("schedule", panel);
  h.flush();
  panel.tasks.push("b");
  publishLiveFeature("schedule", panel);
  h.flush();
  assert.deepEqual(h.snapshots("schedule"), [{ tasks: ["a"], generatedAt: 1 }, panel]);
});

test("features with the same payload have independent baselines", async t => {
  const h = await harness(t);
  for (const generatedAt of [1, 2]) {
    for (const feature of ["btw", "schedule"] as const) publishLiveFeature(feature, { status: "idle", generatedAt });
    h.flush();
  }
  for (const feature of ["btw", "schedule"]) assert.deepEqual(h.snapshots(feature), [{ status: "idle", generatedAt: 1 }]);
});

test("A to B to A sends all three, but a pending B superseded by A never sends", async t => {
  const h = await harness(t);
  for (const state of ["A", "B", "A"]) {
    publishLiveFeature("btw", { state });
    h.flush();
  }
  publishLiveFeature("btw", { state: "B" });
  publishLiveFeature("btw", { state: "A" });
  h.flush();
  assert.deepEqual(h.snapshots("btw"), [{ state: "A" }, { state: "B" }, { state: "A" }]);
});

test("only the envelope generation stamp is ignored", async t => {
  const h = await harness(t);
  const tasks = [{ updatedAt: 10, generatedAt: 1 }];
  for (const generatedAt of [1, 2]) {
    publishLiveFeature("schedule", { tasks, generatedAt });
    h.flush();
  }
  tasks[0].updatedAt++;
  publishLiveFeature("schedule", { tasks, generatedAt: 3 });
  h.flush();
  tasks[0].generatedAt++;
  publishLiveFeature("schedule", { tasks, generatedAt: 4 });
  h.flush();
  assert.deepEqual(h.snapshots("schedule"), [
    { tasks: [{ updatedAt: 10, generatedAt: 1 }], generatedAt: 1 },
    { tasks: [{ updatedAt: 11, generatedAt: 1 }], generatedAt: 3 },
    { tasks, generatedAt: 4 },
  ]);
});

test("mandatory snapshot replay replaces pending data and becomes the new baseline", async t => {
  const h = await harness(t);
  publishLiveFeature("schedule", { tasks: ["a"], generatedAt: 1 });
  h.flush();
  publishLiveFeature("schedule", { tasks: ["b"], generatedAt: 2 });
  h.replay();
  h.flush();
  h.replay();
  publishLiveFeature("schedule", { tasks: ["b"], generatedAt: 3 });
  h.flush();
  assert.deepEqual(h.snapshots("schedule"), [
    { tasks: ["a"], generatedAt: 1 }, { tasks: ["b"], generatedAt: 2 }, { tasks: ["b"], generatedAt: 2 },
  ]);
});
