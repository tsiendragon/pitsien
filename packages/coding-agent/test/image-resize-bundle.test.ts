import { execFileSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { Worker } from "node:worker_threads";
import { build } from "esbuild";
import { afterAll, beforeAll, describe, expect, it } from "vitest";

const packageDir = fileURLToPath(new URL("..", import.meta.url));
const repoRoot = resolve(packageDir, "../..");
const tinyPng = new Uint8Array(
	Buffer.from(
		"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg==",
		"base64",
	),
);

interface ResizeResult {
	data: string;
	mimeType: string;
	width: number;
	height: number;
	wasResized: boolean;
}

interface IncomingMessage {
	type?: string;
	result?: ResizeResult;
	error?: string;
}

interface ProcessResult {
	ok: boolean;
	message?: string;
}

describe("self-contained image resize release bundle", () => {
	let releaseDir: string;
	let workerPath: string;
	let imageEntryPath: string;
	let fixtureOutput = "";

	beforeAll(async () => {
		releaseDir = mkdtempSync(join(tmpdir(), "pi-image-release-"));
		const distDir = join(releaseDir, "dist");
		const chunksDir = join(distDir, "bundle/chunks");
		workerPath = join(chunksDir, "image-resize-worker.js");
		imageEntryPath = join(chunksDir, "image-entry.js");
		mkdirSync(chunksDir, { recursive: true });
		await build({
			absWorkingDir: repoRoot,
			banner: {
				js: 'import { createRequire as __piCreateRequire } from "node:module"; const require = __piCreateRequire(import.meta.url);',
			},
			bundle: true,
			define: { PI_BUNDLED_NODE: "true" },
			entryPoints: [join(packageDir, "src/utils/image-resize-worker.ts")],
			external: ["@silvia-odwyer/photon-node"],
			format: "esm",
			outfile: workerPath,
			platform: "node",
			target: "node22.19",
			tsconfigRaw: { compilerOptions: {} },
		});
		execFileSync(process.execPath, [join(packageDir, "scripts/copy-photon-assets.mjs"), join(distDir, "photon")], {
			cwd: repoRoot,
		});
		writeFileSync(join(releaseDir, "package.json"), '{"type":"module"}\n');
		const imageFixture = join(releaseDir, "image-fixture.ts");
		writeFileSync(
			imageFixture,
			`export { processImage } from ${JSON.stringify(join(packageDir, "src/utils/image-process.ts"))}; export { resizeImage } from ${JSON.stringify(join(packageDir, "src/utils/image-resize.ts"))};\n`,
		);
		await build({
			absWorkingDir: repoRoot,
			banner: {
				js: 'import { createRequire as __piCreateRequire } from "node:module"; const require = __piCreateRequire(import.meta.url);',
			},
			bundle: true,
			define: { PI_BUNDLED_NODE: "true" },
			entryPoints: [imageFixture],
			external: ["@silvia-odwyer/photon-node"],
			format: "esm",
			outfile: imageEntryPath,
			platform: "node",
			target: "node22.19",
			tsconfigRaw: { compilerOptions: {} },
		});
		// The fixture stays outside this process: it records the Worker targets the bundled
		// entry actually requests through a resolve hook, so no compressed function name or
		// monkey-patch of the in-process fallback is involved.
		const shimDir = join(releaseDir, "worker-shim");
		mkdirSync(shimDir, { recursive: true });
		writeFileSync(
			join(shimDir, "hooks.mjs"),
			`export async function resolve(specifier, context, next) {
	if (specifier === "node:worker_threads" && !String(context.parentURL ?? "").includes("worker-threads-shim")) {
		return { url: new URL("./worker-threads-shim.mjs", import.meta.url).href, shortCircuit: true };
	}
	return next(specifier, context);
}
`,
		);
		writeFileSync(
			join(shimDir, "worker-threads-shim.mjs"),
			`import * as real from "node:worker_threads";
export const realWorkerThreads = real;
export const workerTargets = [];
/** Every message the parent process receives on a resize worker channel. */
export const workerMessages = [];
export class Worker extends real.Worker {
	constructor(specifier, options) {
		super(specifier, options);
		workerTargets.push(specifier instanceof URL ? specifier.href : String(specifier));
		this.on("message", (message) => workerMessages.push(message));
	}
}
`,
		);
		const fixturePath = join(releaseDir, "data-url-worker-fixture.mjs");
		writeFileSync(
			fixturePath,
			`import { register } from "node:module";
import { Buffer } from "node:buffer";
import { pathToFileURL } from "node:url";
const shim = await import("./worker-shim/worker-threads-shim.mjs");
register("./worker-shim/hooks.mjs", import.meta.url);
const entry = ${JSON.stringify(imageEntryPath)};
const { resizeImage, processImage } = await import(pathToFileURL(entry).href);
const bytes = Buffer.from(${JSON.stringify(Buffer.from(tinyPng).toString("base64"))}, "base64");
const result = await resizeImage(bytes, "image/png");
const invalid = await processImage(Buffer.from("not a PNG"), "image/png");
console.log("BUNDLE_RESULT:" + JSON.stringify({ workerTargets: shim.workerTargets, workerMessages: shim.workerMessages, result, invalid }));
`,
		);
		fixtureOutput = execFileSync(process.execPath, [fixturePath], { encoding: "utf8", timeout: 60_000 });
	}, 120_000);

	afterAll(() => {
		rmSync(releaseDir, { recursive: true, force: true });
	});

	async function resize(inputBytes: Uint8Array): Promise<ResizeResult> {
		const worker = new Worker(workerPath);
		try {
			return await new Promise((resolve, reject) => {
				worker.once("message", (message: { result?: ResizeResult; error?: string }) => {
					if (message.error) reject(new Error(message.error));
					else resolve(message.result!);
				});
				worker.once("error", reject);
				worker.postMessage({ inputBytes, mimeType: "image/png" });
			});
		} finally {
			await worker.terminate();
		}
	}

	it("loads its own Photon/WASM and processes a minimal PNG without installed dependencies", async () => {
		expect(existsSync(join(releaseDir, "node_modules"))).toBe(false);
		await expect(resize(tinyPng)).resolves.toMatchObject({ width: 1, height: 1, wasResized: false });
	});

	it("resizes an extreme aspect ratio through the release worker", async () => {
		const { createRequire } = await import("node:module");
		const photon = createRequire(import.meta.url)(
			"@silvia-odwyer/photon-node",
		) as typeof import("@silvia-odwyer/photon-node");
		const image = new photon.PhotonImage(new Uint8Array(4001 * 4).fill(255), 4001, 1);
		const bytes = image.get_bytes();
		image.free();

		await expect(resize(bytes)).resolves.toMatchObject({ width: 2000, height: 1, wasResized: true });
	});

	it("runs resizeImage through a bundled Node data-URL worker, not its in-process fallback", async () => {
		const line = fixtureOutput.split("\n").find((entry) => entry.startsWith("BUNDLE_RESULT:"));
		expect(line).toBeDefined();
		const output = JSON.parse(line!.slice("BUNDLE_RESULT:".length)) as {
			workerTargets: string[];
			workerMessages: IncomingMessage[];
			result: ResizeResult;
			invalid: ProcessResult;
		};

		// Each bundled resize asked node:worker_threads for a data-URL worker whose bootstrap
		// imports the shipped worker chunk through an absolute path.
		expect(output.workerTargets).toHaveLength(2);
		for (const target of output.workerTargets) {
			expect(target).toMatch(/^data:text\/javascript;base64,/);
			const bootstrap = Buffer.from(target.split(",")[1], "base64").toString("utf8");
			expect(bootstrap).toBe(`import(${JSON.stringify(pathToFileURL(workerPath).href)});`);
		}

		// The successful resize was answered *on the worker channel*: that reply can only be
		// produced by image-resize-worker.ts running in the worker thread, and it is byte-for-byte
		// the value resizeImage returned. Had the in-process fallback produced the result, no such
		// message would exist (the fallback runs only after the worker channel fails).
		const replies = output.workerMessages.filter(
			(message) => message.type === "pi:image-resize-response" && "result" in message,
		);
		expect(replies).toHaveLength(1);
		expect(replies[0].result).toEqual(output.result);
		expect(output.result).toMatchObject({ width: 1, height: 1, wasResized: false });
		expect(output.result.data).toMatch(/^iVBORw0KGgo/);

		// The undecodable input is reported as an image omission, and the worker did reach the
		// decode step (its error reply is visible on the same channel before the fallback retried).
		expect(output.invalid).toEqual({ ok: false, message: "[Image omitted: Could not decode the image.]" });
		const errorReplies = output.workerMessages.filter(
			(message) => message.type === "pi:image-resize-response" && "error" in message,
		);
		expect(errorReplies).toHaveLength(1);
		expect(errorReplies[0].error).toBe("Could not decode the image");
	});

	it("builds the data-URL worker as a real worker whose import target executes", async () => {
		const line = fixtureOutput.split("\n").find((entry) => entry.startsWith("BUNDLE_RESULT:"));
		const output = JSON.parse(line!.slice("BUNDLE_RESULT:".length)) as { workerTargets: string[] };
		const worker = new Worker(new URL(output.workerTargets[0]));
		expect(worker.threadId).toBeGreaterThan(0);
		try {
			const executed = await new Promise<boolean>((resolve, reject) => {
				worker.once("message", () => resolve(true));
				worker.once("error", (error) => reject(error));
				// The worker module only answers requests, so an immediate ping proves it loaded
				// the photon/WASM chunk instead of crashing on import.
				worker.postMessage({ inputBytes: tinyPng, mimeType: "image/png" });
				setTimeout(() => resolve(false), 20_000).unref();
			});
			expect(executed).toBe(true);
		} finally {
			await worker.terminate();
		}
	});

	it("ships the photon entry and wasm next to the bundle", () => {
		expect(readFileSync(join(releaseDir, "dist/photon/package.json"), "utf8")).toContain("commonjs");
		expect(existsSync(join(releaseDir, "dist/photon/photon_rs_bg.wasm"))).toBe(true);
	});
});
