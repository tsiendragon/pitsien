// The wire's goal progress must stay assignable to the dashboard's richer GoalProgress:
// the dashboard re-exports the wire shape and extends it with goal-anchor-only counters.

import { describe, expect, it } from "vitest";
import type { GoalProgress } from "../../../apps/dashboard/shared/src/goal-anchor.ts";
import type { LiveSessionGoalProgress } from "../src/index.ts";

describe("LiveSessionGoalProgress vs dashboard GoalProgress", () => {
	it("accepts a dashboard GoalProgress wherever the wire shape is expected", () => {
		const dashboard: GoalProgress = {
			done: 2,
			total: 5,
			needsUser: 1,
			stale: false,
			milestonesTotal: 3,
			status: "active",
		};
		const wire: LiveSessionGoalProgress = dashboard;
		// The assignment is a widening, not a copy: the dashboard-only fields stay on the value.
		expect(wire).toMatchObject({ done: 2, total: 5, needsUser: 1, stale: false });
	});

	it("accepts the wire shape wherever the dashboard GoalProgress is expected", () => {
		const wire: LiveSessionGoalProgress = { done: 0, total: 1, needsUser: 0, stale: true };
		const dashboard: GoalProgress = wire;
		// The dashboard-only counters stay absent, so no consumer may read them as 0.
		expect(dashboard.milestonesTotal).toBeUndefined();
		expect(dashboard.status).toBeUndefined();
	});

	it("requires every wire field, so a partial goal cannot be sent", () => {
		// @ts-expect-error `stale` is part of the wire contract
		const partial: LiveSessionGoalProgress = { done: 0, total: 0, needsUser: 0 };
		expect(partial).toBeDefined();
	});
});
