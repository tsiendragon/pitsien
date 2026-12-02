import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import subagentWorkbench from "../src/index.ts";
import { WorkbenchJobRegistry, type WorkbenchWaitOptions } from "../src/job-registry.ts";
import { WorkbenchController, type WorkbenchJobWait } from "../src/workbench-controller.ts";

function runningJob(registry: WorkbenchJobRegistry, workId: string): void {
  registry.create({ workId, kind: "agent", label: workId, background: true });
  registry.start(workId);
}

test("wait returns aborted within 100ms and leaves the job running", async () => {
  const registry = new WorkbenchJobRegistry();
  runningJob(registry, "work-abort");
  const abort = new AbortController();
  const startedAt = Date.now();
  const pending = registry.wait(["work-abort"], "all", 60_000, { signal: abort.signal });
  abort.abort();

  const result = await pending;
  assert.equal(result.outcome, "aborted");
  assert.ok(Date.now() - startedAt < 100);
  assert.equal(registry.get("work-abort")?.status, "running");
});

test("wait notices an abort between the entrance check and listener registration", async () => {
  const registry = new WorkbenchJobRegistry();
  runningJob(registry, "work-race");
  const abort = new AbortController();
  const original = abort.signal.addEventListener.bind(abort.signal);
  test.mock.method(abort.signal, "addEventListener", (...args: Parameters<AbortSignal["addEventListener"]>) => {
    original(...args);
    abort.abort();
  });

  const result = await registry.wait(["work-race"], "all", 60_000, { signal: abort.signal });
  assert.equal(result.outcome, "aborted");
  assert.equal(registry.get("work-race")?.status, "running");
});

test("wait yields within one second when yieldReason becomes defined", async () => {
  const registry = new WorkbenchJobRegistry();
  runningJob(registry, "work-yield");
  let reason: string | undefined;
  const startedAt = Date.now();
  const pending = registry.wait(["work-yield"], "all", 60_000, {
    yieldReason: () => reason,
  });
  const setReason = setTimeout(() => { reason = "user_message_queued"; }, 10);
  const keepAlive = setTimeout(() => {}, 1_000);

  const result = await pending;
  clearTimeout(setReason);
  clearTimeout(keepAlive);
  assert.equal(result.outcome, "yielded");
  assert.equal(result.yieldReason, "user_message_queued");
  assert.ok(Date.now() - startedAt < 1_000);
  assert.equal(registry.get("work-yield")?.status, "running");
});

test("wait settles immediately and preserves snapshots", async () => {
  const registry = new WorkbenchJobRegistry();
  runningJob(registry, "work-settled");
  registry.settle("work-settled", { status: "completed", result: { output: "done" } });

  const result = await registry.wait(["work-settled"], "all", 60_000, {
    signal: AbortSignal.abort(),
    yieldReason: () => "user_message_queued",
  });
  assert.equal(result.outcome, "settled");
  assert.equal(result.snapshots[0]?.status, "completed");
});

test("subagent_results omits timeoutMs with a 30-second default", async t => {
  t.mock.timers.enable({ apis: ["setTimeout", "setInterval"] });
  const h = extensionHarness(t);
  const waiting = h.results.execute(
    "default-timeout",
    { mode: "wait", workIds: ["work-default"] },
    new AbortController().signal,
    undefined,
    h.context(),
  );
  await Promise.resolve();
  assert.deepEqual(h.waits, [[["work-default"], "all", 30_000]]);
  t.mock.timers.tick(29_999);
  await Promise.resolve();
  assert.equal(h.results.settled, false);

  t.mock.timers.tick(1);
  const result = await waiting;
  assert.equal(result.details.outcome, "timeout");
});

test("subagent_results forwards abort and queued-user-message yield as normal results", async t => {
  t.mock.timers.enable({ apis: ["setTimeout", "setInterval"] });
  const h = extensionHarness(t);
  const abort = new AbortController();
  runningJob(h.registry, "work-aborted");
  const abortedWait = h.results.execute(
    "aborted",
    { mode: "wait", workIds: ["work-aborted"] },
    abort.signal,
    undefined,
    h.context(),
  );
  await Promise.resolve();
  abort.abort();
  const aborted = await abortedWait;
  assert.equal(aborted.details.outcome, "aborted");
  assert.notEqual(aborted.isError, true);
  assert.match(aborted.content[0]!.text, /等待被中断（用户取消）。后台任务继续运行（未取消）。/);
  assert.equal(h.registry.get("work-aborted")?.status, "running");

  let queued = false;
  runningJob(h.registry, "work-yielded");
  const yieldedWait = h.results.execute(
    "yielded",
    { mode: "wait", workIds: ["work-yielded"] },
    new AbortController().signal,
    undefined,
    h.context(() => queued),
  );
  await Promise.resolve();
  queued = true;
  t.mock.timers.tick(500);
  const yielded = await yieldedWait;
  assert.equal(yielded.details.outcome, "yielded");
  assert.equal(yielded.details.yieldReason, "user_message_queued");
  assert.notEqual(yielded.isError, true);
  assert.match(yielded.content[0]!.text, /检测到用户已排队的消息/);
  assert.equal(h.registry.get("work-yielded")?.status, "running");
});

