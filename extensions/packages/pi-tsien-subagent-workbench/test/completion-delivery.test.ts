import assert from "node:assert/strict";
import test from "node:test";
import { completionDeliveryOptions, completionSummary } from "../src/index.ts";
import type { WorkbenchJobSnapshot } from "../src/job-registry.ts";

function job(overrides: Partial<WorkbenchJobSnapshot> = {}): WorkbenchJobSnapshot {
  return {
    workId: "work-1",
    kind: "agent",
    status: "completed",
    background: true,
    label: "Check baseline",
    createdAt: 0,
    ...overrides,
  };
}

test("goal-claimed completion stays passive while other completions wake the parent", () => {
  assert.deepEqual(completionDeliveryOptions(true), { triggerTurn: false, deliverAs: "steer" });
  assert.deepEqual(completionDeliveryOptions(false), { triggerTurn: true, deliverAs: "followUp" });
});

test("completion notification carries the job output verbatim", () => {
  const output = "BASELINE=0.871\nartifact: experiments/base/result.json\nrepro: python3 run.py --seed 0";
  const content = completionSummary(job({ result: { output } }));

  assert.ok(content.includes(output), "notification must contain the result text");
  assert.match(content, /work-1/);
  assert.match(content, /Check baseline/);
});

test("successful notification no longer asks the Agent to collect the result", () => {
  const content = completionSummary(job({ result: { output: "done" } }));

  assert.doesNotMatch(content, /collect it with subagent_results/);
  assert.doesNotMatch(content, /Track or collect it/);
  assert.match(content, /Result is ready and included below/);
});

test("failed job without output keeps the diagnostic advice", () => {
  const content = completionSummary(
    job({
      status: "failed",
      error: "Model turn exceeded hard wall time 60000 ms",
    }),
  );

  assert.match(content, /failed/);
  assert.match(content, /Error: Model turn exceeded hard wall time/);
  assert.match(content, /Recovery \(timeout\):/);
  assert.match(content, /not a negative research result/);
  assert.doesNotMatch(content, /collect it with subagent_results/);
});

test("failed workflow without a failed task stage still reports the error", () => {
  const content = completionSummary(
    job({ kind: "workflow", status: "failed", error: "workflow aborted" }),
  );

  assert.match(content, /Error: workflow aborted/);
  assert.doesNotMatch(content, /collect it with subagent_results/);
});

test("oversized output is truncated and points back at subagent_results", () => {
  const output = `${"LINE_OF_RESULT=1\n".repeat(1_000)}TAIL_SENTINEL`;
  assert.ok(output.length > 4_000);
  const content = completionSummary(job({ result: { output } }));

  assert.match(content, /Result is ready and included below/);
  assert.doesNotMatch(content, /TAIL_SENTINEL/);
  assert.ok(content.includes(output.slice(0, 4_000)), "notification keeps the leading part of the result");
  assert.match(content, /truncated/);
  assert.match(content, /subagent_results/);
  assert.match(content, /workId=work-1/);
});

test("workflow result output is carried inline", () => {
  const content = completionSummary(
    job({
      kind: "workflow",
      status: "completed",
      result: {
        workflowId: "wf-1",
        label: "Replay",
        status: "completed",
        attempt: 1,
        stages: [
          {
            label: "Stage 1",
            status: "completed",
            tasks: [{ key: "t1", label: "Task 1", status: "completed", output: "STAGE_ONE_FINDING" }],
          },
        ],
      },
    }),
  );

  assert.match(content, /STAGE_ONE_FINDING/);
  assert.doesNotMatch(content, /collect it with subagent_results/);
});