#!/usr/bin/env node
/** Copy the pinned Photon entry and WASM so the Node release needs no installed package. */
import { createRequire } from "node:module";
import { copyFileSync, mkdirSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const require = createRequire(import.meta.url);
const packageDir = dirname(require.resolve("@silvia-odwyer/photon-node/package.json"));
const destination = process.argv[2]
	? resolve(process.argv[2])
	: join(dirname(fileURLToPath(import.meta.url)), "..", "dist", "photon");
mkdirSync(destination, { recursive: true });
for (const filename of ["photon_rs.js", "photon_rs_bg.wasm"]) {
	copyFileSync(join(packageDir, filename), join(destination, filename));
}
writeFileSync(join(destination, "package.json"), '{"type":"commonjs"}\n');
