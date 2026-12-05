import assert from "node:assert/strict";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import type { WorkbenchJobSnapshot } from "../src/job-registry.ts";
import { ModelRouter } from "../src/model-router.ts";
import { PiRpcProcessProvider } from "../src/providers/pi-rpc-process-provider.ts";
import { createWorkbenchRuntimeHost } from "../src/runtime.ts";
import type { ProviderRunRequest } from "../src/subagent-service.ts";
import { WorkbenchController } from "../src/workbench-controller.ts";

function controllerHarness(t: TestContext): {
  readonly controller: WorkbenchController;
  readonly settled: WorkbenchJobSnapshot[];
} {
  const provider = new PiRpcProcessProvider({ sessionDir: null });
  t.mock.method(provider, "run", async (request: ProviderRunRequest) => ({
    output: `done: ${request.task}`,
    usage: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, cost: 0 },
    isError: false,
    toolCalls: 0,
    modelCalls: 1,
  }));
  const settled: WorkbenchJobSnapshot[] = [];
  const controller = new WorkbenchController(createWorkbenchRuntimeHost(), {
    provider,
    router: new ModelRouter({
      configPath: join(tmpdir(), "missing-workbench-test-models.json"),
      environment: { PI_SUBAGENT_EXECUTION_MODEL: "mock/model" },
    }),
    jobLedger: null,
    sessionIdleMs: 0,
    onJobSettled: (job) => settled.push(job),
  });
  t.after(async () => controller.dispose());
  return { controller, settled };
}

test("start-agent returns a background workId and settles through the job registry", async (t) => {
  const { controller, settled } = controllerHarness(t);
  const result = await controller.runtime.dispatch({
    type: "start-agent",
    task: "Inspect bridge jobs",
    label: "bridge agent",
    cwd: process.cwd(),
    model: "mock/model",
  });

  assert.equal(result.ok, true);
  assert.equal(result.accepted, "volatile");
  assert.ok(result.workId);
  assert.equal(result.sessionId, undefined);
  const job = controller.getJobs([result.workId]).pending[0];
  assert.equal(job?.kind, "agent");
  assert.equal(job?.background, true);

  const completed = await controller.waitForJobs([result.workId], "all", 1_000);
  assert.equal(completed.outcome, "settled");
  assert.equal(completed.query.completed[0]?.status, "completed");
  assert.ok(settled.some((entry) => entry.workId === result.workId));
});

test("start-workflow returns both workflowId and a background workId", async (t) => {
  const { controller, settled } = controllerHarness(t);
  const result = await controller.runtime.dispatch({
    type: "start-workflow",
    workflowId: "workflow_bridge_test",
    label: "bridge workflow",
    cwd: process.cwd(),
    stages: [{ tasks: [{ task: "Run one workflow task", model: "mock/model" }] }],
  });

  assert.equal(result.ok, true);
  assert.equal(result.accepted, "volatile");
  assert.equal(result.workflowId, "workflow_bridge_test");
  assert.ok(result.workId);
  const job = controller.getJobs([result.workId]).pending[0];
  assert.equal(job?.kind, "workflow");
  assert.equal(job?.background, true);
  assert.equal(job?.workflowId, result.workflowId);

  const completed = await controller.waitForJobs([result.workId], "all", 1_000);
  assert.equal(completed.outcome, "settled");
  assert.equal(completed.query.completed[0]?.status, "completed");
  assert.ok(settled.some((entry) => entry.workId === result.workId));
});

test("invalid start-agent commands preserve the error result shape", async (t) => {
  const { controller } = controllerHarness(t);
  const result = await controller.runtime.dispatch({
    type: "start-agent",
    task: "",
    cwd: process.cwd(),
  });
  assert.deepEqual(result, { ok: false, error: "invalid_task" });
});
