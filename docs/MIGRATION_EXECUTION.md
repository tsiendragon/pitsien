# MIGRATION_EXECUTION — 阶段 C 正式骨架迁移执行报告

- 执行时间：2026-11-29 20:06–20:15 (+08:00)
- 执行者：子代理（阶段 C，执行者角色）
- 正式仓：`/home/tsien/repos/pitsien`
- 迁移 worktree：`/home/tsien/repos/pitsien-monorepo-migration`
- 迁移分支：`dev/monorepo-migration`（从 `tsien@0103587a` 起，**未切换 `main`**）
- 演练输入：`/var/tmp/pitsien-monorepo-rehearsal/work` HEAD `2fd222ea2`
- 证据根目录：`/var/tmp/pitsien-stage-c-20261129-200520/`
- 结论：**通过**。检查全绿、工作树干净、已停在可回滚点；**未推送、未合入 main、未切换安装、未重启服务**。

## 0. 前置基线核对（执行前）

| 项 | 期望 | 实测 | 结果 |
| --- | --- | --- | --- |
| `main` | `5fd446ca` | `5fd446ca1843682e8da3fec4ceb71c42f56fbace` | 一致 |
| `tsien` | `0103587a` | `0103587a838834c010b2548c481635625274d2e9` | 一致 |
| `origin/main` / `upstream/main` | `b9aae359` | 均 `b9aae35961ad04dac4eba04fd64e66678efe9d12` | 未漂移 |
| `origin/tsien` / `origin/stable` | `0103587a` | 均 `0103587a…` | 未漂移 |
| remote | origin=pitsien、upstream=earendil-works/pi | 与基线记录一致 | 未漂移 |
| refs 总数 / tag 数 | 472 / 340 | 472 / 340 | 一致 |

证据：`00-preflight.txt`、`01-remote-origin.txt`。

本机在途工作**全部保留在原来源**，未纳入迁移：

- `pitsien`：`.husky/pre-commit` 的 23 行本机修改（硬编码 `/home/tsien/pi-stack/pi-tsien-extension/...`）——**未覆盖、未提交、未带入**；迁移 worktree 内该文件与 `tsien:.husky/pre-commit` 逐字节相同（md5 `1d51920d…`）。
- `pi-tsien-extension`：secret-guard 在途 9 文件（`src/{cli,config,rules}.ts` + 6 个 test/config 文件）——源 commit `b3e36f02b` 不含它们。
- `pi-dashboard`：`android/HANDOFF-group-delete.md` 未跟踪——未带入。

## 1. worktree 与分支

```text
git -C /home/tsien/repos/pitsien worktree add -b dev/monorepo-migration \
    /home/tsien/repos/pitsien-monorepo-migration tsien
```

`main` 全程仍在 `/home/tsien/repos/pitsien` checkout，未切换。

## 2. 迁移 commit 映射（10 个，全部 same-tree）

来源对象经 bundle 恢复到命名空间 refs（`refs/migration-src/*`、`refs/legacy/*`），**未重跑 subtree 制造差异**：两个 subtree 提交的树与演练逐字节相同。

| # | 本分支 commit | 演练 commit | 树一致 | 说明 |
| --- | --- | --- | --- | --- |
| 1 | `314c6fb4e` | `475cadaaa` | same-tree | subtree(add) `extensions/` ← `pi-tsien-extension@b3e36f02b` |
| 2 | `ea9569c8c` | `d57b04273` | same-tree | subtree(add) `apps/dashboard/` ← `pi-dashboard@dc6758dbb` |
| 3 | `bb4a2ac98` | `34f0af91c` | same-tree | `gradlew.bat` EOL 归一 |
| 4 | `dd132cd51` | `34e82f78a` | same-tree | workspaces/lock（`apps/dashboard` 移出根 workspace） |
| 5 | `100b81c24` | `ffdb232bc` | same-tree | 检查边界/组件检查/supervisor 路径 |
| 6 | `dabb21f20` | `750591590` | same-tree | 组件检查环境清理 + 删无用前端依赖 |
| 7 | `fc4b9ad49` | `0a098aced` | same-tree | `scripts/bootstrap.mjs` + 组件依赖清单 |
| 8 | `d5d30f458` | `e573c13e1` | same-tree | bootstrap 兼顾 dashboard SPA |
| 9 | `80ebff29a` | `5b1b17596` | same-tree | 文档：model-data 重钉不刷新 `dist/` |
| 10 | `1c34299ed` | `2fd222ea2` | same-tree | bootstrap 把 pinned model data 同步进已有 `dist/` |

