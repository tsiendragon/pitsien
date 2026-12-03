# Development Rules

## Conversational Style

- Keep answers short and concise
- No emojis in commits, issues, PR comments, or code
- No fluff or cheerful filler text (e.g., "Thanks @user" not "Thanks so much @user!")
- Technical prose only, be direct
- Use concise, clear, simple language. Define unavoidable jargon before using it.
- Explain non-trivial designs and problems as: problem, concrete example or short trace, then solution. State why the solution is necessary and distinguish it from optional complexity.
- Prefer concrete behavior and small illustrations over abstract summaries, dense terminology, or unexplained lists of changes.
- When the user asks a question, answer it first before making edits or running implementation commands.
- When responding to user feedback or an analysis, explicitly say whether you agree or disagree before saying what you changed.

## Code Quality

- Read files in full before wide-ranging changes, before editing files you have not fully inspected, and when asked to investigate or audit. Do not rely on search snippets for broad changes.
- Before recommending a fix design, check how sibling implementations (other adapters, providers, commands) handle the same concern, and follow that pattern. If you deviate, say why.
- No `any` unless absolutely necessary.
- Never tell the members of a typed union apart with `in` (`"report" in entry`): make it a tagged union (a `kind` field) and switch on the tag. `in` is only for values of unknown type at a trust boundary (wire input, files, Node errors), for feature detection, and for stored or frozen wire formats that a version bump would have to change (say so in a comment).
- No runtime checks of values whose types TypeScript already guarantees (no `typeof`/`instanceof`/`Array.isArray`/shape guards on typed parameters, typed callback results or typed declarations). Validate only at decided trust boundaries (wire input, schema-checked arguments and params).
- Never compare values by serializing them (`JSON.stringify`, canonical JSON, a joined text key): it allocates on every comparison, also when nothing changed. Compare by identity where the value is shared, else field by field (a set of names: same size and each name in the other). Where a text key is unavoidable (a `Map` key), build it once and keep it.
- Inline single-line helpers that have only one call site.
- Check node_modules for external API types; don't guess.
- **No inline imports** (`await import()`, `import("pkg").Type`, dynamic type imports). Top-level imports only.
- In `packages/coding-agent`, resolve package assets through helpers in `src/config.ts`. Do not use `__dirname` directly; the helpers account for source checkouts, npm installations, and standalone binaries.
- Never remove or downgrade code to fix type errors from outdated deps; upgrade the dep instead.
- Use only erasable TypeScript syntax (Node strip-only mode) in code checked by the root config (`packages/*/src`, `packages/*/test`, `packages/coding-agent/examples`): no parameter properties, `enum`, `namespace`/`module`, `import =`, `export =`, or other constructs needing JS emit. Use explicit fields with constructor assignments.
- Always ask before removing functionality or code that appears intentional.
- Do not preserve backward compatibility unless the user asks for it.
- Never hardcode key checks (e.g. `matchesKey(keyData, "ctrl+x")`). Add defaults to `TUI_KEYBINDINGS` (`packages/tui`) or `APP_KEYBINDINGS` (`packages/coding-agent`) so they stay configurable.
- Never modify `packages/ai/src/models.generated.ts` directly; update the catalog definitions in `packages/ai/catalog/` instead (see its README), then regenerate. Including the resulting `models.generated.ts` diff is always OK, even if regeneration includes unrelated upstream model metadata changes. The generated model data in `packages/ai/src/providers/data/` is gitignored: never stage it, and don't look for it in git history.

## Chord v2 Code Style

Binding for Chord v2 (`packages/chord/src/`) and its tests, when writing and when reviewing. The model is pi-durable's source.