test("timeout forbids same-turn retry and omits settled job output", async t => {
  t.mock.timers.enable({ apis: ["setTimeout", "setInterval"] });
  const h = extensionHarness(t, "work-timeout");
  h.registry.settle("work-timeout", {
    status: "completed",
    result: { output: "SECRET_SETTLED_OUTPUT" },
  });
  runningJob(h.registry, "work-pending");

  const waiting = h.results.execute(
    "timeout",
    { mode: "wait", workIds: ["work-timeout", "work-pending"], includeOutput: true },
    new AbortController().signal,
    undefined,
    h.context(),
  );
  await Promise.resolve();
  t.mock.timers.tick(30_000);
  const result = await waiting;

  assert.equal(result.details.outcome, "timeout");
  assert.match(result.content[0]!.text, /不要在同一轮里再次 wait/);
  assert.match(result.content[0]!.text, /现在结束本轮/);
  assert.match(result.content[0]!.text, /work-pending/);
  assert.doesNotMatch(result.content[0]!.text, /SECRET_SETTLED_OUTPUT/);
});

interface ResultsTool {
  settled: boolean;
  execute(
    id: string,
    params: { mode: "wait"; workIds: string[]; includeOutput?: boolean },
    signal: AbortSignal,
    onUpdate: undefined,
    ctx: ExtensionContext,
  ): Promise<{
    isError?: boolean;
    content: readonly { type: "text"; text: string }[];
    details: { outcome: string; yieldReason?: string };
  }>;
}

function extensionHarness(t: TestContext, initialWorkId = "work-default") {
  const child = process.env.PI_SUBAGENT_WORKBENCH_CHILD;
  process.env.PI_SUBAGENT_SESSION_DIR = "off";
  delete process.env.PI_SUBAGENT_WORKBENCH_CHILD;
  t.after(() => {
    if (child === undefined) delete process.env.PI_SUBAGENT_WORKBENCH_CHILD;
    else process.env.PI_SUBAGENT_WORKBENCH_CHILD = child;
  });
  delete (globalThis as Record<PropertyKey, unknown>)[Symbol.for("pi-subagent-workbench.extension-instance.v1")];
  const registry = new WorkbenchJobRegistry();
  runningJob(registry, initialWorkId);
  const waits: [readonly string[], "any" | "all", number][] = [];
  const originalWaitForJobs = WorkbenchController.prototype.waitForJobs;
  t.mock.method(WorkbenchController.prototype, "waitForJobs", async function (
    this: WorkbenchController,
    workIds: readonly string[],
    waitFor: "any" | "all",
    timeoutMs: number,
    options?: WorkbenchWaitOptions,
  ): Promise<WorkbenchJobWait> {
    waits.push([workIds, waitFor, timeoutMs]);
    return originalWaitForJobs.call(this, workIds, waitFor, timeoutMs, options);
  });
  const tools = new Map<string, ResultsTool>();
  const handlers = new Map<string, (event: unknown, ctx: ExtensionContext) => unknown>();
  const pi = {
    on: (name: string, handler: (event: unknown, ctx: ExtensionContext) => unknown) => handlers.set(name, handler),
    registerCommand() {},
    registerTool(tool: ResultsTool & { name: string }) {
      if (tool.name !== "subagent_results") return;
      const execute = tool.execute.bind(tool);
      tools.set(tool.name, {
        settled: false,
        execute: async (...args) => {
          try { return await execute(...args); }
          finally { tools.get(tool.name)!.settled = true; }
        },
      });
    },
  } as unknown as ExtensionAPI;
  subagentWorkbench(pi);
  t.after(async () => {
    t.mock.restoreAll();
    await handlers.get("session_shutdown")?.({}, {} as ExtensionContext);
  });
  return {
    registry,
    waits,
    results: tools.get("subagent_results")!,
    context: (hasPendingMessages: () => boolean = () => false) => ({
      cwd: "/tmp",
      hasUI: false,
      isIdle: () => false,
      hasPendingMessages,
      ui: { notify() {} },
    } as unknown as ExtensionContext),
  };
}
