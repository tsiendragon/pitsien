import assert from "node:assert/strict";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { classifyJobFailure, type FailureCode } from "../src/index.ts";
import { ModelRouter } from "../src/model-router.ts";
import { PiRpcProcessProvider, PiRpcProviderError } from "../src/providers/pi-rpc-process-provider.ts";
import { createWorkbenchRuntimeHost, type ConversationRecord } from "../src/runtime.ts";
import { SubagentService, type ProviderRunRequest } from "../src/subagent-service.ts";
import { WorkbenchController } from "../src/workbench-controller.ts";

function controllerHarness(t: TestContext): WorkbenchController {
  const provider = new PiRpcProcessProvider({ sessionDir: null });
  t.mock.method(provider, "run", async (request: ProviderRunRequest) => ({
    output: `partial: ${request.task}`,
    usage: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, cost: 0 },
    isError: true,
    errorMessage: "model call budget (1 calls) reached",
    toolCalls: 0,
    modelCalls: 1,
  }));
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

test("failed and interrupted conversations remain visible without needing attention", async (t) => {
  const controller = controllerHarness(t);
  const failedSubmission = controller.submitAgent({
    task: "Fail without needing intervention",
    label: "failed agent",
    cwd: process.cwd(),
    model: "mock/model",
  });
  await failedSubmission.completion;
  const failedJob = controller.getJobs([failedSubmission.handle.workId]).completed[0];
  const failedConversation = controller.runtime.getSnapshot().conversations.items.find(
    (conversation) => conversation.id === failedJob?.sessionId,
  );
  assert.equal(failedConversation?.status, "failed");
  assert.equal(failedConversation?.needsAttention, false);
  assert.equal(failedConversation?.error, "model call budget (1 calls) reached");

  controller.runtime.upsertConversation({
    id: "failed-with-stale-flag",
    label: "failed with stale flag",
    status: "failed",
    availability: "ready",
    updatedAt: Date.now(),
    needsAttention: true,
    stalled: false,
  });
  const snapshot = controller.runtime.getSnapshot();
  assert.equal(snapshot.conversations.needsAttention, 0);
});

test("stalled and unavailable conversations need attention and are counted", async (t) => {
  const runtime = createWorkbenchRuntimeHost();
  t.after(() => runtime.dispose());
  runtime.upsertConversation({
    id: "stalled-agent",
    label: "stalled agent",
    status: "running",
    availability: "ready",
    updatedAt: 1,
    needsAttention: true,
    stalled: true,
  });
  runtime.upsertConversation({
    id: "unavailable-agent",
    label: "unavailable agent",
    status: "failed",
    availability: "unavailable",
    updatedAt: 2,
    needsAttention: true,
    stalled: false,
  });

  runtime.upsertConversation({
    id: "interrupted-agent",
    label: "interrupted agent",
    status: "interrupted",
    availability: "ready",
    updatedAt: 3,
    needsAttention: true,
    stalled: false,
  });
  const snapshot = runtime.getSnapshot();
  assert.equal(snapshot.conversations.needsAttention, 2);
  assert.equal(snapshot.conversations.items[0]?.needsAttention, true);
  assert.equal(snapshot.conversations.items[1]?.needsAttention, true);
  assert.equal(snapshot.conversations.items[2]?.status, "interrupted");
});

test("controller marks an unavailable conversation for attention without hiding its failure", async (t) => {
  const controller = controllerHarness(t);
  t.mock.method(controller.provider, "run", async () => {
    throw new PiRpcProviderError("process_exited", "synthetic process exit");
  });
  const submission = controller.submitAgent({
    task: "Lose the child process",
    label: "unavailable agent",
    cwd: process.cwd(),
    model: "mock/model",
  });
  await assert.rejects(submission.completion, /synthetic process exit/);
  const job = controller.getJobs([submission.handle.workId]).completed[0];
  const conversation = controller.runtime.getSnapshot().conversations.items.find(
    (candidate) => candidate.id === job?.sessionId,
  );
  assert.equal(conversation?.status, "failed");
  assert.equal(conversation?.availability, "unavailable");
  assert.equal(conversation?.needsAttention, true);
  assert.equal(controller.runtime.getSnapshot().conversations.needsAttention, 1);
});

