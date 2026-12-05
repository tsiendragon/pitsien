import type { AgentTool } from "@earendil-works/pi-agent-core";
import { fauxAssistantMessage, fauxToolCall } from "@earendil-works/pi-ai";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { Type } from "typebox";
import { afterEach, describe, expect, it, vi } from "vitest";
import { createHarness, getMessageText, getUserTexts, type Harness } from "./harness.ts";

interface WaitingRun {
	harness: Harness;
	extensionApi: ExtensionAPI;
	promptPromise: Promise<void>;
	waitForToolStart: Promise<void>;
	releaseToolExecution: () => void;
}

async function createWaitingRun(extensionFactories?: Array<(pi: ExtensionAPI) => void>): Promise<WaitingRun> {
	let releaseToolExecution: (() => void) | undefined;
	const toolRelease = new Promise<void>((resolve) => {
		releaseToolExecution = resolve;
	});
	const waitTool: AgentTool = {
		name: "wait",
		label: "Wait",
		description: "Wait for the test to release execution",
		parameters: Type.Object({}),
		execute: async () => {
			await toolRelease;
			return { content: [{ type: "text", text: "released" }], details: {} };
		},
	};
	let extensionApi: ExtensionAPI | undefined;
	const harness = await createHarness({
		tools: [waitTool],
		extensionFactories: [
			(pi) => {
				extensionApi = pi;
			},
			...(extensionFactories ?? []),
		],
	});
	if (!extensionApi) throw new Error("Test extension was not initialized");

	const waitForToolStart = new Promise<void>((resolve) => {
		const unsubscribe = harness.session.subscribe((event) => {
			if (event.type === "tool_execution_start" && event.toolName === "wait") {
				unsubscribe();
				resolve();
			}
		});
	});
	const promptPromise = harness.session.prompt("start");
	promptPromise.catch(() => {});
	return {
		harness,
		extensionApi,
		promptPromise,
		waitForToolStart,
		releaseToolExecution: () => releaseToolExecution?.(),
	};
}

function getCustomTexts(harness: Harness): string[] {
	return harness.session.messages.flatMap((message) =>
		message.role === "custom" ? [`${message.customType}:${getMessageText(message)}`] : [],
	);
}

