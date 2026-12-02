/**
 * 轮询节流覆盖 subagent_results 的 wait/status/collect：
 *  - 同一 workId 在 intervalMs 内第二次调用被 block（wait 不再豁免）；
 *  - 被 block 的调用不刷新时间窗；
 *  - intervalMs=0 完全不拦截；
 *  - 不同 workId 互不影响；
 *  - 非 subagent_results 工具不受影响。
 */
import assert from "node:assert/strict";
import { test } from "node:test";

import type { ExtensionAPI, ExtensionContext } from "@earendil-works/pi-coding-agent";

import contextSlim, { evaluatePollThrottle } from "pi-tsien-context-slim/src/index.ts";

type Handler = (event: unknown, ctx: ExtensionContext) => Promise<Record<string, unknown> | undefined>;

function fakePi(): { pi: ExtensionAPI; handlers: Map<string, Handler[]> } {
	const handlers = new Map<string, Handler[]>();
	const pi = {
		on(name: string, handler: Handler) {
			handlers.set(name, [...(handlers.get(name) ?? []), handler]);
			return pi;
		},
	} as unknown as ExtensionAPI;
	return { pi, handlers };
}

const ctx = {
	ui: { notify: () => undefined },
	sessionManager: { getSessionId: () => "test-session" },
} as unknown as ExtensionContext;

function resultsEvent(input: Record<string, unknown>): Record<string, unknown> {
	return { toolName: "subagent_results", input };
}

test("首次 wait 放行；90s 内同 workId 第二次 wait 被 block", async () => {
	const seen = new Map<string, number>();
	const first = evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "wait", waitFor: "all", timeoutMs: 30000, workIds: ["w1"] },
		now: 0,
		intervalMs: 90_000,
		seen,
	});
	assert.equal(first, undefined);

	const second = evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "wait", waitFor: "all", timeoutMs: 30000, workIds: ["w1"] },
		now: 10_000,
		intervalMs: 90_000,
		seen,
	});
	assert.ok(second?.block, "wait 不应再被豁免");
	assert.match(second!.reason!, /重复查询子代理 w1/);
	assert.match(second!.reason!, /PI_SLIM_POLL_INTERVAL=0/);
});

test("首次 status 放行；90s 内同 workId 第二次 status 被 block", () => {
	const seen = new Map<string, number>();
	assert.equal(evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "status", workIds: ["w1"] },
		now: 0,
		intervalMs: 90_000,
		seen,
	}), undefined);
	assert.ok(evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "status", workIds: ["w1"] },
		now: 10_000,
		intervalMs: 90_000,
		seen,
	})?.block);
});

test("被 block 的调用不刷新时间窗：再等 90s 后重新放行", () => {
	const seen = new Map<string, number>();
	assert.equal(evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "wait", workIds: ["w1"] },
		now: 0,
		intervalMs: 90_000,
		seen,
	}), undefined);
	// 10s 时被 block；若刷新窗口，100s 时仍会命中（100-10=90 < 90 为 false，需更精细验证）。
	assert.ok(evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "wait", workIds: ["w1"] },
		now: 10_000,
		intervalMs: 90_000,
		seen,
	})?.block);
	// 80s 时仍被 block（距首次放行 80s < 90s），不能刷新窗口。
	assert.ok(evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "wait", workIds: ["w1"] },
		now: 80_000,
		intervalMs: 90_000,
		seen,
	})?.block);
	// 90s 后放行。若之前 block 刷新了窗口，这里仍会被 block。
	assert.equal(evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "wait", workIds: ["w1"] },
		now: 90_000,
		intervalMs: 90_000,
		seen,
	}), undefined);
});

test("intervalMs = 0 时完全不拦截", () => {
	const seen = new Map<string, number>();
	for (let i = 0; i < 3; i++) {
		assert.equal(evaluatePollThrottle({
			toolName: "subagent_results",
			input: { mode: "wait", workIds: ["w1"] },
			now: i * 1000,
			intervalMs: 0,
			seen,
		}), undefined);
	}
});

test("不同 workId 互不影响", () => {
	const seen = new Map<string, number>();
	assert.equal(evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "status", workIds: ["w1"] },
		now: 0,
		intervalMs: 90_000,
		seen,
	}), undefined);
	// w2 从未被查询，放行。
	assert.equal(evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "status", workIds: ["w2"] },
		now: 1000,
		intervalMs: 90_000,
		seen,
	}), undefined);
	// 混合 w1+w2：w1 命中，block 并只报 w1。
	// w1+w2 都在窗口内（w2 上次在 now=1000 被记录），一起被拦。
	const mixed = evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "status", workIds: ["w1", "w2"] },
		now: 2000,
		intervalMs: 90_000,
		seen,
	});
	assert.ok(mixed?.block);
	assert.match(mixed!.reason!, /w1/);
	assert.match(mixed!.reason!, /w2/);
});

test("非 subagent_results 的工具调用不受影响", () => {
	const seen = new Map<string, number>();
	assert.equal(evaluatePollThrottle({
		toolName: "bash",
		input: { command: "ls" },
		now: 0,
		intervalMs: 90_000,
		seen,
	}), undefined);
	assert.equal(evaluatePollThrottle({
		toolName: "subagent_results",
		input: { mode: "wait" },
		now: 0,
		intervalMs: 90_000,
		seen,
	}), undefined, "无 workIds 不拦截");
});

test("pi.on('tool_call') 走同一套判断：wait 在 90s 内被 block", async () => {
	// 作为子代理运行时 isSubagentProcess 会短路；本测试要走到 tool_call 逻辑，临时清掉标记。
	const savedChild = process.env.PI_SUBAGENT_WORKBENCH_CHILD;
	const savedTrace = process.env.PI_TRACE_CONTEXT;
	delete process.env.PI_SUBAGENT_WORKBENCH_CHILD;
	delete process.env.PI_TRACE_CONTEXT;
	try {
		const { pi, handlers } = fakePi();
		contextSlim(pi);
		const handler = handlers.get("tool_call")![0]!;

		// 第一次 wait 放行。
		assert.equal(await handler(resultsEvent({ mode: "wait", workIds: ["hook-w1"] }), ctx), undefined);
		// 立刻第二次 wait，应被 block。
		const blocked = await handler(resultsEvent({ mode: "wait", workIds: ["hook-w1"] }), ctx);
		assert.ok(blocked?.block);
		assert.match(String(blocked!.reason), /结束本轮/);
		// 非 subagent_results 工具不受影响（bash 不在拦截列表里）。
		assert.equal(await handler({ toolName: "bash", input: { command: "ls" } }, ctx), undefined);
	} finally {
		if (savedChild !== undefined) process.env.PI_SUBAGENT_WORKBENCH_CHILD = savedChild;
		if (savedTrace !== undefined) process.env.PI_TRACE_CONTEXT = savedTrace;
	}
});
