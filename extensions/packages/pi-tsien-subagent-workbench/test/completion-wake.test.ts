import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import subagentWorkbench from "../src/index.ts";
import { WorkbenchController, type WorkbenchRunWarning } from "../src/workbench-controller.ts";
import type { WorkbenchJobSnapshot } from "../src/job-registry.ts";

/**
 * Exercises the real `deliverPendingCompletions` closure through the public
 * extension surface (`subagent_results` triggers a flush; `subagent_start`
 * registers a goal-owned job). The controller's completion ledger and
 * `sendMessage` are the only things mocked, so no model or child process runs.
 */

interface SentMessage {
  readonly content: string;
  readonly customType: string;
  readonly display: boolean;
  readonly details: Record<string, unknown> | undefined;
  readonly options: { triggerTurn?: boolean; deliverAs?: string } | undefined;
}

interface AppendedEntry {
  readonly customType: string;
  readonly data: {
    readonly workId?: string;
    readonly id?: string;
    readonly kind?: string;
    readonly status?: string;
    readonly error?: string;
    readonly warning?: WorkbenchRunWarning;
  } | undefined;
}

interface ToolLike {
  name: string;
  execute(
    id: string,
    params: Record<string, unknown>,
    signal: AbortSignal,
    onUpdate: undefined,
    ctx: ExtensionContext,
  ): Promise<unknown>;
}

function job(workId: string): WorkbenchJobSnapshot {
  return {
    workId,
    kind: "agent",
    status: "completed",
    background: true,
    label: `job ${workId}`,
    createdAt: 0,
    result: { output: `RESULT_${workId}` },
  };
}

function harness(t: TestContext, options: { idle: boolean }) {
  const child = process.env.PI_SUBAGENT_WORKBENCH_CHILD;
  process.env.PI_SUBAGENT_SESSION_DIR = "off";
  delete process.env.PI_SUBAGENT_WORKBENCH_CHILD;
  t.after(() => {
    if (child === undefined) delete process.env.PI_SUBAGENT_WORKBENCH_CHILD;
    else process.env.PI_SUBAGENT_WORKBENCH_CHILD = child;
  });
  delete (globalThis as Record<PropertyKey, unknown>)[Symbol.for("pi-subagent-workbench.extension-instance.v1")];

  const pending = new Map<string, WorkbenchJobSnapshot>();
  t.mock.method(WorkbenchController.prototype, "pendingJobCompletions", () => Object.freeze([...pending.values()]));
  t.mock.method(WorkbenchController.prototype, "markJobCompletionDelivered", (workId: string) => pending.delete(workId));
  // Background submission is tracked for goal ownership before any child starts.
  const pendingWarnings = new Map<string, WorkbenchRunWarning>();
  t.mock.method(WorkbenchController.prototype, "pendingRunWarnings", () => Object.freeze([...pendingWarnings.values()]));
  t.mock.method(WorkbenchController.prototype, "markRunWarningDelivered", (warningId: string) => pendingWarnings.delete(warningId));
  t.mock.method(WorkbenchController.prototype, "submitAgent", () => ({
    handle: { workId: "goal-job", kind: "agent", status: "running", background: true },
    completion: Promise.resolve({}),
  }));

  const sent: SentMessage[] = [];
  const appendedEntries: AppendedEntry[] = [];
  const activeSends = new Set<Promise<void>>();
  let sendFailure: "none" | "throw" | "reject" = "none";
  const sendBlockers = new Map<string, {
    readonly pending: Promise<void>;
    readonly started: Promise<void>;
    markStarted(): void;
  }>();
  let claimGoals = true;
  const errors: string[] = [];
  const originalError = console.error;
  console.error = (...args: unknown[]) => { errors.push(args.map(String).join(" ")); };
  t.after(() => { console.error = originalError; });

  const deliverMessage = async (
    message: { content: string; customType: string; display: boolean; details?: Record<string, unknown> },
    opts?: SentMessage["options"],
  ): Promise<void> => {
    const blocker = sendBlockers.get(message.customType);
    if (blocker) {
      sendBlockers.delete(message.customType);
      blocker.markStarted();
      await blocker.pending;
    }
    if (sendFailure === "throw") throw new Error("send exploded");
    if (sendFailure === "reject") throw new Error("send rejected");
    sent.push({
      content: message.content,
      customType: message.customType,
      display: message.display,
      details: message.details,
      options: opts,
    });
  };
  const tools = new Map<string, ToolLike>();
  const handlers = new Map<string, (event: unknown, ctx: ExtensionContext) => unknown>();
  const pi = {
    on: (name: string, handler: (event: unknown, ctx: ExtensionContext) => unknown) => handlers.set(name, handler),
    registerCommand() {},
    registerTool(tool: ToolLike) { tools.set(tool.name, tool); },
    sendMessage(
      message: { content: string; customType: string; display: boolean; details?: Record<string, unknown> },
      opts?: SentMessage["options"],
    ): Promise<void> {
      const delivery = deliverMessage(message, opts);
      activeSends.add(delivery);
      void delivery.then(
        () => activeSends.delete(delivery),
        () => activeSends.delete(delivery),
      );
      return delivery;
    },
    appendEntry(customType: string, data?: AppendedEntry["data"]) {
      appendedEntries.push({ customType, data });
    },
    events: {
      emit(event: string, payload: Record<string, unknown>) {
        // Goal observer contract: a claimed terminal job calls claim().
        if (claimGoals && event === "pi:workbench-job" && typeof payload.claim === "function") {
          (payload.claim as () => void)();
        }
        return undefined;
      },
    },
  } as unknown as ExtensionAPI;

  subagentWorkbench(pi);
  t.after(async () => {
    t.mock.restoreAll();
    await handlers.get("session_shutdown")?.({}, {} as ExtensionContext);
  });

  const ctx = {
    cwd: "/tmp",
    hasUI: false,
    isIdle: () => options.idle,
    hasPendingMessages: () => false,
    model: undefined,
    sessionManager: { getSessionId: () => "session-1" },
    ui: { notify() {} },
  } as unknown as ExtensionContext;

  return {
    pending,
    pendingWarnings,
    activeSends,
    sent,
    appendedEntries,
    errors,
    setSendFailure: (value: "none" | "throw" | "reject") => { sendFailure = value; },
    blockNextSend(customType: string) {
      let release = (): void => {};
      let markStarted = (): void => {};
      const pending = new Promise<void>((resolve) => { release = resolve; });
      const started = new Promise<void>((resolve) => { markStarted = resolve; });
      sendBlockers.set(customType, { pending, started, markStarted });
      return { started, release: () => release() };
    },
    setClaimGoals: (value: boolean) => { claimGoals = value; },
    results: tools.get("subagent_results")!,
    start: tools.get("subagent_start")!,
    ctx,
  };
}

