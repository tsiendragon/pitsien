import assert from "node:assert/strict";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { projectLiveFeatureSnapshot } from "../src/index.ts";
import { ModelRouter } from "../src/model-router.ts";
import { PiRpcProcessProvider } from "../src/providers/pi-rpc-process-provider.ts";
import { createWorkbenchRuntimeHost, type ConversationRecord } from "../src/runtime.ts";
import type { AgentResult } from "../src/subagent-service.ts";
import { WorkbenchController } from "../src/workbench-controller.ts";

const ZERO_USAGE = { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, cost: 0 };

type ProviderRunResult = Omit<AgentResult, "sessionId" | "runId">;

function controllerHarness(t: TestContext, run: () => Promise<ProviderRunResult>): WorkbenchController {
  const provider = new PiRpcProcessProvider({ sessionDir: null });
  t.mock.method(provider, "run", run);
  const controller = new WorkbenchController(createWorkbenchRuntimeHost(), {
    provider,
    router: new ModelRouter({
      configPath: join(tmpdir(), "missing-workbench-test-models.json"),
      environment: { PI_SUBAGENT_EXECUTION_MODEL: "mock/model" },
    }),
    jobLedger: null,
    sessionIdleMs: 0,
  });
  t.after(async () => controller.dispose());
  return controller;
}

function recordFor(controller: WorkbenchController, workId: string): ConversationRecord | undefined {
  const job = controller.getJobs([workId]).completed[0];
  return controller.runtime
    .getSnapshot()
    .conversations.items.find((conversation) => conversation.id === job?.sessionId);
}

test("a failed conversation carries the classified failure code", async (t) => {
  const controller = controllerHarness(t, async () => ({
    output: "partial",
    usage: ZERO_USAGE,
    isError: true,
    errorMessage: "model call budget (1 calls) reached",
    toolCalls: 1,
    modelCalls: 1,
  }));
  const submission = controller.submitAgent({
    task: "Exhaust the turn budget",
    label: "turn budget agent",
    cwd: process.cwd(),
    model: "mock/model",
  });
  await submission.completion;
  const record = recordFor(controller, submission.handle.workId);
  assert.equal(record?.status, "failed");
  assert.equal(record?.error, "model call budget (1 calls) reached");
  assert.equal(record?.failureCode, "turn_budget");
  assert.equal(Object.hasOwn(record as object, "failureCode"), true);
});

test("a successful conversation carries no failure code", async (t) => {
  const controller = controllerHarness(t, async () => ({
    output: "all good",
    usage: ZERO_USAGE,
    isError: false,
  }));
  const submission = controller.submitAgent({
    task: "Finish cleanly",
    label: "clean agent",
    cwd: process.cwd(),
    model: "mock/model",
  });
  await submission.completion;
  const record = recordFor(controller, submission.handle.workId);
  assert.equal(record?.status, "completed");
  assert.equal(record?.error, null);
  assert.equal(Object.hasOwn(record as object, "failureCode"), false);
  assert.equal("failureCode" in (record as object), false);
});

test("clearing the error removes the failure code a later publish would inherit", (t) => {
  const runtime = createWorkbenchRuntimeHost();
  t.after(() => runtime.dispose());
  runtime.upsertConversation({
    id: "recovered-agent",
    label: "recovered agent",
    status: "failed",
    updatedAt: 1,
    error: "model call budget (3 calls) reached",
    failureCode: "turn_budget",
  });
  assert.equal(
    runtime.getSnapshot().conversations.items[0]?.failureCode,
    "turn_budget",
  );

  runtime.upsertConversation({
    id: "recovered-agent",
    label: "recovered agent",
    status: "completed",
    updatedAt: 2,
    error: null,
  });
  const recovered = runtime.getSnapshot().conversations.items[0];
  assert.equal(recovered?.status, "completed");
  assert.equal(Object.hasOwn(recovered as object, "failureCode"), false);
});

test("live feature snapshots retain classified failure codes", (t) => {
  const runtime = createWorkbenchRuntimeHost();
  t.after(() => runtime.dispose());
  runtime.upsertConversation({
    id: "turn-budget-agent",
    label: "turn budget agent",
    status: "failed",
    updatedAt: 1,
    error: "Subagent exceeded maxTurns (5)",
    failureCode: "turn_budget",
  });

  const snapshot = projectLiveFeatureSnapshot(runtime.getSnapshot());
  assert.equal(snapshot.conversations.items[0]?.failureCode, "turn_budget");
});

test("live feature snapshots leave failure code undefined without an error", (t) => {
  const runtime = createWorkbenchRuntimeHost();
  t.after(() => runtime.dispose());
  runtime.upsertConversation({
    id: "healthy-agent",
    label: "healthy agent",
    status: "completed",
    updatedAt: 1,
    error: null,
  });

  const snapshot = projectLiveFeatureSnapshot(runtime.getSnapshot());
  assert.equal(snapshot.conversations.items[0]?.failureCode, undefined);
});