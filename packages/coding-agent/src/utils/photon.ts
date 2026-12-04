/**
 * Photon image processing wrapper.
 *
 * Node release bundles load the pinned CommonJS entry and WASM copied into dist/photon.
 * Source, regular npm installs, and Bun binaries load the installed package; the read hook
 * handles Bun's baked-in WASM path without affecting other filesystem reads.
 */
import type { PathOrFileDescriptor } from "fs";
import { createRequire } from "module";
import * as path from "path";
import { fileURLToPath } from "url";
import { getBundledPhotonModulePath, isBundledNode } from "../config.ts";

const require = createRequire(import.meta.url);
const fs = require("fs") as typeof import("fs");

export type { PhotonImage as PhotonImageType } from "@silvia-odwyer/photon-node";

type Photon = typeof import("@silvia-odwyer/photon-node");
type ReadFileSync = typeof fs.readFileSync;

const WASM_FILENAME = "photon_rs_bg.wasm";

let photonModule: Photon | null = null;
let loadPromise: Promise<Photon> | null = null;

function pathOrNull(file: PathOrFileDescriptor): string | null {
	if (typeof file === "string") {
		return file;
	}
	if (file instanceof URL) {
		return fileURLToPath(file);
	}
	return null;
}

function getFallbackWasmPaths(): string[] {
	const execDir = path.dirname(process.execPath);
	return [
		path.join(execDir, WASM_FILENAME),
		path.join(execDir, "photon", WASM_FILENAME),
		path.join(process.cwd(), WASM_FILENAME),
	];
}

function patchPhotonWasmRead(): () => void {
	const originalReadFileSync: ReadFileSync = fs.readFileSync.bind(fs);
	const fallbackPaths = getFallbackWasmPaths();
	const mutableFs = fs as { readFileSync: ReadFileSync };

	const patchedReadFileSync: ReadFileSync = ((...args: Parameters<ReadFileSync>) => {
		const [file, options] = args;
		const resolvedPath = pathOrNull(file);

		if (resolvedPath?.endsWith(WASM_FILENAME)) {
			try {
				return originalReadFileSync(...args);
			} catch (error) {
				const err = error as NodeJS.ErrnoException;
				if (err?.code && err.code !== "ENOENT") {
					throw error;
				}

				for (const fallbackPath of fallbackPaths) {
					if (!fs.existsSync(fallbackPath)) {
						continue;
					}
					if (options === undefined) {
						return originalReadFileSync(fallbackPath);
					}
					return originalReadFileSync(fallbackPath, options);
				}

				throw error;
			}
		}

		return originalReadFileSync(...args);
	}) as ReadFileSync;

	try {
		mutableFs.readFileSync = patchedReadFileSync;
	} catch {
		Object.defineProperty(fs, "readFileSync", {
			value: patchedReadFileSync,
			writable: true,
			configurable: true,
		});
	}

	return () => {
		try {
			mutableFs.readFileSync = originalReadFileSync;
		} catch {
			Object.defineProperty(fs, "readFileSync", {
				value: originalReadFileSync,
				writable: true,
				configurable: true,
			});
		}
	};
}

function importPhoton(): Promise<Photon> {
	return import("@silvia-odwyer/photon-node");
}

/** Load Photon once, or reject with the module/WASM loading failure. */
export async function loadPhoton(): Promise<Photon> {
	if (photonModule) return photonModule;
	const pendingLoad =
		loadPromise ??
		(async () => {
			if (isBundledNode) return require(getBundledPhotonModulePath()) as Photon;
			const restoreReadFileSync = patchPhotonWasmRead();
			try {
				return await importPhoton();
			} finally {
				restoreReadFileSync();
			}
		})();
	loadPromise = pendingLoad;

	try {
		photonModule = await pendingLoad;
		return photonModule;
	} catch (error) {
		if (loadPromise === pendingLoad) loadPromise = null;
		throw new Error("Could not load the Photon image processor", { cause: error });
	}
}