async function flush(h: ReturnType<typeof harness>): Promise<void> {
  const result = h.results.execute("flush", { mode: "status" }, new AbortController().signal, undefined, h.ctx);
  // Delivery is intentionally detached from the query; this barrier observes it for assertions.
  while (h.activeSends.size > 0) await Promise.allSettled([...h.activeSends]);
  await result;
}

async function waitForSent(h: ReturnType<typeof harness>, count: number): Promise<void> {
  for (let attempt = 0; h.sent.length < count; attempt += 1) {
    assert.ok(attempt < 100, `expected ${count} sent messages, got ${h.sent.length}`);
    await Promise.resolve();
  }
}

test("streaming parent gets followUp + triggerTurn for an unclaimed completion", async (t) => {
  const h = harness(t, { idle: false });
  await flush(h); // creates the controller
  h.pending.set("work-1", job("work-1"));
  await flush(h);

  assert.equal(h.sent.length, 1);
  assert.equal(h.sent[0]!.customType, "subagent-workbench-completion");
  assert.deepEqual(h.sent[0]!.options, { triggerTurn: true, deliverAs: "followUp" });
  assert.match(h.sent[0]!.content, /RESULT_work-1/);
  assert.equal(h.pending.size, 0, "delivered completion is cleared");
});

test("idle parent also gets followUp + triggerTurn", async (t) => {
  const h = harness(t, { idle: true });
  await flush(h);
  h.pending.set("work-2", job("work-2"));
  await flush(h);

  assert.equal(h.sent.length, 1);
  assert.deepEqual(h.sent[0]!.options, { triggerTurn: true, deliverAs: "followUp" });
});

