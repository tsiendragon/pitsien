import type { ModelsRefreshResult } from "@earendil-works/pi-ai";
import { setKeybindings, type TUI } from "@earendil-works/pi-tui";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { KeybindingsManager } from "../src/core/keybindings.ts";
import { ModelSelectorComponent } from "../src/modes/interactive/components/model-selector.ts";
import { InteractiveMode } from "../src/modes/interactive/interactive-mode.ts";
import { initTheme } from "../src/modes/interactive/theme/theme.ts";
import { stripAnsi } from "../src/utils/ansi.ts";
import { createHarness, type Harness } from "./suite/harness.ts";

const refreshSettingsScope = Reflect.get(
	InteractiveMode.prototype,
	"refreshSettingsDerivedModelScopeAfterCatalogRefresh",
) as (this: object, initialSession: Harness["session"]) => void;

function createRefreshContext(harness: Harness, refreshFromSettings: boolean) {
	return {
		session: harness.session,
		settingsDerivedScopeAtStartup: refreshFromSettings ? harness.session.scopedModels : undefined,
	};
}

describe("interactive settings-derived model scope refresh", () => {
	let harness: Harness | undefined;

	beforeAll(() => initTheme("dark"));
	beforeEach(() => setKeybindings(new KeybindingsManager()));
	afterEach(() => {
		harness?.cleanup();
		harness = undefined;
		vi.restoreAllMocks();
	});

	it("adds a newly available configured model to the scoped picker without widening scope", async () => {
		const provider = "faux";
		harness = await createHarness({
			provider,
			models: [{ id: "initial", reasoning: true }, { id: "refreshed", reasoning: true }, { id: "unrelated" }],
			settings: { enabledModels: [`${provider}/initial:high`, `${provider}/refreshed:high`] },
		});
		const [initial, , unrelated] = harness.models;
		harness.session.setScopedModels([{ model: initial, thinkingLevel: "high" }]);
		vi.spyOn(harness.session.modelRuntime, "getAvailableSnapshot").mockReturnValue([initial, unrelated]);
		const context = createRefreshContext(harness, true);
		let scopedModels = harness.session.scopedModels;
		const selector = new ModelSelectorComponent(
			{ requestRender: () => {} } as unknown as TUI,
			initial,
			harness.session.modelRuntime,
			scopedModels,
			() => {},
			() => {},
			undefined,
			undefined,
			undefined,
			() => scopedModels,
		);
		const refresh = Promise.withResolvers<ModelsRefreshResult>();
		vi.spyOn(harness.session.modelRuntime, "refresh").mockReturnValue(refresh.promise);

		expect(stripAnsi(selector.render(120).join("\n"))).not.toContain("refreshed");
		vi.spyOn(harness.session.modelRuntime, "getAvailableSnapshot").mockReturnValue(harness.models);
		refreshSettingsScope.call(context, harness.session);
		scopedModels = harness.session.scopedModels;
		refresh.resolve({ aborted: false, errors: new Map() });

		await vi.waitFor(() => {
			const rendered = stripAnsi(selector.render(120).join("\n"));
			expect(rendered).toContain("initial [");
			expect(rendered).toContain("refreshed [");
		});
		expect(harness.session.scopedModels.map((scoped) => scoped.model.id)).toEqual(["initial", "refreshed"]);
		expect(harness.session.scopedModels.map((scoped) => scoped.thinkingLevel)).toEqual(["high", "high"]);
		selector.dispose();
	});

	it("preserves an explicit --models scope", async () => {
		harness = await createHarness({
			models: [{ id: "explicit", reasoning: true }, { id: "configured" }],
			settings: { enabledModels: ["fake/configured"] },
		});
		const [explicit] = harness.models;
		harness.session.setScopedModels([{ model: explicit, thinkingLevel: "high" }]);
		vi.spyOn(harness.session.modelRuntime, "getAvailableSnapshot").mockReturnValue(harness.models);
		const context = createRefreshContext(harness, false);

		refreshSettingsScope.call(context, harness.session);

		expect(harness.session.scopedModels).toEqual([{ model: explicit, thinkingLevel: "high" }]);
	});

	it("preserves a manual scope changed while refresh is pending", async () => {
		harness = await createHarness({
			models: [{ id: "initial" }, { id: "manual" }, { id: "configured" }],
			settings: { enabledModels: ["fake/initial", "fake/configured"] },
		});
		const [, manual] = harness.models;
		vi.spyOn(harness.session.modelRuntime, "getAvailableSnapshot").mockReturnValue(harness.models);
		const context = createRefreshContext(harness, true);
		harness.session.setScopedModels([{ model: manual, thinkingLevel: "high" }]);

		refreshSettingsScope.call(context, harness.session);

		expect(harness.session.scopedModels).toEqual([{ model: manual, thinkingLevel: "high" }]);
	});
});
