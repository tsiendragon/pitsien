# CI Bootstrap

How a checkout becomes checkable, and why CI does it in this order.

`npm run bootstrap` (`scripts/bootstrap.mjs`) is the one command that turns a fresh clone into a
tree where `npm run check` and `npm run build` can succeed. CI runs it explicitly so the sequence is
reviewable rather than implied.

## Why a bootstrap step exists at all

Three things are missing from a clean checkout of this repository:

1. **Two installs the root `npm ci` does not reach.** `extensions/` and `apps/dashboard/` (plus
   `apps/dashboard/frontend/`) are independent projects with their own lockfile. They are not root
   workspace members, so the root install skips them and `npm run check` fails in
   `scripts/check-components.mjs`.
2. **`packages/ai/src/providers/data/` does not exist.** `.gitignore` excludes it; the 43 provider
   JSON files are generated, and every `src/providers/*.models.ts` shard imports its provider's file
   with `import values from "./data/<provider>.json" with { type: "json" }`. Without the data
   directory the root `tsc --noEmit` fails, and so does `pi-ai`'s own `check:model-data`.
3. **`node-pty` has no Linux prebuild.** Its `install` script is
   `node scripts/prebuild.js || node-gyp rebuild`; the published tarball ships `darwin-arm64`,
   `darwin-x64`, `win32-arm64` and `win32-x64` only. With `--ignore-scripts` the module cannot load
   on Linux until it is rebuilt. Nothing in `npm run check` imports the binding (the dashboard
   backend tests mock it), but starting the dashboard — including the health smoke in
   FINAL-CHECKS — does, so leaving it broken turns a passing check into a server that dies at
   import time.

## Why the pinned catalog, not live generation

`packages/ai` has two distinct generators and they are not interchangeable:

| Script | Source | Deterministic | Use |
| --- | --- | --- | --- |
| `hydrate-model-data` (`catalog/generate.ts --data-only`) | live models.dev / openrouter | no | manual re-generation of the shards |
| `hydrate-model-data:pinned` (`scripts/hydrate-model-catalog.ts`) | a published catalog revision | yes | bootstrap, CI, Nix |

The committed `*.models.ts` shards were generated from a specific catalog revision, which
`nix/model-catalog.json` pins. Regenerating from the live catalog on 2026-11-29 exited 0 but drifted
in 13 of 43 provider files — `baseten.json` dropped `zai-org/GLM-5.2-Fast`, which
`packages/ai/test/baseten-models.test.ts` asserts. Hydrating from the pinned revision produced data
byte-identical to the pre-existing directory.

The pin is verifiable, so `scripts/bootstrap.mjs` verifies it instead of trusting the download:

```
revision  sha256-2f6cbe020a6095e2cd6279b360702a5710daccd35a7d105e74f8bedacb503754
url       https://pi.dev/api/models/revisions/sha256-2f6cbe02…:?types=chat,image,classifier
bytes     1022197, 43 providers
```

The script rejects a download whose sha256 differs from the pin, and caches the verified bytes in
`.artifacts/bootstrap/model-catalog-<hex>.json` (`.artifacts/` is gitignored).

### The idempotence trap: `check:model-data` cannot detect drift

`check:model-data` validates the data directory against **its own manifest** (schema version,
structure hash, per-file hashes). Live-generated data satisfies that check while disagreeing with the
committed shards, so "is `check:model-data` green?" is not a valid skip condition — verified: after
a live `generate-models` the check exits 0 with 13 files drifted from the pin.

`scripts/bootstrap.mjs` therefore keys idempotence on content, not on the check:

- `.artifacts/bootstrap/model-data.json` records `{ revision, digest }`, where `digest` is the
  sha256 over the directory's `.json` files taken in sorted name order (mtime-independent);
- a run skips hydration only when that digest equals the current directory digest **and** the
  revision equals the current `nix/model-catalog.json` pin;
- otherwise it rehydrates and rewrites the marker. `check:model-data` still runs after hydration to
  prove the result is self-consistent, but it is not the skip test.

Install idempotence uses the same idea with lockfile bytes: `<project>/node_modules/.pi-bootstrap-lock`
holds the sha256 of that project's `package-lock.json`, written after `npm ci`. `npm ci` deletes
`node_modules`, so the marker always describes the install that exists.

## CI step order

Both `build-check` and every `test` matrix job follow the same order:

```
npm ci --ignore-scripts          # root install only
npm run bootstrap                # extensions + apps/dashboard + frontend, node-pty, pinned model data
npm run build                    # NOTE: runs pi-ai `generate-models` against the live catalog
npm run bootstrap:model-data     # re-pin: undoes the live regeneration
```

**The last step is mandatory.** `packages/ai`'s `build` is
`generate-models && build:offline`, and `generate-models` rewrites `src/providers/data` from the live
catalog. `build:offline` (`check:model-data && tsc && copy src/providers/data dist/providers`) then
copies that drifted data into `dist/providers/data`, which is what gets packed into the published
package. So without the re-pin, CI would ship a package whose model data disagrees with the
type-checked shards. Measured on 2026-11-29: full `npm run build` exit 0, after which
`src/providers/data` and `dist/providers/data` both differed from the pin in the same 13 files.

Re-pinning also restores the tree for the subsequent `npm run check`, whose `tsc --noEmit` is the
step that actually catches the drift (`packages/ai/test/baseten-models.test.ts(18,30): error TS2345`
with live data, 0 errors with pinned data).

### Offline and Nix parity

The Nix build (`nix/package.nix`) does the same thing with no npm-side script:

```
node packages/ai/scripts/hydrate-model-catalog.ts ${modelCatalog}   # fetchurl'd, sha256 = the pin
npm run build:offline                                                # no generate-models
```

`build:offline` is the live-generation-free build path, so Nix never drifts. CI uses `npm run build`
because it also wants the bundled artifacts, hence the explicit re-pin.

`PI_BOOTSTRAP_OFFLINE=1` makes `scripts/bootstrap.mjs` refuse to download and use the cached catalog
byte-for-byte (fails if there is no cache). `PI_BOOTSTRAP_MODEL_CATALOG=<path>` points it at a local
`models.all.json` snapshot instead of the network.

## Node version note

The generator entry points are TypeScript. A Node built with TypeScript support runs them directly;
this machine's `v22.22.1` reports `process.features.typescript === false`, so `node x.ts` fails with
`ERR_UNKNOWN_FILE_EXTENSION` and `--experimental-strip-types` fails with `ERR_NO_TYPESCRIPT`.
`scripts/bootstrap.mjs` handles that by borrowing the `tsx` loader from a component install
(`extensions` or `apps/dashboard`, both devDependents) through `NODE_OPTIONS`, which is why the
component install step must come before the model-data step. Consequence: `--skip-components`
requires either a root `tsx` or a Node with TypeScript support.

The same limitation applies to `npm run build:offline` and any other script that runs a `.ts` entry
point directly — those need the same `NODE_OPTIONS` preload. That is a pre-existing host constraint,
not something bootstrap introduces.

## Manual run

```bash
npm run bootstrap                 # full: installs, node-pty, pinned model data
npm run bootstrap -- --force      # ignore the lock/digest markers
npm run bootstrap:model-data      # model data only (what CI runs after `npm run build`)
node scripts/bootstrap.mjs --skip-model-data   # installs only
node scripts/bootstrap.mjs --help
```