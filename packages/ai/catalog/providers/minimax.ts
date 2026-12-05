import { defineProvider, modelsDevModels, type ProviderContext } from "../define.ts";
import { getEffortThinkingLevelMap } from "../reasoning.ts";

// MiniMax asked to hide older models from its direct providers (#2596).
const HIDDEN_MODEL_IDS = new Set(["MiniMax-M2", "MiniMax-M2.1", "MiniMax-M2.5", "MiniMax-M2.5-highspeed"]);

// MiniMax-M4: models.dev lists image input for the model, but MiniMax publishes no image
// matrix for it and models.dev v2 marks attachment as unsupported, so it stays text-only.
// maxTokens (262144) also comes from models.dev: MiniMax publishes no output limit.
const MINIMAX_M4 = "MiniMax-M4";

// MiniMax's China quickstart documents https://api.minimax.cn/anthropic for M4; the older
// China models stay on the provider's https://api.minimaxi.com/anthropic host.
const MINIMAX_CN_M4_BASE_URL = "https://api.minimax.cn/anthropic";

/** MiniMax's Anthropic-compatible API. The SDK appends /v1/messages. */
export function minimaxModels(ctx: ProviderContext, source: string, baseUrl: string) {
	return modelsDevModels(ctx, source, {
		api: "anthropic-messages",
		baseUrl,
		recordReasoning: false,
		include: (model) => !HIDDEN_MODEL_IDS.has(model.id),
		map: (model, source) => {
			// Models with effort levels (e.g. MiniMax-M3.1-Flash) take adaptive thinking with
			// output_config.effort and reject thinking.type="disabled" (no "none" effort, so off is null).
			const thinkingLevelMap = getEffortThinkingLevelMap(source.reasoningOptions ?? []);
			const mapped = thinkingLevelMap
				? { ...model, thinkingLevelMap, compat: { forceAdaptiveThinking: true } }
				: model;
			if (mapped.id === MINIMAX_M4) {
				mapped.input = ["text"];
				if (ctx.providerId === "minimax-cn") mapped.baseUrl = MINIMAX_CN_M4_BASE_URL;
			}
			return mapped;
		},
	});
}

export default defineProvider({
	id: "minimax",
	models: (ctx) => minimaxModels(ctx, "minimax", "https://api.minimax.io/anthropic"),
});