test("a goal that claims the completion adds no turn", async (t) => {
  const h = harness(t, { idle: false });
  // Register a goal-owned background job through the real subagent_start path.
  await h.start.execute(
    "start",
    { task: "do work", label: "goal work", background: true },
    new AbortController().signal,
    undefined,
    h.ctx,
  );
  h.pending.set("goal-job", job("goal-job"));
  await flush(h);

  assert.equal(h.sent.length, 2);
  assert.equal(h.sent[0]!.customType, "subagent-workbench-completion");
  assert.deepEqual(h.sent[0]!.options, { triggerTurn: false, deliverAs: "steer" });
  assert.equal(h.sent[1]!.customType, "subagent-workbench-goal-claimed");
  assert.equal(h.sent[1]!.display, false);
  assert.deepEqual(h.sent[1]!.details, { workId: "goal-job", kind: "agent", status: "completed" });
  assert.match(h.sent[1]!.content, /goal scheduler/);
  assert.match(h.sent[1]!.content, /goal-job/);
  assert.deepEqual(h.sent[1]!.options, { triggerTurn: false, deliverAs: "nextTurn" });
  assert.equal(h.pending.size, 0);
});

test("an unclaimed goal-owned completion sends no goal-claimed notice", async (t) => {
  const h = harness(t, { idle: false });
  h.setClaimGoals(false);
  await h.start.execute(
    "start",
    { task: "do work", label: "goal work", background: true },
    new AbortController().signal,
    undefined,
    h.ctx,
  );
  h.pending.set("goal-job", job("goal-job"));
  await flush(h);

  assert.equal(h.sent.length, 1);
  assert.equal(h.sent[0]!.customType, "subagent-workbench-completion");
  assert.deepEqual(h.sent[0]!.options, { triggerTurn: true, deliverAs: "followUp" });
  assert.equal(h.pending.size, 0);
});

test("sendMessage failure keeps the completion pending and logs the workId", async (t) => {
  const h = harness(t, { idle: false });
  await flush(h);
  h.pending.set("work-3", job("work-3"));
  h.setSendFailure("throw");
  await flush(h);

  assert.equal(h.sent.length, 0);
  assert.equal(h.pending.size, 1, "failed delivery must stay queued for retry");
  assert.ok(h.errors.some((line) => line.includes("work-3")), `expected a diagnostic, got ${JSON.stringify(h.errors)}`);
  assert.ok(h.errors.some((line) => line.includes("send exploded")), "error message is preserved");

  h.setSendFailure("none");
  await flush(h);
  assert.equal(h.sent.length, 1, "next flush retries and delivers");
  assert.equal(h.pending.size, 0);
});

test("an asynchronously rejected sendMessage keeps the completion pending for retry", async (t) => {
  const h = harness(t, { idle: false });
  await flush(h);
  h.pending.set("work-async", job("work-async"));
  h.setSendFailure("reject");
  await flush(h);

  assert.equal(h.sent.length, 0);
  assert.equal(h.pending.size, 1);
  assert.ok(h.errors.some((line) => line.includes("work-async") && line.includes("send rejected")));
  assert.deepEqual(h.appendedEntries, [{
    customType: "subagent-workbench-delivery-failed",
    data: { workId: "work-async", kind: "agent", status: "completed", error: "send rejected" },
  }]);

  h.setSendFailure("none");
  await flush(h);
  assert.equal(h.sent.length, 1);
  assert.equal(h.pending.size, 0);
});

test("concurrent flushes deliver each of two settled workIds once", async (t) => {
  const h = harness(t, { idle: false });
  await flush(h);
  const blocker = h.blockNextSend("subagent-workbench-completion");
  h.pending.set("work-first", job("work-first"));
  const firstFlush = h.results.execute("first", { mode: "status" }, new AbortController().signal, undefined, h.ctx);
  await blocker.started;
  h.pending.set("work-second", job("work-second"));
  const secondFlush = h.results.execute("second", { mode: "status" }, new AbortController().signal, undefined, h.ctx);
  await waitForSent(h, 1);

  assert.deepEqual(h.sent.map((message) => message.details?.workId), ["work-second"]);
  assert.equal(h.pending.has("work-first"), true);
  blocker.release();
  await Promise.all([firstFlush, secondFlush]);
  assert.deepEqual(h.sent.map((message) => message.details?.workId), ["work-second", "work-first"]);
  assert.equal(h.pending.size, 0);
});

