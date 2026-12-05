import assert from "node:assert/strict";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";
import subagentWorkbench from "../src/index.ts";
import { JobLedger, type JobLedgerRecord } from "../src/job-ledger.ts";
import { jobActivityTracker } from "../src/job-activity.ts";
import { ModelRouter } from "../src/model-router.ts";
import { PiRpcProcessProvider } from "../src/providers/pi-rpc-process-provider.ts";
import { createWorkbenchRuntimeHost } from "../src/runtime.ts";
import type { ProviderRunRequest } from "../src/subagent-service.ts";
import { WorkbenchController } from "../src/workbench-controller.ts";

function controllerHarness(t: TestContext, ledger: JobLedger): WorkbenchController {
  const provider = new PiRpcProcessProvider({ sessionDir: null });
  t.mock.method(provider, "run", (request: ProviderRunRequest) => {
    if (request.signal.aborted) return Promise.reject(request.signal.reason);
    return new Promise<never>((_resolve, reject) => {
      request.signal.addEventListener(
        "abort",
        () => reject(request.signal.reason),
        { once: true },
      );
    });
  });
  const router = new ModelRouter({
    configPath: join(tmpdir(), "missing-workbench-test-models.json"),
    environment: { PI_SUBAGENT_EXECUTION_MODEL: "mock/model" },
  });
  const controller = new WorkbenchController(createWorkbenchRuntimeHost(), {
    provider,
    router,
    jobLedger: ledger,
    sessionIdleMs: 0,
  });
  t.after(async () => {
    await controller.dispose();
  });
  return controller;
}

async function ledgerRows(ledger: JobLedger): Promise<JobLedgerRecord[]> {
  await ledger.flush();
  const text = await readFile(ledger.path, "utf8");
  return text
    .split("\n")
    .filter((line) => line.length > 0)
    .map((line) => JSON.parse(line) as JobLedgerRecord)
    .filter((row) => row.status !== undefined);
}

test("prepareShutdown reports and records active jobs exactly once before dispose", async (t) => {
  const directory = await mkdtemp(join(tmpdir(), "workbench-shutdown-"));
  t.after(async () => rm(directory, { recursive: true, force: true }));
  const ledger = new JobLedger(join(directory, "jobs.jsonl"));
  const controller = controllerHarness(t, ledger);
  const submission = controller.submitAgent({
    task: "Keep running until shutdown",
    label: "shutdown probe",
    cwd: process.cwd(),
    model: "mock/model",
  });
  const completion = submission.completion.catch(() => undefined);

  const prepared = controller.prepareShutdown("quit");
  assert.equal(prepared.interrupted.length, 1);
  assert.equal(prepared.interrupted[0]?.workId, submission.handle.workId);
  assert.equal(prepared.interrupted[0]?.status, "queued");
  assert.match(prepared.message, /有 1 个后台子代理任务因会话结束被中断/);
  assert.match(prepared.message, /reason: quit/);
  assert.ok(prepared.message.includes(submission.handle.workId));
  assert.ok(prepared.message.includes("shutdown probe"));

  let interrupted = (await ledgerRows(ledger)).filter(
    (row) => row.workId === submission.handle.workId && row.status === "interrupted",
  );
  assert.equal(interrupted.length, 1);
  assert.match(interrupted[0]?.error ?? "", /session shutdown \(reason: quit\)/);

  await controller.dispose();
  await completion;
  interrupted = (await ledgerRows(ledger)).filter(
    (row) => row.workId === submission.handle.workId && row.status === "interrupted",
  );
  assert.equal(interrupted.length, 1, "asynchronous rejection must not add a second row");
  await assert.doesNotReject(controller.dispose());
});

interface ExtensionTool {
  readonly name: string;
  execute(
    id: string,
    params: Record<string, unknown>,
    signal: AbortSignal,
    onUpdate: undefined,
    ctx: ExtensionContext,
  ): Promise<{
    readonly content: readonly { readonly type: "text"; readonly text: string }[];
    readonly details?: { readonly workId?: string; readonly missing?: readonly string[] };
  }>;
}

interface ShutdownEntry {
  readonly customType: string;
  readonly data?: {
    readonly reason?: string;
    readonly message?: string;
    readonly jobs?: readonly { readonly workId: string }[];
  };
}