describe("AgentSession custom message delivery", () => {
	const harnesses: Harness[] = [];

	afterEach(() => {
		while (harnesses.length > 0) harnesses.pop()?.cleanup();
	});

	// Regression: Esc restored queued user text by clearing the agent queues, permanently dropping
	// custom completion notifications that extensions had already marked as delivered.
	it("delivers a follow-up completion after clearQueue and abort while discarding queued user text", async () => {
		const waiting = await createWaitingRun();
		const { harness, extensionApi, promptPromise, waitForToolStart, releaseToolExecution } = waiting;
		harnesses.push(harness);
		harness.setResponses([
			fauxAssistantMessage(fauxToolCall("wait", {}), { stopReason: "toolUse" }),
			fauxAssistantMessage("completion handled"),
		]);

		await waitForToolStart;
		await harness.session.steer("discard steering");
		await harness.session.followUp("discard follow-up");
		const delivery = extensionApi.sendMessage(
			{ customType: "subagent-workbench-completion", content: "subagent finished", display: true },
			{ triggerTurn: true, deliverAs: "followUp" },
		);
		const observedDelivery = delivery.then(
			() => "resolved",
			() => "rejected",
		);

		expect(harness.session.clearQueue()).toEqual({
			steering: ["discard steering"],
			followUp: ["discard follow-up"],
		});
		const abortPromise = harness.session.abort();
		releaseToolExecution();
		await Promise.all([promptPromise, abortPromise]);
		expect(await observedDelivery).toBe("rejected");

		expect(getUserTexts(harness)).toEqual(["start"]);
		expect(getCustomTexts(harness)).toEqual(["subagent-workbench-completion:subagent finished"]);
		expect(harness.eventsOfType("agent_settled").map((event) => event.aborted)).toEqual([true, false]);
		expect(harness.eventsOfType("agent_start")).toHaveLength(2);
	});

	it("delivers a steering completion after a normally settled run", async () => {
		const waiting = await createWaitingRun();
		const { harness, extensionApi, promptPromise, waitForToolStart, releaseToolExecution } = waiting;
		harnesses.push(harness);
		harness.setResponses([
			fauxAssistantMessage(fauxToolCall("wait", {}), { stopReason: "toolUse" }),
			fauxAssistantMessage("completion handled"),
		]);

		await waitForToolStart;
		const delivery = extensionApi.sendMessage(
			{ customType: "completion", content: "finished normally", display: false },
			{ triggerTurn: true, deliverAs: "steer" },
		);
		const observedDelivery = delivery.then(
			() => "resolved",
			() => "rejected",
		);
		harness.session.clearQueue();
		releaseToolExecution();
		await promptPromise;
		expect(await observedDelivery).toBe("rejected");

		expect(getCustomTexts(harness)).toEqual(["completion:finished normally"]);
		expect(harness.eventsOfType("agent_settled").map((event) => event.aborted)).toEqual([false, false]);
		expect(harness.eventsOfType("agent_start")).toHaveLength(2);
	});

	it("persists context-only messages at turn end and preserves FIFO across a triggered run", async () => {
		const waiting = await createWaitingRun();
		const { harness, extensionApi, promptPromise, waitForToolStart, releaseToolExecution } = waiting;
		harnesses.push(harness);
		harness.setResponses([
			fauxAssistantMessage(fauxToolCall("wait", {}), { stopReason: "toolUse" }),
			fauxAssistantMessage("first"),
			fauxAssistantMessage("second"),
		]);

		await waitForToolStart;
		const deliveries = [
			extensionApi.sendMessage(
				{ customType: "context", content: "before both runs", display: false },
				{ triggerTurn: false, deliverAs: "followUp" },
			),
			extensionApi.sendMessage(
				{ customType: "first", content: "first run", display: false },
				{ triggerTurn: true, deliverAs: "steer" },
			),
			extensionApi.sendMessage(
				{ customType: "second", content: "second run", display: false },
				{ triggerTurn: true, deliverAs: "steer" },
			),
		];
		releaseToolExecution();
		await promptPromise;
		await Promise.all(deliveries);

		expect(getCustomTexts(harness)).toEqual(["context:before both runs", "first:first run", "second:second run"]);
		expect(harness.eventsOfType("agent_start")).toHaveLength(1);
	});

	it("injects a custom steer message before the next request in the same run", async () => {
		const waiting = await createWaitingRun();
		const { harness, extensionApi, promptPromise, waitForToolStart, releaseToolExecution } = waiting;
		harnesses.push(harness);
		const requestTexts: string[][] = [];
		harness.setResponses([
			fauxAssistantMessage(fauxToolCall("wait", {}), { stopReason: "toolUse" }),
			(context) => {
				requestTexts.push(
					context.messages.flatMap((message) =>
						message.role === "user" && typeof message.content !== "string"
							? message.content.flatMap((part) => (part.type === "text" ? [part.text] : []))
							: [],
					),
				);
				return fauxAssistantMessage("steered");
			},
		]);

		await waitForToolStart;
		const delivery = extensionApi.sendMessage(
			{ customType: "steer", content: "correct course", display: false },
			{ triggerTurn: true, deliverAs: "steer" },
		);
		releaseToolExecution();
		await Promise.all([promptPromise, delivery]);

		expect(harness.faux.state.callCount).toBe(2);
		expect(requestTexts).toEqual([["start", "correct course"]]);
		expect(harness.eventsOfType("agent_start")).toHaveLength(1);
		expect(harness.eventsOfType("agent_settled")).toHaveLength(1);
	});

	it("continues with a custom follow-up in the same run", async () => {
		const waiting = await createWaitingRun();
		const { harness, extensionApi, promptPromise, waitForToolStart, releaseToolExecution } = waiting;
		harnesses.push(harness);
		const requestTexts: string[][] = [];
		harness.setResponses([
			fauxAssistantMessage(fauxToolCall("wait", {}), { stopReason: "toolUse" }),
			(context) => {
				requestTexts.push(
					context.messages.flatMap((message) =>
						message.role === "user" && typeof message.content !== "string"
							? message.content.flatMap((part) => (part.type === "text" ? [part.text] : []))
							: [],
					),
				);
				return fauxAssistantMessage("original response");
			},
			(context) => {
				requestTexts.push(
					context.messages.flatMap((message) =>
						message.role === "user" && typeof message.content !== "string"
							? message.content.flatMap((part) => (part.type === "text" ? [part.text] : []))
							: [],
					),
				);
				return fauxAssistantMessage("follow-up response");
			},
		]);

		await waitForToolStart;
		const delivery = extensionApi.sendMessage(
			{ customType: "follow-up", content: "continue afterwards", display: false },
			{ triggerTurn: true, deliverAs: "followUp" },
		);
		releaseToolExecution();
		await Promise.all([promptPromise, delivery]);

		expect(harness.faux.state.callCount).toBe(3);
		expect(requestTexts).toEqual([["start"], ["start", "continue afterwards"]]);
		expect(harness.eventsOfType("agent_start")).toHaveLength(1);
		expect(harness.eventsOfType("agent_settled")).toHaveLength(1);
	});

	it("delivers a rescued custom message exactly once after clearQueue without an abort", async () => {
		const waiting = await createWaitingRun();
		const { harness, extensionApi, promptPromise, waitForToolStart, releaseToolExecution } = waiting;
		harnesses.push(harness);
		harness.setResponses([
			fauxAssistantMessage(fauxToolCall("wait", {}), { stopReason: "toolUse" }),
			fauxAssistantMessage("original response"),
			fauxAssistantMessage("rescued response"),
		]);

		await waitForToolStart;
		await harness.session.steer("discard steering");
		await harness.session.followUp("discard follow-up");
		const delivery = extensionApi.sendMessage(
			{ customType: "rescued", content: "keep custom", display: false },
			{ triggerTurn: true, deliverAs: "followUp" },
		);
		const observedDelivery = delivery.then(
			() => "resolved",
			() => "rejected",
		);
		expect(harness.session.clearQueue()).toEqual({
			steering: ["discard steering"],
			followUp: ["discard follow-up"],
		});
		releaseToolExecution();
		await promptPromise;
		expect(await observedDelivery).toBe("rejected");

		expect(getCustomTexts(harness)).toEqual(["rescued:keep custom"]);
		expect(getUserTexts(harness)).toEqual(["start"]);
		expect(harness.faux.state.callCount).toBe(3);
		expect(harness.eventsOfType("agent_start")).toHaveLength(2);
	});

	it("does not redeliver an agent-consumed custom message when no queue is cleared", async () => {
		const waiting = await createWaitingRun();
		const { harness, extensionApi, promptPromise, waitForToolStart, releaseToolExecution } = waiting;
		harnesses.push(harness);
		harness.setResponses([
			fauxAssistantMessage(fauxToolCall("wait", {}), { stopReason: "toolUse" }),
			fauxAssistantMessage("steered response"),
		]);

		await waitForToolStart;
		const delivery = extensionApi.sendMessage(
			{ customType: "consumed", content: "deliver once", display: false },
			{ triggerTurn: true, deliverAs: "steer" },
		);
		releaseToolExecution();
		await Promise.all([promptPromise, delivery]);

		expect(getCustomTexts(harness)).toEqual(["consumed:deliver once"]);
		expect(harness.faux.state.callCount).toBe(2);
		expect(harness.eventsOfType("agent_start")).toHaveLength(1);
	});

	it("rejects a streaming context-only delivery when persistence fails at turn end", async () => {
		let extensionApi: ExtensionAPI | undefined;
		const turnEnded = Promise.withResolvers<void>();
		const releaseTurnEnd = Promise.withResolvers<void>();
		const harness = await createHarness({
			extensionFactories: [
				(pi) => {
					extensionApi = pi;
					pi.on("turn_end", async () => {
						turnEnded.resolve();
						await releaseTurnEnd.promise;
					});
				},
			],
		});
		harnesses.push(harness);
		if (!extensionApi) throw new Error("Test extension was not initialized");
		harness.setResponses([fauxAssistantMessage("done")]);
		const errors: Array<{ extensionPath: string; event: string; error: string }> = [];
		harness.session.extensionRunner.onError((error) => errors.push(error));
		vi.spyOn(harness.sessionManager, "appendCustomMessageEntry").mockImplementation(() => {
			throw new Error("deferred persistence failed");
		});

		const promptPromise = harness.session.prompt("start");
		await turnEnded.promise;
		const delivery = extensionApi.sendMessage(
			{ customType: "completion", content: "cannot persist later", display: false },
			{ triggerTurn: false, deliverAs: "followUp" },
		);
		const observedDelivery = delivery.then(
			() => "resolved",
			() => "rejected",
		);
		expect(await Promise.race([observedDelivery, Promise.resolve("pending")])).toBe("pending");

		releaseTurnEnd.resolve();
		await promptPromise;
		await expect(delivery).rejects.toThrow("deferred persistence failed");
		expect(errors).toContainEqual({
			extensionPath: "<runtime>",
			event: "send_message",
			error: "deferred persistence failed",
		});
	});

	it("does not redeliver at settlement when cleared during the drain-to-message_start window", async () => {
		const messageStarted = Promise.withResolvers<void>();
		const releaseMessageStart = Promise.withResolvers<void>();
		const waiting = await createWaitingRun([
			(pi) => {
				pi.on("message_start", async (event) => {
					if (event.message.role !== "custom" || event.message.customType !== "drained") return;
					messageStarted.resolve();
					await releaseMessageStart.promise;
				});
			},
		]);
		const { harness, extensionApi, promptPromise, waitForToolStart, releaseToolExecution } = waiting;
		harnesses.push(harness);
		harness.setResponses([
			fauxAssistantMessage(fauxToolCall("wait", {}), { stopReason: "toolUse" }),
			fauxAssistantMessage("done"),
		]);
		await waitForToolStart;
		const delivery = extensionApi.sendMessage(
			{ customType: "drained", content: "already consumed", display: false },
			{ triggerTurn: true, deliverAs: "steer" },
		);
		releaseToolExecution();
		await messageStarted.promise;
		harness.session.clearQueue();
		releaseMessageStart.resolve();
		await Promise.all([promptPromise, delivery]);

		expect(getCustomTexts(harness)).toEqual(["drained:already consumed"]);
		expect(harness.eventsOfType("agent_settled")).toHaveLength(1);
		// Consuming the steer message necessarily causes a second provider request. The exact
		// message and settlement assertions above guard against redelivery, not request count.
		expect(harness.faux.state.callCount).toBe(2);
	});

	it("resolves an already persisted custom delivery when its message_end handler clears the queue", async () => {
		const messageEnded = Promise.withResolvers<void>();
		const releaseMessageEnd = Promise.withResolvers<void>();
		const waiting = await createWaitingRun([
			(pi) => {
				pi.on("message_end", async (event) => {
					if (event.message.role !== "custom" || event.message.customType !== "persisted") return;
					waiting.harness.session.clearQueue();
					messageEnded.resolve();
					await releaseMessageEnd.promise;
				});
			},
		]);
		const { harness, extensionApi, promptPromise, waitForToolStart, releaseToolExecution } = waiting;
		harnesses.push(harness);
		harness.setResponses([
			fauxAssistantMessage(fauxToolCall("wait", {}), { stopReason: "toolUse" }),
			fauxAssistantMessage("done"),
		]);
		await waitForToolStart;
		const delivery = extensionApi.sendMessage(
			{ customType: "persisted", content: "already stored", display: false },
			{ triggerTurn: true, deliverAs: "steer" },
		);
		const observedDelivery = delivery.then(
			() => "resolved",
			() => "rejected",
		);
		releaseToolExecution();
		await messageEnded.promise;

		const deliveryTimeout = Promise.withResolvers<"pending">();
		const deliveryTimer = setTimeout(() => deliveryTimeout.resolve("pending"), 250);
		try {
			expect(await Promise.race([observedDelivery, deliveryTimeout.promise])).toBe("resolved");
		} finally {
			clearTimeout(deliveryTimer);
			releaseMessageEnd.resolve();
		}
		await promptPromise;
		expect(getCustomTexts(harness)).toEqual(["persisted:already stored"]);
	});

	it("rejects a deferred trigger delivery when its post-settle run cannot start", async () => {
		let delivery: Promise<void> | undefined;
		const harness = await createHarness({
			extensionFactories: [
				(pi) => {
					pi.on("agent_settled", () => {
						if (delivery) return;
						delivery = pi.sendMessage(
							{ customType: "deferred", content: "must start later", display: false },
							{ triggerTurn: true, deliverAs: "steer" },
						);
					});
				},
			],
		});
		harnesses.push(harness);
		harness.setResponses([fauxAssistantMessage("done")]);
		vi.spyOn(harness.sessionManager, "appendCustomMessageEntry").mockImplementation(() => {
			throw new Error("post-settle start failed");
		});

		await harness.session.prompt("start");

		await expect(delivery).rejects.toThrow("post-settle start failed");
		expect(getCustomTexts(harness)).toEqual([]);
	});

	it("returns a Promise that rejects and reports when custom message delivery fails", async () => {
		let extensionApi: ExtensionAPI | undefined;
		const harness = await createHarness({
			extensionFactories: [
				(pi) => {
					extensionApi = pi;
				},
			],
		});
		harnesses.push(harness);
		const errors: Array<{ extensionPath: string; event: string; error: string }> = [];
		harness.session.extensionRunner.onError((error) => errors.push(error));

		vi.spyOn(harness.sessionManager, "appendCustomMessageEntry").mockImplementation(() => {
			throw new Error("custom delivery failed");
		});
		const sendPromise = extensionApi?.sendMessage(
			{ customType: "completion", content: "cannot persist", display: false },
			{ triggerTurn: false, deliverAs: "followUp" },
		);
		expect(sendPromise).toBeInstanceOf(Promise);
		await expect(sendPromise).rejects.toThrow("custom delivery failed");

		expect(errors).toContainEqual({
			extensionPath: "<runtime>",
			event: "send_message",
			error: "custom delivery failed",
		});
	});
});