应用方式：3–10 用 `format-patch` + `git apply` 逐条应用，每条 commit message 追加 `Rehearsal-commit: <sha>` 供双向追溯。`git diff HEAD 2fd222ea2` 为**空**（树完全一致）。机器可读表：`06-commit-map.txt`。

## 3. 文档

只加入本任务文档，内容与正式仓当前文件**逐字节相同**（sha256 校验）：

- `docs/UNIFIED_AGENT_TECH_DESIGN.md`（`45a711e7…`）
- `docs/MONOREPO_MIGRATION_PLAN.md`（`6bf21315…`）
- `docs/MIGRATION_BASELINE.md`（`054ca461…`）
- `docs/MIGRATION_EXECUTION.md`（本文件）

## 4. `official_pi`

`git branch official_pi b9aae3596…` —— **精确等于 `upstream/main`**（0 ahead / 0 behind），
从 `tsien` 侧独有的 31 个提交中进入 `official_pi` 的为 **0 个**，不含任何产品提交。

## 5. 遗留 Tag 映射（453 条，全部校验通过）

方案沿用演练：上游 `v<semver>` 原义直通（336），其余走 `legacy/<repo>/<original>`（117）。

| 来源 | 条数 | 其中 |
| --- | --- | --- |
| pitsien | 340 | `legacy/pitsien/{v0.5.3-pods,v0.85.1-tsien.1,v1.6.1-tsien.1,v1.7.0-tsien.1}`（annotated 对象原样保留） |
| pi-tsien-extension | 2 | `v0.1.0`（annotated）、`rollback/pre-update-20261129` |
| pi-dashboard | 111 | `android-v*` **110** 个 + `backup/pre-sync-20261020` |

校验脚本 `verify-tags.py` 结果：`rows=453 ok=453`，`missing_ref=0 / object_mismatch=0 / commit_mismatch=0 / peeled_missing=0`，`android=110`。证据 `05-tag-verify.txt`。

110 个 android tag 的对象原先不在正式仓（演练 `missing_objects_by_repo={'pi-dashboard': 110}`），已从 `pi-dashboard-all.bundle` 恢复（`sha256sum -c` 4/4 OK）后建 ref；其 commit 均非 `master` 祖先，属预期旁支，仍可 `cat-file` 访问。

### 5.1 需注意：fetch 自动跟随 tag 曾污染真实仓 `refs/tags`

`git fetch <bundle> '+refs/tags/*:refs/legacy/<repo>/*'` 仍会按默认 `tagOpt` **额外**写入顶层 `refs/tags`（本次泄漏 113 条：110 android + 2 个 + `v0.1.0` 覆盖）。worktree 与主仓共享 `refs/tags`，因此这曾短暂影响真实仓。已按来源清单逐一删除并复核：

- 删除后主仓 `git tag -l` = **340**（与基线一致），`refs/legacy/*` 保持 111/2/4；
- 全仓 ref 集合与执行前对比：`added 0 / removed 0`。

后续若需重复，务必用 `git fetch --no-tags`（本报告第 10 条 commit 的 rehearsal fetch 即用 `--no-tags`）。**不构成残留问题**。

## 6. 检查结果（正式迁移 worktree）

