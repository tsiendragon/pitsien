import * as nodeFs from "node:fs";
import { beforeEach, describe, expect, it, vi } from "vitest";

/**
 * `photon.ts` reaches its dependencies through the real Node module boundary: it calls
 * `createRequire(import.meta.url)` once, then `require("fs")` and — under `isBundledNode` —
 * `require(getBundledPhotonModulePath())`. These mocks keep that boundary intact (genuine
 * `createRequire` over a genuine file URL) and only swap the targets: real `fs`, plus a stub for
 * the bundled Photon entry. The ESM `@silvia-odwyer/photon-node` import is mocked to throw, so an
 * accidental fall-through to it fails the test instead of silently succeeding.
 */
const BUNDLED_PHOTON_SPECIFIER = "/fixture/photon.js";
const mocks = vi.hoisted(() => ({ createRequire: vi.fn(), bundledEntry: vi.fn() }));

vi.mock("node:module", async (importOriginal) => {
	const actual = await importOriginal<typeof import("node:module")>();
	return {
		...actual,
		createRequire: (url: string | URL) => {
			mocks.createRequire(url);
			const realRequire = actual.createRequire(url);
			return (specifier: string): unknown => {
				if (specifier === "fs") return nodeFs;
				if (specifier === BUNDLED_PHOTON_SPECIFIER) return mocks.bundledEntry(specifier);
				return realRequire(specifier);
			};
		},
	};
});
vi.mock("@silvia-odwyer/photon-node", () => {
	throw new Error("the bundled loader must not import @silvia-odwyer/photon-node");
});
vi.mock("../src/config.ts", () => ({
	getBundledPhotonModulePath: vi.fn(() => BUNDLED_PHOTON_SPECIFIER),
	isBundledNode: true,
}));

type PhotonModule = typeof import("../src/utils/photon.ts");
type Photon = Awaited<ReturnType<PhotonModule["loadPhoton"]>>;

function createBundledPhoton(): Photon {
	return { PhotonImage: class {} } as unknown as Photon;
}

/** Re-import photon.ts so its module-level `photonModule`/`loadPromise` cache starts empty. */
async function freshLoadPhoton(): Promise<PhotonModule["loadPhoton"]> {
	vi.resetModules();
	const module = await import("../src/utils/photon.ts");
	// photon.ts requires `fs` once at import time, before any load is requested.
	expect(mocks.createRequire).toHaveBeenCalledTimes(1);
	return module.loadPhoton;
}

function causes(settled: PromiseSettledResult<Photon>[]): unknown[] {
	return settled.map((result) => (result.status === "rejected" ? (result.reason as { cause?: unknown }).cause : null));
}