test("session_shutdown notifies, persists interrupted jobs, and disposes the real extension controller", async (t) => {
  const directory = await mkdtemp(join(tmpdir(), "workbench-shutdown-hook-"));
  t.after(async () => rm(directory, { recursive: true, force: true }));
  const ledgerPath = join(directory, "subagent-jobs.jsonl");
  const previous = {
    child: process.env.PI_SUBAGENT_WORKBENCH_CHILD,
    sessionDir: process.env.PI_SUBAGENT_SESSION_DIR,
    agentDir: process.env.PI_CODING_AGENT_DIR,
  };
  process.env.PI_SUBAGENT_SESSION_DIR = "off";
  process.env.PI_CODING_AGENT_DIR = directory;
  delete process.env.PI_SUBAGENT_WORKBENCH_CHILD;
  t.after(() => {
    for (const [key, value] of Object.entries(previous)) {
      if (value === undefined) delete process.env[key];
      else process.env[key] = value;
    }
  });
  delete (globalThis as Record<PropertyKey, unknown>)[Symbol.for("pi-subagent-workbench.extension-instance.v1")];

  const provider = new PiRpcProcessProvider({ sessionDir: null });
  const providerDisposals: PiRpcProcessProvider[] = [];
  t.mock.method(PiRpcProcessProvider.prototype, "dispose", async function (this: PiRpcProcessProvider) {
    providerDisposals.push(this);
  });
  t.mock.method(provider, "run", (request: ProviderRunRequest) => {
    if (request.signal.aborted) return Promise.reject(request.signal.reason);
    return new Promise<never>((_resolve, reject) => {
      request.signal.addEventListener(
        "abort",
        () => reject(request.signal.reason),
        { once: true },
      );
    });
  });
  let extensionController: WorkbenchController | undefined;
  const prepareShutdown = WorkbenchController.prototype.prepareShutdown;
  t.mock.method(WorkbenchController.prototype, "prepareShutdown", function (this: WorkbenchController, reason: string) {
    extensionController = this;
    return prepareShutdown.call(this, reason);
  });
  const tracker = jobActivityTracker();
  t.mock.method(tracker, "noteRunStarted", () => undefined);
  t.mock.method(tracker, "noteEvent", () => undefined);
  t.mock.method(tracker, "noteRunSettled", () => undefined);
  t.mock.method(PiRpcProcessProvider.prototype, "snapshot", function (this: PiRpcProcessProvider) {
    return this === provider
      ? { sessions: 0, active: 0, unavailable: 0, limit: 8, acceptedRuns: 0, processIds: [] }
      : { sessions: 0, active: 0, unavailable: 0, limit: 0, acceptedRuns: 0, processIds: [] };
  });

  const tools = new Map<string, ExtensionTool>();
  const handlers = new Map<string, (event: never, ctx: ExtensionContext) => Promise<void>>();
  const appendedEntries: ShutdownEntry[] = [];
  const notifications: { readonly message: string; readonly level?: string }[] = [];
  const pi = {
    on(name: string, handler: (event: never, ctx: ExtensionContext) => Promise<void>) {
      handlers.set(name, handler);
    },
    registerCommand() {},
    registerTool(tool: ExtensionTool) { tools.set(tool.name, tool); },
    appendEntry(customType: string, data?: ShutdownEntry["data"]) {
      appendedEntries.push({ customType, data });
    },
  } as unknown as ExtensionAPI;
  subagentWorkbench(pi);
  t.after(async () => {
    t.mock.restoreAll();
    await handlers.get("session_shutdown")?.({ type: "session_shutdown", reason: "quit" } as never, {
      hasUI: false,
      ui: { notify() {} },
    } as unknown as ExtensionContext);
  });
  const ctx = {
    cwd: directory,
    hasUI: true,
    mode: "print",
    isIdle: () => false,
    hasPendingMessages: () => false,
    ui: {
      notify(message: string, level?: string) { notifications.push({ message, level }); },
      setWidget() {},
      onTerminalInput() { return () => {}; },
    },
  } as unknown as ExtensionContext;

  const started = await tools.get("subagent_start")!.execute(
    "start-shutdown",
    { task: "Keep running until shutdown", label: "shutdown hook probe", background: true, model: "mock/model" },
    new AbortController().signal,
    undefined,
    ctx,
  );
  const workId = started.details?.workId;
  assert.ok(workId);
  await Promise.resolve();

  await handlers.get("session_shutdown")!({ type: "session_shutdown", reason: "quit" } as never, ctx);
  const entry = appendedEntries.find((candidate) => candidate.customType === "subagent-workbench-interrupted");
  assert.equal(entry?.data?.reason, "quit");
  assert.deepEqual(entry?.data?.jobs?.map((job) => job.workId), [workId]);
  assert.ok(entry?.data?.message?.includes(workId));
  assert.equal(notifications.length, 1);
  assert.equal(notifications[0]?.level, "warning");
  assert.ok(notifications[0]?.message.includes(workId));
  assert.equal(providerDisposals.length, 1);
  assert.notEqual(providerDisposals[0], provider);
  assert.ok(extensionController);
  assert.equal(extensionController.ledger?.path, join(directory, "subagent-jobs.jsonl"));
  await extensionController.ledger?.flush();

  const rows = (await readFile(ledgerPath, "utf8"))
    .split("\n")
    .filter((line) => line.length > 0)
    .map((line) => JSON.parse(line) as JobLedgerRecord);
  assert.deepEqual(rows.filter((row) => row.workId === workId).map((row) => row.status), ["queued", "interrupted"]);
  const after = await tools.get("subagent_results")!.execute(
    "after-shutdown",
    { mode: "status", workIds: [workId] },
    new AbortController().signal,
    undefined,
    ctx,
  );
  assert.deepEqual(after.details?.missing, [workId]);
});