test("controller marks a conversation stalled when heartbeats stop", async (t) => {
  const controller = new WorkbenchController(createWorkbenchRuntimeHost(), {
    provider: new PiRpcProcessProvider({ sessionDir: null }),
    router: new ModelRouter({
      configPath: join(tmpdir(), "missing-workbench-test-models.json"),
      environment: { PI_SUBAGENT_EXECUTION_MODEL: "mock/model" },
    }),
    jobLedger: null,
    sessionIdleMs: 0,
    stalledAfterMs: 20,
  });
  t.after(async () => controller.dispose());
  t.mock.method(controller.provider, "run", (request: ProviderRunRequest) =>
    new Promise<never>((_resolve, reject) => {
      request.signal.addEventListener("abort", () => reject(request.signal.reason), { once: true });
    }),
  );
  const accepted = await controller.runtime.dispatch({
    type: "start-agent",
    task: "Stop heartbeats",
    label: "stalled agent",
    cwd: process.cwd(),
    model: "mock/model",
  });
  assert.equal(accepted.ok, true);
  let conversation: ConversationRecord | undefined;
  for (let attempt = 0; attempt < 100 && conversation?.stalled !== true; attempt += 1) {
    await new Promise((resolve) => setTimeout(resolve, 10));
    conversation = controller.runtime.getSnapshot().conversations.items[0];
  }
  assert.equal(conversation?.status, "running");
  assert.equal(conversation?.stalled, true);
  assert.equal(conversation?.needsAttention, true);
  assert.equal(controller.runtime.getSnapshot().conversations.needsAttention, 1);
});

test("SubagentService publishes failed and interrupted runs without attention", async (t) => {
  const runtime = createWorkbenchRuntimeHost();
  const service = new SubagentService(runtime);
  const provider = new PiRpcProcessProvider({ sessionDir: null });
  service.providers.register(provider);
  t.after(() => runtime.dispose());

  t.mock.method(provider, "run", async () => ({
    output: "partial",
    usage: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, cost: 0 },
    isError: true,
    errorMessage: "synthetic failure",
  }));
  await service.start({ task: "fail", cwd: "/tmp", isolation: "process" });
  const failed = runtime.getSnapshot().conversations.items[0];
  assert.equal(failed?.status, "failed");
  assert.equal(failed?.needsAttention, false);

  t.mock.method(provider, "run", (request: ProviderRunRequest) =>
    new Promise<never>((_resolve, reject) => {
      request.signal.addEventListener("abort", () => reject(request.signal.reason), { once: true });
      assert.equal(service.interrupt(request.runId), true);
    }),
  );
  await assert.rejects(service.start({ task: "interrupt", cwd: "/tmp", isolation: "process" }));
  const interrupted = runtime.getSnapshot().conversations.items.find(
    (conversation: ConversationRecord) => conversation.id !== failed?.id,
  );
  assert.equal(interrupted?.status, "interrupted");
  assert.equal(interrupted?.needsAttention, false);
});

const failureCases: readonly {
  readonly error: string | undefined;
  readonly code: FailureCode;
  readonly summary: string;
}[] = [
  { error: "model call budget (12 calls) reached", code: "turn_budget", summary: "达到模型回合上限，任务偏大" },
  { error: "Pi RPC Run run-1 exceeded hard wall time 60000 ms.", code: "timeout", summary: "超过墙钟时限" },
  { error: "Subagent output is not valid JSON for outputSchema.", code: "output_schema", summary: "输出格式与 schema 不符" },
  { error: "No medium subagent model is usable (2 configured, 0 enabled).", code: "no_model", summary: "没有可用的子代理模型" },
  { error: "spawn pi ENOENT", code: "runtime_missing", summary: "找不到 pi 可执行文件" },
  { error: "inheritModel is disabled by subagent-models.json", code: "inherit_disabled", summary: "inheritModel 被配置禁用" },
  { error: "Pinned model fake/model failed and fallback was not allowed.", code: "pinned_failed", summary: "固定模型失败且禁止回退" },
  { error: undefined, code: "other", summary: "其他错误" },
  { error: "An unrecognised provider failure", code: "other", summary: "其他错误" },
];

for (const failure of failureCases) {
  test(`classifyJobFailure maps ${failure.code}: ${failure.error ?? "missing error"}`, () => {
    assert.deepEqual(classifyJobFailure(failure.error), {
      code: failure.code,
      summary: failure.summary,
    });
  });
}