describe("bundled Photon loading", () => {
	beforeEach(() => {
		vi.resetModules();
		mocks.createRequire.mockClear();
		mocks.bundledEntry.mockReset();
	});

	it("shares one failed load across concurrent callers and retries cleanly", async () => {
		const builtPhoton = createBundledPhoton();
		mocks.bundledEntry
			.mockImplementationOnce(() => {
				throw new Error("first load failed");
			})
			.mockReturnValue(builtPhoton);
		const loadPhoton = await freshLoadPhoton();

		const failedLoads = await Promise.allSettled([loadPhoton(), loadPhoton()]);
		expect(failedLoads.map((result) => result.status)).toEqual(["rejected", "rejected"]);
		for (const result of failedLoads) {
			if (result.status === "rejected") {
				expect(result.reason).toMatchObject({ message: "Could not load the Photon image processor" });
				expect(result.reason.cause).toMatchObject({ message: "first load failed" });
			}
		}
		// Both callers were handed the same pending promise, so the entry is required once.
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(1);

		const [firstRetry, secondRetry] = await Promise.all([loadPhoton(), loadPhoton()]);
		expect(firstRetry).toBe(builtPhoton);
		expect(secondRetry).toBe(builtPhoton);
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(2);

		// The resolved module is cached: no third require, and no rejection is left behind.
		await expect(loadPhoton()).resolves.toBe(builtPhoton);
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(2);
	});

	it("only clears the shared promise that actually failed, so each attempt shares its own", async () => {
		const builtPhoton = createBundledPhoton();
		mocks.bundledEntry
			.mockImplementationOnce(() => {
				throw new Error("attempt 1 failed");
			})
			.mockImplementationOnce(() => {
				throw new Error("attempt 2 failed");
			})
			.mockReturnValue(builtPhoton);
		const loadPhoton = await freshLoadPhoton();

		// Attempt 1: two concurrent callers share one rejected promise; it is cleared afterwards.
		const attempt1 = await Promise.allSettled([loadPhoton(), loadPhoton()]);
		expect(attempt1.map((result) => result.status)).toEqual(["rejected", "rejected"]);
		expect(causes(attempt1)).toEqual([
			expect.objectContaining({ message: "attempt 1 failed" }),
			expect.objectContaining({ message: "attempt 1 failed" }),
		]);
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(1);

		// Attempt 2 must build a *new* promise and share it: two callers, one require, and both
		// report attempt 2's cause (a promise cleared by attempt 1's failure would report attempt 1).
		const attempt2 = await Promise.allSettled([loadPhoton(), loadPhoton()]);
		expect(attempt2.map((result) => result.status)).toEqual(["rejected", "rejected"]);
		expect(causes(attempt2)).toEqual([
			expect.objectContaining({ message: "attempt 2 failed" }),
			expect.objectContaining({ message: "attempt 2 failed" }),
		]);
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(2);

		// Attempt 3 is shared by three concurrent callers and its success is cached for later ones.
		const attempt3 = await Promise.all([loadPhoton(), loadPhoton(), loadPhoton()]);
		expect(attempt3).toEqual([builtPhoton, builtPhoton, builtPhoton]);
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(3);
		await expect(loadPhoton()).resolves.toBe(builtPhoton);
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(3);
	});

	it("does not let an already-failed stale load clear a newer pending retry", async () => {
		const builtPhoton = createBundledPhoton();
		let resolveRetry: (module: Photon) => void = () => undefined;
		mocks.bundledEntry
			.mockImplementationOnce(() => {
				throw new Error("stale attempt failed");
			})
			.mockImplementationOnce(
				() =>
					new Promise<Photon>((resolve) => {
						resolveRetry = resolve;
					}),
			)
			.mockReturnValue(builtPhoton);
		const loadPhoton = await freshLoadPhoton();

		let retriedLoad: Promise<Photon> | undefined;
		// This caller resumes in the microtask that was already queued when the attempt below
		// failed, so it joins a promise that has already rejected. It queues a retry first, so the
		// retry's promise is installed while that stale caller is still pending.
		const staleFollower = Promise.resolve().then(() => {
			queueMicrotask(() => {
				retriedLoad = loadPhoton();
			});
			return loadPhoton();
		});
		const staleLoad = loadPhoton();
		const rejected = { message: "Could not load the Photon image processor" };
		await expect(staleLoad).rejects.toMatchObject(rejected);
		await expect(staleFollower).rejects.toMatchObject(rejected);
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(2);
		expect(retriedLoad).toBeDefined();

		// The retry is still pending: it must still be the shared load, so another caller joins it
		// instead of starting a second concurrent Photon/WASM load. An unconditional clear on the
		// stale rejection would have dropped it here.
		const concurrentCaller = loadPhoton();
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(2);
		resolveRetry(builtPhoton);
		await expect(retriedLoad!).resolves.toBe(builtPhoton);
		await expect(concurrentCaller).resolves.toBe(builtPhoton);
		expect(mocks.bundledEntry).toHaveBeenCalledTimes(2);
	});

	it("creates its require from a real file URL and reuses the real fs module", async () => {
		mocks.bundledEntry.mockReturnValue(createBundledPhoton());
		const loadPhoton = await freshLoadPhoton();
		await loadPhoton();

		const [base] = mocks.createRequire.mock.calls[0] as [string | URL];
		const baseUrl = String(base instanceof URL ? base.href : base);
		expect(baseUrl).toMatch(/^file:\/\//);
		expect(baseUrl.endsWith("/src/utils/photon.ts")).toBe(true);
		// `fs` came through the mocked require but is the genuine Node module.
		expect(typeof nodeFs.readFileSync).toBe("function");
	});
});