test("a failed in-flight completion stays pending and the next flush retries it", async (t) => {
  const h = harness(t, { idle: false });
  await flush(h);
  const blocker = h.blockNextSend("subagent-workbench-completion");
  h.pending.set("work-retry", job("work-retry"));
  const firstFlush = h.results.execute("retry-first", { mode: "status" }, new AbortController().signal, undefined, h.ctx);
  await blocker.started;
  await h.results.execute("retry-second", { mode: "status" }, new AbortController().signal, undefined, h.ctx);
  assert.equal(h.sent.length, 0);

  h.setSendFailure("reject");
  blocker.release();
  await Promise.allSettled([...h.activeSends]);
  await firstFlush;
  assert.equal(h.pending.size, 1);
  assert.deepEqual(h.appendedEntries.map((entry) => entry.data?.workId), ["work-retry"]);

  h.setSendFailure("none");
  await flush(h);
  assert.equal(h.sent.length, 1);
  assert.equal(h.sent[0]?.details?.workId, "work-retry");
  assert.equal(h.pending.size, 0);
});

test("a blocked goal delivery stays claimed and is not delivered twice", async (t) => {
  const h = harness(t, { idle: false });
  await h.start.execute(
    "start",
    { task: "do work", label: "goal work", background: true },
    new AbortController().signal,
    undefined,
    h.ctx,
  );
  h.pending.set("goal-job", job("goal-job"));
  const blocker = h.blockNextSend("subagent-workbench-completion");
  const firstFlush = h.results.execute("goal-first", { mode: "status" }, new AbortController().signal, undefined, h.ctx);
  await blocker.started;
  await h.results.execute("goal-second", { mode: "status" }, new AbortController().signal, undefined, h.ctx);
  blocker.release();
  await Promise.allSettled([...h.activeSends]);
  await firstFlush;

  assert.equal(h.sent.length, 2);
  assert.deepEqual(h.sent[0]?.options, { triggerTurn: false, deliverAs: "steer" });
  assert.equal(h.sent[1]?.customType, "subagent-workbench-goal-claimed");
  assert.equal(h.pending.size, 0);
});

test("concurrent run-warning flushes deliver a warning once", async (t) => {
  const h = harness(t, { idle: false });
  await flush(h);
  const warning: WorkbenchRunWarning = {
    id: "warning-concurrent",
    workId: "work-warning",
    kind: "agent",
    label: "slow work",
    sessionId: "session-warning",
    runId: "run-warning",
    warning: "budget",
    budget: { kind: "maxTurns", used: 9, limit: 10 },
    message: "near budget",
    elapsedMs: 1_000,
  };
  h.pendingWarnings.set(warning.id, warning);
  const blocker = h.blockNextSend("subagent-workbench-run-warning");
  const firstFlush = h.results.execute("warning-first", { mode: "status" }, new AbortController().signal, undefined, h.ctx);
  await blocker.started;
  await h.results.execute("warning-second", { mode: "status" }, new AbortController().signal, undefined, h.ctx);
  blocker.release();
  await Promise.allSettled([...h.activeSends]);
  await firstFlush;

  assert.equal(h.sent.length, 1);
  assert.equal(h.pendingWarnings.size, 0);
});

test("a rejected run-warning delivery stays pending and appends its diagnostic", async (t) => {
  const h = harness(t, { idle: false });
  await flush(h);
  const warning: WorkbenchRunWarning = {
    id: "warning-1",
    workId: "work-warning",
    kind: "agent",
    label: "slow work",
    sessionId: "session-warning",
    runId: "run-warning",
    warning: "budget",
    budget: { kind: "maxTurns", used: 9, limit: 10 },
    message: "near budget",
    elapsedMs: 1_000,
  };
  h.pendingWarnings.set(warning.id, warning);
  h.setSendFailure("reject");
  await flush(h);

  assert.equal(h.pendingWarnings.size, 1);
  assert.equal(h.sent.length, 0);
  assert.ok(h.errors.some((line) => line.includes("warning-1") && line.includes("send rejected")));
  assert.deepEqual(h.appendedEntries, [{
    customType: "subagent-workbench-run-warning-undelivered",
    data: { id: "warning-1", warning, error: "send rejected" },
  }]);

  h.setSendFailure("none");
  await flush(h);
  assert.equal(h.sent.length, 1);
  assert.equal(h.sent[0]!.customType, "subagent-workbench-run-warning");
  assert.equal(h.pendingWarnings.size, 0);
});