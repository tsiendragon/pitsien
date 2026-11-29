# D2 config-sync: partial progress and handoff

Status: **service complete, wiring pending**. The lock, fingerprint, declaration and
service modules plus their tests are written and green. The CLI rewrite (step 2) and the
Dashboard wiring (step 3) are still open. The real `~/.pi` configuration was never touched.

Implemented in this change:

- `lock.mjs` — `config-sync.lock` via `open(..., "wx")`, pid+host+heartbeat record, takeover
  only when the heartbeat is stale *and* the pid is gone (heartbeat age alone across hosts),
  bounded wait that reports `locked` with the holder, stale takeover by `rename`-and-compare.
- `fingerprint.mjs` — sha256 over the file bytes of `settings.json` and `extensions.config.json`;
  `null` for a missing file; field-by-field comparison.
- `declaration.mjs` — validation with `invalid-declaration`/`invalid-settings` codes, and the
  plan: undeclared entries are reported as `unmanaged` and **kept** unless `pruneUnmanaged`.
- `service.mjs` — `syncConfig`, `mutateSettings`, `installPackage`, `restoreBackup`,
  `readConfigState`, `planConfigSync`. Every write: lock → fingerprint → conflict check →
  backup (`backups/settings-<ts>.json` + `extension-sync-backups/<ts>/`) → temp file + fsync →
  pre-rename fingerprint re-check → rename → sweep stale temp files.
- `index.mjs` — the single import surface for the future CLI and Dashboard routes.
- `test/config-sync.test.mjs` — 14 tests: concurrent cross-process writers, stale-lock takeover
  and bounded wait, interrupted writer (stale lock + abandoned temp file), malformed JSON in
  either file, out-of-lock modification aborting the write, undeclared entries kept vs pruned,
  quarantine, conflict on a stale `expectedFingerprint`, backup restore, temp-file sweep.

## Worktree

A git worktree of this repository on branch `feature/config-sync`, created from `main`
(`4e0c9c8b5`). `npm run bootstrap` installs it: the root, `extensions/`,
`apps/dashboard/` and its frontend, plus the pinned model data.

## What exists

- `extensions/scripts/config-sync/errors.mjs` — `ConfigSyncError` with stable codes
  (`conflict`, `locked`, `invalid-settings`, `invalid-declaration`, `invalid-request`,
  `io`, `operation-failed`, `backup-not-found`) and `describeError()` for JSON output.

## Decisions established by reading the code (keep these)

1. **Placement.** Plain ESM modules with JSDoc types under
   `extensions/scripts/config-sync/`, re-exported from
   `extensions/scripts/pi-extension-sync.mjs`. Reasons:
   - `apps/dashboard` is type-checked by its own `tsc -p backend/tsconfig.json`, whose
     `rootDir` is the dashboard root. A TypeScript copy in `extensions/` fails with
     `TS6059` (verified in `/tmp/tsexp`). A `.mjs` implementation with a hand-written
     `.d.mts` next to it type-checks cleanly from the dashboard (verified).
   - `extensions/` and `apps/dashboard/` are own-lockfile components
     (`scripts/check-scope.mjs`), so nothing may be added to the root workspaces without
     also touching `package-lock.json` (root lock is stale here; `npm ci` refuses).
   - Node 22.22.1 on this machine has no built-in TS stripping
     (`--experimental-strip-types` → `ERR_NO_TYPESCRIPT`), so the CLI must keep loading a
     `.mjs` module.
2. **One service, two entry points.** Service owns: lock → read → validate → backup →
   atomic write, plus content fingerprint (`sha256` of the bytes) of both
   `settings.json` and `extensions.config.json` captured under the lock; a caller that
   passed an `expectedFingerprint` and sees a different one gets `conflict` and no write.
3. **Lock.** `<agent dir>/config-sync.lock` created with `open(..., "wx")`, contents
   `{pid, host, startedAt, operation}`, `mtime` heartbeat while the operation runs,
   stale takeover only when the pid is dead **and** the heartbeat is older than the stale
   timeout; `flock` is available on Linux but the pid+heartbeat file also covers NFS and
   non-`flock` platforms.
4. **Declared file is the source of truth, `settings.json` keeps the rest.** The plan
   builder in `pi-extension-sync.mjs` already preserves non-managed keys and `+/-/!`
   override entries; the new piece is that entries present in `settings.json` but absent
   from `extensions.config.json` must **not** be silently dropped in strict sync — they
   are reported (`unmanaged`), kept, and only removed with an explicit
   `pruneUnmanaged: true` request from the CLI flag, never from the Dashboard default.
5. **Install/uninstall go through the same lock.** `runPackageOperation`
   (`backend/ext-packages.ts`) delegates to `pi install|remove|update`. It must be called
   *inside* the service's lock, with the fingerprints captured before the child runs and
   re-checked after; the service must not claim the two files are committed by a single
   rename — it reports per-file results and keeps the backup when the child fails.
6. **Backups.** Reuse `<agent dir>/backups/settings-<ts>.json` (the shape
   `SettingsStore.snapshot()` and the `/api/pi/ext/rollback` route already validate:
   path must be inside `backups` and match `settings-.*\.json`), plus the sync-service's
   own `extension-sync-backups/<ts>/` directory for the config file.

## Remaining work (in order)

1. ~~`lock.mjs`, `fingerprint.mjs`, `declaration.mjs`, `service.mjs`, `index.mjs`~~ (done).
2. Rewrite `extensions/scripts/pi-extension-sync.mjs` `main()` to call the service (keep
   `buildSyncPlan`/`formatSyncPlan` exports so `extensions/test/pi-extension-sync.test.mjs`
   keeps passing), add `--json` and `--prune-unmanaged`.
3. Dashboard: `SettingsStore` gains an `expectedFingerprint` option, `routes/pi-ext-write.ts`,
   `routes/pi-ext-packages.ts` and `routes/system.ts` (`PUT /api/pi/settings`) call the
   service; `ext-packages.ts` runs the `pi` child inside the lock.
4. Tests: concurrent writers (two processes), interrupted writer (lock left behind,
   temp file left behind), invalid JSON in either file, out-of-lock modification
   (conflict, no write), backup restore, strict sync keeping Dashboard-added entries.
5. `npm run bootstrap` then `npm run check` at the root: green at the time of this change
   (verified, including the extensions and dashboard component checks).
6. Commit only the touched paths, do not push.

## Environment notes for the next run

- `npm run bootstrap` is what the root worktree needs (`.artifacts` model data included);
  plain `npm ci` at the root is still refused for the stale lock.
- Dashboard backend tests: `npx vitest run --config vitest.backend.config.js <files>`
  (2 files / 11 tests verified green before any change).
- Extension tests: `node --test test/pi-extension-sync.test.mjs` (6 pass, no deps needed).
- Never point `--agent-dir`/`PI_CODING_AGENT_DIR` at `~/.pi/agent` while testing.