- Files: one concept per file, named after it; no one-helper files, no grab-bag files. First line: a comment saying what the file is for. Order: imports, exported types, then the public entry point first and its helpers below it in the order they are used; constants right above their first user. A blank line between top-level declarations. Split files by concept, never by size: one concept may take a long file (up to about 1,000 lines is fine); a second concept in a file is the reason to split.
- Functions: every export has a one-line doc comment saying what it does or guarantees. Inline comments explain a non-obvious why (cost, race, decided rule), never what the next line does. Short functions with one job (about 40 lines needs a reason; one `switch` over a tagged union is fine). No boolean flag parameters that switch behaviour: two functions or a tagged value. Never write the same lines twice. Context last: required args, then `context`/`ctx` (always required, as in Durable; optional only on error-reporting paths), then optional args.
- Types and checks: tagged unions for every state and result. Casts only where TypeScript cannot express a decided invariant, each with a short why. Every remaining runtime check names the trust boundary it serves (wire input, schema-checked params and arguments, declaration policy the types cannot express). Same-host values are plain data, immutable by convention: never copied, frozen or walked to enforce it; freeze only Chord-owned metadata when a decision says so. No defensive code against broken adapters, callers or our own modules.
- Cost and memory: no hot-path work a decision did not ask for (walks, copies, compilations, per-call allocations). The function doing counted work counts it through its context; call sites never count for others. Caches are `WeakMap`s keyed by their owner, each with a GC test; no module-level strong caches.
- Names and API: the design's vocabulary (`params`, `binding`, `principal key`), no invented synonyms; decided `ChordError` codes and reasons. Export only what a later layer or app needs. No dev or test modes, no unrequested options.
- Tests: one test file per source file, one `describe` per mechanism, the layer spec's test list case by case; cost guards through the in-memory telemetry adapter; GC tests for every cache and binding. Every slice also adds one or more runnable examples in `packages/chord/test/examples/NN-topic.ts`, one topic each, numbered across slices, written as references for Chord's users (Durable's `test/examples/` format: header with what it shows and how to run it, commented steps, printed results).
- Slices: Chord v2 is built in vertical slices (`packages/chord/docs/slices.md`). Implementers and reviewers read the slice spec, the feature map in `slices.md` and the whole of `packages/chord/docs/design.md` in full, and check the work against all three; slice specs cite design sections for orientation, not as a reading limit.
- Deferred work: anything left to a later slice goes into the section "Carry-over" of `packages/chord/docs/slices.md` under that slice, in the same change; a slice's spec and build include every entry of its section.
- Before reporting: re-read every changed file top to bottom as a stranger would; each file must be understandable without jumping around. Then `npm run check` and the layer's tests.

## Reviews

- When reviewers (subagents or other sessions) report while others are still reviewing, do not summarize or relay their findings piecemeal. Wait until every report is in, then give one report that covers all of them.

## Commands

- After code changes (not docs): `npm run check` (full output, no tail). Fix all errors, warnings, and infos before committing. Does not run tests.
- `apps/p2` is outside the root check and the root tests. After p2 changes also run `cd apps/p2 && npm run check`; p2's suite is `cd apps/p2 && npm test` (TUI tests need Node 26, browser tests need `CHROMIUM_BIN`).
- Run `npm run build` whenever something needs built output (`dist/`): tests or benchmarks that import built packages, Durable's workerd suite. The full suites of Chord and Durable need it: Chord's tests that start Node processes or bundle with esbuild load workspace packages from `dist/` (the rest run from source by its vitest config), and Durable imports pi-ai's `utils/*`, which have no source export. Never use it to type check or lint: that is `npm run check`, the preferred check.
- Never run `npm test` unless requested by the user.
- Never run the full vitest suite directly: it includes e2e tests that activate when endpoint/auth env vars are present. For all non-e2e tests, run `./test.sh` from the repo root. It runs `packages/*` only. Otherwise run specific tests from the package root:
  - Vitest: `node "$(git rev-parse --show-toplevel)/node_modules/vitest/dist/cli.js" --run test/specific.test.ts`
  - `packages/tui` (`node:test`): `node --test test/specific.test.ts`
- If you create or modify a test file, run it and iterate on test or implementation until it passes.
- For `packages/coding-agent/test/suite/`, use `test/suite/harness.ts` + the faux provider. No real provider APIs, keys, or paid tokens.
- When regressions tests for fixing a github issue, add a comment with the github issue number next to the test.
- For ad-hoc scripts, `write` them to a temp file (e.g. `/tmp`), run, edit if needed, remove when done. Don't embed multi-line scripts in `bash` commands.
- Never commit unless the user asks.

## Dependency and Install Security

- Treat npm dep and lockfile changes as reviewed code. Direct registry deps, including internal workspace deps, stay pinned to exact versions.
- When updating `undici`, you MUST read its changelog/release notes for the target version and evaluate whether any changes may affect functionality before applying the update.
- Hydrate/update locally with `npm install --ignore-scripts`; clean/CI-style with `npm ci --ignore-scripts`. Don't run lifecycle scripts unless the user asks.
- If dep metadata changes, refresh `package-lock.json` with `npm install --package-lock-only --ignore-scripts`.
- If `packages/coding-agent/install-lock/` needs regen, run `node scripts/generate-coding-agent-install-lock.mjs` (verify with `--check` or `npm run check`). New deps with lifecycle scripts require review and an explicit allowlist entry in that script; never add one silently.
- Pre-commit blocks lockfile commits unless `PI_ALLOW_LOCKFILE_CHANGE=1`. Don't bypass unless the user wants the lockfile change committed.

## Git

Multiple pi sessions may be running in this cwd at the same time, each modifying different files. Git operations that touch unstaged, staged, or untracked files outside your own changes will stomp on other sessions' work. Follow these rules:

Committing:

- Only commit files YOU changed in THIS session.
- Stage explicit paths (`git add <path1> <path2>`); never `git add -A` / `git add .`.
- Before committing, run `git status` and verify you are only staging your files.
- `packages/ai/src/models.generated.ts` may always be included alongside your files.
- Message format: `{feat,fix,docs}[(ai,tui,agent,coding-agent)]: <commit message> (optionally multiple lines)`. Message is informative and concise.

Never run (destroys other agents' work or bypasses checks):

- `git reset --hard`, `git checkout .`, `git clean -fd`, `git stash`, `git add -A`, `git add .`, `git commit --no-verify`.

If rebase conflicts occur:

- Resolve conflicts only in files you modified.
- If a conflict is in a file you did not modify, abort and ask the user.
- Never force push.

## Issues and PRs

See `CONTRIBUTING.md` for the contributor gate (auto-close workflows, `lgtm`/`lgtmi`, quality bar).

When reviewing PRs:

- Do not run `gh pr checkout`, `git switch`, or otherwise move the worktree to the PR branch unless the user explicitly asks.
- Use `gh pr view`, `gh pr diff`, `gh api`, and local `git show`/`git diff` against fetched refs to inspect PR metadata, commits, and patches without changing branches.
- If you need PR file contents, fetch/read them into temporary files or use `git show <ref>:<path>` without switching branches.

When creating issues:

- Add `pkg:*` labels for affected packages (`pkg:agent`, `pkg:ai`, `pkg:coding-agent`, `pkg:tui`); use all that apply.

When posting issue/PR comments:

- Write the comment to a temp file and post with `gh issue/pr comment --body-file` (never multi-line markdown via `--body`).
- Keep comments concise, technical, in the user's tone.
- End every AI-posted comment with the AI-generated disclaimer line specified by the originating prompt (e.g. `This comment is AI-generated by `/wr``).

When closing issues via commit:

- Include `fixes #<number>` or `closes #<number>` in the message so merging auto-closes the issue. For multiple issues, repeat the keyword per issue (`closes #1, closes #2`); a shared keyword (`closes #1, #2`) only closes the first.

## Writing p2 plugin code

Before writing or reviewing plugin code in `apps/p2` (server and worker facets, contracts, stores), read [apps/p2/docs/plugin-practices.md](apps/p2/docs/plugin-practices.md) in full and follow it.

## Working on p3 (Pi Roam) packages

Work on a p3 (Pi Roam) package in `apps/p3` starts by reading [apps/p3/docs/README.md](apps/p3/docs/README.md), then the guides it lists, in its order, in full. Follow them.

## Building p2's web UI

For building or changing p2's web UI (`apps/p2`), load and follow [.pi/skills/p2-ui.md](.pi/skills/p2-ui.md).

## Testing pi Interactive Mode with tmux

For testing pi's interactive mode, load and follow [.pi/skills/interactive-testing.md](.pi/skills/interactive-testing.md).

## Changelog

Location: `packages/*/CHANGELOG.md` (one per package).

Sections under `## [Unreleased]`: `### Breaking Changes` (API changes requiring migration), `### Added`, `### Changed`, `### Fixed`, `### Removed`.

Rules:

- All new entries go under `## [Unreleased]`. Read the full section first and append to existing subsections; never duplicate them.
- Released version sections (e.g. `## [0.12.2]`) are immutable; never modify them.
- Do not create changelog entries when the work targets a branch other than `main`

Attribution:

- Internal (from issues): `Fixed foo bar ([#123](https://github.com/earendil-works/pi/issues/123))`
- External contributions: `Added feature X ([#456](https://github.com/earendil-works/pi/pull/456) by [@username](https://github.com/username))`

## Releasing

For release preparation, publishing, verification, or recovery, load and follow [.pi/skills/release.md](.pi/skills/release.md).

## Distribution in this fork

This fork ships two different things in two different ways. Do not mix them up.

**Backend, runtime and extensions are built from the repo checkout.** There is no published
artifact and no npm registry step. A machine installs by building the checkout and then
installing that build with `scripts/release/install.mjs` (manifest -> versioned directory
under `<prefix>/releases/<version>`, atomic `current` switch, `stack.json` state).

Consequences that follow from this:

- Nothing in a release path may require reaching a registry. The workspace packages are
  never published, so a command that resolves them via npm (`npm install
  --package-lock-only` after a version bump, for example) fails with `ETARGET`. Sync the
  lockfile from the checkout instead; `scripts/sync-versions.js` does that for the root
  lockfile and for `packages/coding-agent/install-lock/`.
- Never edit a file inside an installed `<prefix>/releases/<version>/` directory to ship a
  change. It breaks the directory's agreement with its `install.json` and the manifest, and
  it leaves no rollback point. Cut a new version instead. If an in-place replacement was
  ever unavoidable, record it in a document next to the code with the hashes, the reason
  and the rollback command (see `apps/dashboard/docs/release-1.8.0-hot-replacement.md`).
- The installed tree is what runs. Restarting a service does not change its behaviour when
  the running file is unchanged; rebuilding and reinstalling does.

**The Android app is the only artifact distributed through GitHub Releases.** It is built
from `apps/dashboard/android`, tagged `android-v<versionName>-build<versionCode>`, and
attached as an asset together with `build-info.json` and `SHA256SUMS`; mark it prerelease
while it still uses the debug keystore. Everything else stays out of GitHub Releases.

### Cutting a backend release

```bash
npm run version:patch                              # or version:minor / version:major
node scripts/release/manifest.mjs --version <x.y.z>
npm run build                                       # install.mjs only checks the output, it does not build
PITSEN_PTY_NODEDIR=<headers> npm run release:build-dashboard
node scripts/release/install.mjs --no-switch        # install and verify, current unchanged
node scripts/release/install.mjs --force            # atomic switch to the new version
systemctl restart pi-dashboard.service              # or the app's restart button
```

**If `apps/dashboard/frontend/src/**` changed, run `npm run bootstrap -- --force` before
installing.** Neither `npm run build` nor `release:build-dashboard` touches the SPA; the SPA is
built by `ensureDashboardFrontend`, which skips whenever `frontend/dist/index.html` already
exists. Without `--force` the install picks up the previous frontend build while `server.mjs`
looks current, so the backend serves a new API with a stale UI. Verify with
`grep -c '<a-new-string>' apps/dashboard/frontend/dist/assets/index-*.js` before installing,
not after — a wrong install is not visible until someone loads the page.

The four failures that actually happen:

1. **`sh: tsx: not found` from `packages/ai`.** Its build starts with `generate-models`, which
   runs `tsx`; a checkout whose `node_modules` is incomplete fails there before anything is
   built. Fix with `npm install --offline --ignore-scripts` (the package is in the local npm
   cache; this needs no registry access).
2. **`install.mjs` refuses with "lockfileSha256 ... does not match".** Any step that rewrites
   `package-lock.json` after the manifest was generated invalidates it — including the install
   in point 1. Regenerate the manifest with `--force` and install again. Generate the manifest
   *after* the dependency state is final, not before.
3. **`release:build-dashboard` warns that node-pty is "prebuilt" and may SIGSEGV.** It needs
   `PITSEN_PTY_NODEDIR` pointing at a directory shaped like `<dir>/include/node/node_version.h`
   whose version matches the running Node exactly, and it rebuilds with the repo's own
   node-gyp. On a distro Node the headers under `/usr/include/node` are that source; assemble
   the shape with `mkdir -p $H/include/node && cp /usr/include/node/* $H/include/node/`. The
   rebuilt binary can be byte-identical to a previous build — that is reproducible output, not
   a skipped step; the script reports `ptyMode: rebuilt` either way.
4. **`--force` is required to switch to an already-installed version.** Installing while
   `current` points elsewhere leaves the directory in place; the plain invocation refuses
   rather than silently reinstalling.

`--prune` keeps `current` plus `--keep` versions (minimum 2) and deletes the rest, but note
that `--rollback` then depends on `stack.json`'s `previous` still existing on disk. Deleting
that directory yourself leaves nothing to roll back to; archive anything worth keeping first.

## Local Install on the tsien machine

The tsien workstation keeps repositories on an NFS NAS (`<nas-mount>`, aliyun NAS
over NFSv3). NFS attribute/page-cache expiry makes cold reads slow, which used to add
8-15s to pi startup. This was **not** caused by extensions: a full run with `-ne`
(no extensions) still hit 10s on a cold cache.

Measured 2026-09-14 (TUI first frame, same cwd, 120s idle before the cold run):

| Setup | Cold | Warm |
| --- | --- | --- |
| pi on NFS + extensions on NFS | 8.8-14.6s | 3.0-3.1s |
| pi on local disk + extensions on NFS | 1.16-2.48s | 1.14-1.43s |
| pi + extensions on local disk | 1.10s | 0.98-1.10s |

Current setup (pi 0.85.1 installed on the local overlay disk):

```text
~/.local/bin/pi                      -> exec $HOME/local-pi/bin/pi "$@"
$HOME/local-pi                       -> local npm prefix install
~/.local/bin/pi.bak-20260914-184016  -> previous NFS launcher (rollback point)
```

Local pi artifacts (each directory has its own README.md):

```text
~/pi-lical-dist/        offline install source: 10 x 0.85.1 tgz (snapshot of release tarballs/)
~/pi-local-release/     `npm run release:local --out ...` output: tarballs/ + node/
                        rebuilt with --force -> never store important files here
```

The interactive `pi` alias (`pi-clean`) calls `~/.local/bin/pi`, so that wrapper is the
effective launcher. Already-running sessions keep their in-memory code; only newly
started processes pick up the local install. Extensions still live on NFS (about
0.4-1.5s of startup); localizing them is tracked in `~/PLAN-repo-localization.md`.

The conda install (`.../conda/envs/nodejs/bin/pi`) and `pi-local-release` still point at
NFS and stay slow; prefer the `~/.local/bin/pi` wrapper.

Update the local install after a release:

```bash
npm install -g --prefix "$HOME/local-pi" @earendil-works/pi-coding-agent@latest
npm install -g --prefix "$HOME/local-pi" ~/pi-lical-dist/*.tgz   # offline tarballs
```

Startup diagnostics:

```bash
PI_TIMING=1 pi --no-session              # per-stage timings on stderr
PI_TIMING=1 PI_STARTUP_BENCHMARK=1 pi    # init TUI, print timings, exit
```

## User Override

If the user's instructions conflict with any rule in this document, ask for explicit confirmation before overriding. Only then execute their instructions.