| 步骤 | 命令 | 退出码 | 备注 |
| --- | --- | --- | --- |
| bootstrap | `node scripts/bootstrap.mjs` | **0** | 54s；四个 install + `node-pty` 重建 + SPA 构建 + pinned catalog 水合（`2f6cbe02…`，sha256 与本地缓存一致） |
| 根检查 | `npm run check` | **0** | 100s；biome 2717 files；pinned/runtime/ts-imports/entry-graphs/install-lock/browser-smoke 全 0；两个 `tsc` 无 `error TS` |
| ├ extensions | `npm run check` | ok | typecheck + node:test + vitest |
| ├ dashboard | `npm run typecheck` | ok | backend + frontend |
| └ dashboard-backend-tests | `npm run test` | ok | 99 files / 999 pass / 1 skip |
| git status | — | — | **干净**（提交后 `--porcelain=v2 --untracked-files=all` 空） |

日志：`logs/bootstrap.log`、`logs/check.log`。

已知边界（沿用演练，非本阶段引入）：`apps/dashboard/frontend` 的 `npm run lint` 因缺 eslint flat config 退出 2，`check-components.mjs` 因此只调 `typecheck` + `test`，并在输出中显式声明 "not covered"；未跑根 `npm test` / `test.sh`。

## 7. pre-commit 钩子说明（未删除保护）

- `.git/hooks/pre-commit` 是 secret-guard 安装的钩子（含硬编码 `/home/tsien/pi-stack/pi-tsien-extension` 路径），worktree 共享该 hooks 目录。
- `git hook run pre-commit` 实测 **exit 0**（runner 与 CLI 均存在），因此**无需 `--no-verify`**，也**未删除/修改任何保护**。
- 迁移 worktree 的 `.husky/pre-commit` 保持仓库原版；本机那 23 行修改仍只在 `/home/tsien/repos/pitsien` 工作区，原样保留。

## 8. 回滚点

本阶段未推送、未合并、未切换安装。放弃方式（任选，均只影响本次新增物）：

```sh
git -C /home/tsien/repos/pitsien worktree remove --force /home/tsien/repos/pitsien-monorepo-migration
git -C /home/tsien/repos/pitsien branch -D dev/monorepo-migration official_pi
# 如需撤销 legacy refs：
git -C /home/tsien/repos/pitsien for-each-ref --format='%(refname)' refs/legacy | xargs -n1 git -C /home/tsien/repos/pitsien update-ref -d
git -C /home/tsien/repos/pitsien for-each-ref --format='%(refname)' refs/migration-src | xargs -n1 git -C /home/tsien/repos/pitsien update-ref -d
```

`main`、`tsien`、340 个 tag、工作区在途修改均未变动。

## 9. 未执行（留给主 agent 最终复核）

1. 合入 `main` 与推送 `origin`（含 `dev/monorepo-migration`、`official_pi`）——**按任务要求不在本子任务执行**。
2. `official_pi` 的远端创建与 upstream 跟踪配置。
3. 25 条 `refs/migration-src/*` 临时 ref 的清理（保留便于复核）。
4. 是否需要把演练的 `meta/tag-map.tsv`、`tag-map-summary.txt`、`build-tag-map.py` 一并入库作为可审计记录（本次按"只加三份任务文档"的范围未加入）。
5. 干净 checkout 复验（`git clone` 后跑 bootstrap + check）与 CLI/RPC/Dashboard 冒烟——本次复用 FINAL-CHECKS/RELOCATION-SMOKE 结论。

## 10. 复现命令

```bash
cd /home/tsien/repos/pitsien-monorepo-migration
git log --first-parent --oneline -11                       # 10 个迁移提交 + tsien
python3 /var/tmp/pitsien-stage-c-20261129-200520/verify-tags.py    # rows=453 ok=453
python3 /var/tmp/pitsien-stage-c-20261129-200520/build-map.py      # 全部 same-tree
git rev-parse official_pi upstream/main                     # 同一 SHA
git status --porcelain=v2 --untracked-files=all              # 空
npm run check; echo $?                                      # 0
```