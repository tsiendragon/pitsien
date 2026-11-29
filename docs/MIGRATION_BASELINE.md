# MIGRATION_BASELINE — 阶段 A 基线清单

- 执行包：A1（只读调查，产物 `/home/tsien/.pi/agent/tool-output/01a22635-0568-7488-a014-b99c3a910c05/11d54900f9a6a04f.log`）+ **A2（备份与恢复演练）** + **A3（阶段 A 收尾，2026-11-29 16:28–16:36）** + **A4（补齐复核阻断 1/2，2026-11-29 16:42–16:56）** + **A4 收尾（旧安装回滚演练修复后重跑，2026-11-29 17:06–17:09）**
- 权威计划：`docs/MONOREPO_MIGRATION_PLAN.md`
- 执行时间：A2 2026-11-29 16:02–16:08；A3 2026-11-29 16:28–16:36 (+08:00)
- 环境：Linux 7.0.0-14-generic x86_64；git 2.53.0；node v22.22.1；npm 9.2.0；**git-lfs 未安装**
- 备份根目录：`/home/tsien/backups/pitsien-monorepo-20261129/`（三仓 `.git` 之外）
- 结论（A4 后）：**阶段 A 通过，可交独立复核**。原三项阻断已全部关闭（见 §0 与 §8.0）；备份与恢复演练全部通过，三仓工作区回放一致。A4 关闭了独立复核提出的两个证据缺口：增量 bundle（§0.8）与旧安装隔离回滚演练（§0.9，**最终 `DRILL_ALL_OK`**）。
  A4 回滚证据的范围界定（不虚称通过）：**三仓源码备份、快照 refs、显式文件级旧安装恢复均通过**；旧 `stack-update.sh` 自动回滚缺陷**转入阶段 E 跟踪**；服务级与真实前端/网络未验证，属范围边界。
- **迁移输入 = `tsien@0103587a838834c010b2548c481635625274d2e9`**（不是 `main`）。

> A1 报告的备注：A1 是在 `bash` 工具不可用的会话里靠读 `.git` 裸文件推断的，明确标注"no command was executed"。本文件所有数值均由真实命令重新取得，并纠正了 A1 的若干推断（见 §9）。
> **阅读须知**：§1–§7、§9 记录的是 **A2 时点的历史事实**（`main@5fd446ca` 基线、工作区归档 10 个文件、3 个 withheld）。A3 收尾后的当前状态、用户决定与最新校验和见 **§0**；两处数字差异（10→13、withheld→released）不是矛盾，而是 A3 的增量。

---

## 0. 阶段 A 收尾（A3，2026-11-29 16:28–16:36）

本节是**当前状态**；下面 §1–§7 保留 A2 时点的历史事实，不做改写。

### 0.1 用户决定

| 问题 | 用户决定 |
| --- | --- |
| Monorepo 定制来源 | **`pitsien` 的 `tsien` 分支 `0103587a838834c010b2548c481635625274d2e9`**（不是 `main@5fd446ca`，也不是 `origin/main`） |
| 3 个 withheld 测试文件 | **确认为伪造测试夹具，放行纳入仓外工作区备份**：`packages/pi-tsien-secret-guard/test/{config-guard,rules-accuracy,rules-integrity}.test.ts` |

因此原阻断 1、2 由用户关闭，阻断 3 由 A3 以本地 ref 关闭（§0.3）。

### 0.2 原 `main` 基线的地位（仅保留为历史事实）

`main@5fd446ca` 是 A2 采集时的 checkout HEAD，**不含任何定制**（§3：落后 `origin/main` 2507、落后 `tsien` 2509，且 `origin/main == upstream/main`）。它作为"备份时点的工作区状态"仍是有效记录，但**不再作为迁移起点**。迁移输入改为 `tsien@0103587a`（相对 `origin/main` 31 ahead / 29 behind；与 `origin/tsien`、`origin/stable` 同点）。

### 0.3 `local-pi-snapshot` ref（关闭阻断 3）

执行前先确认该提交不被任何普通 ref 包含：

```text
$ git -C /home/tsien/repos/pitsien for-each-ref --contains 3e5f0c5d --format='%(refname)'
(空)
$ git -C /home/tsien/repos/pitsien rev-parse --verify refs/heads/local-pi-snapshot
fatal: Needed a single revision      (exit 128，分支尚不存在)

$ git -C /home/tsien/repos/pitsien branch local-pi-snapshot 3e5f0c5d7
(exit 0)
```

| 项 | 值 |
| --- | --- |
| `git rev-parse local-pi-snapshot` | **`3e5f0c5d749e07083b5c96efd9241c707cdffa36`** |
| `git rev-parse 3e5f0c5d^{commit}` | `3e5f0c5d749e07083b5c96efd9241c707cdffa36`（**精确相等**） |
| 创建前包含该提交的 ref | 无（空输出） |
| 创建后 | 仅 `refs/heads/local-pi-snapshot`（pitsien refs 471 → 472） |
| 当前 HEAD / 分支 | `5fd446ca` / `main`（**未切换分支**） |
| 提交 / 推送 | **未提交、未推送**（仅本地 ref；`main`、工作区、bundle 均未改动） |

### 0.4 工作区归档：10 → 13 个文件

新增归档的 3 个文件（**不回显任何 token 内容**，只记 size/sha256/mode；mode 与 mtime 按原文件保留）：

| 归档路径（相对备份根） | size | mode | sha256 |
| --- | --- | --- | --- |
| `workspace/pi-tsien-extension/packages/pi-tsien-secret-guard/test/config-guard.test.ts` | 4540 | `0o664` | `55eb12052c5bfbbfc0cf16ebb339a5d02ba49e2de6b8a4b12847f45d8c4c4526` |
| `workspace/pi-tsien-extension/packages/pi-tsien-secret-guard/test/rules-accuracy.test.ts` | 2365 | `0o664` | `49dd99c585a8301bb620230daa57a1f0c0b9c9443229ff4038ddc5df56512c74` |
| `workspace/pi-tsien-extension/packages/pi-tsien-secret-guard/test/rules-integrity.test.ts` | 1587 | `0o664` | `e54ae1e01ce18d9a57e10cc9a5ace528bad354df9a6194413b70792ceece8d7c` |

- 三个 sha256 与 A2 记录在 `manifests/excluded-fingerprints.json` 的指纹**逐一相同** → 归档的是同一份内容，内容未被修改。
- `manifests/workspace-manifest.json`：带 sha256 的 `files` 记录 10 → **13**；`withheld` 3 条保留，各加 `released: true` / `released_to` / `released_sha256`；新增 `released_archived` 摘要块（`decided`/`by`/`files`/`count: 3`）。
- `manifests/SHA256SUMS-workspace.txt`：重新生成，**13 行**（按路径排序）。
- 归档文件内仍含伪 secret 字符串（用户已知并放行），故其 `secret_scan` 标记为 `fixture-user-released`；扫描过程从不输出内容。
- 新增脚本：`manifests/archive_released.py`（可复跑，`--dry-run` 支持预演）、`manifests/verify_workspace.py`（逐文件 size+sha256+mode 校验）。

### 0.5 最新校验和

```text
# A3 生成的清单与校验和
13b147ab5d780eed9073bcfa3d43183baa8a6ac56efa79f7351cbb1f5bbd5f21  manifests/workspace-manifest.json
e1ccedb5a8016f84a24a94f0e42a9f1150fb736808ec9f683998ba2956e6d91f  manifests/SHA256SUMS-workspace.txt

# bundle 校验（A2 生成，未变）
$ sha256sum -c manifests/SHA256SUMS-bundles.txt
bundles/pi-dashboard-all.bundle: OK
bundles/pitsien-all.bundle: OK
bundles/pi-tsien-extension-all.bundle: OK          (3/3，exit 0)
```

`manifests/verify_workspace.py`（13 条记录同时校验 size + sha256 + mode，并与 `SHA256SUMS-workspace.txt` 双向对照：manifest 无缺项、物理文件无孤儿）输出：

```text
manifest_records=13 on_disk=13 sums_lines=13
released_archived=3
ALL_OK                                              (exit 0)
```

### 0.6 三仓工作区回放（A3 重跑，含新增归档文件）

命令：`sh manifests/workspace_roundtrip.sh`（**exit 0**），完整日志 `reports/workspace-roundtrip.log`。

| 仓库 | restore refs | restored HEAD | overlay 文件 | `diff -r` 源 vs 恢复+覆盖 |
| --- | --- | --- | --- | --- |
| pitsien | 471 | `5fd446ca…` | 3 | **exit 0** |
| pi-tsien-extension | 6 | `b3e36f0…` | **9**（含新增 3 个测试夹具） | **exit 0** |
| pi-dashboard | 114 | `dc6758db…` | 1 | **exit 0** |

回放脚本本次的两处调整（只改脚本，不动源仓库）：

1. 移除对 `config-guard.test.ts` / `rules-accuracy.test.ts` / `rules-integrity.test.ts` 的 `diff -x` 排除——它们现已归档，必须参与比对并通过。
2. 新增 `-x MIGRATION_BASELINE.md`：该文件是本报告自身，生成于采集快照之后，不属于备份范围；同时把 `android/app/build/` 加入已文档化的构建产物允许列表，消除上一轮唯一的 `UNCLASSIFIED_IGNORED`。

→ 三仓 `diff -r` 全部 exit 0，`UNCLASSIFIED_IGNORED` 为 **0** 条。

### 0.7 阶段 A 收尾结论

- **备份通过**：bundle 3/3 OK；refs 全覆盖（源现为 472/6/114，bundle 仍覆盖 `3e5f0c5d`）；工作区 13 文件 size/sha256/mode 全通过。
- **恢复通过**：mirror 与字面 `refs/*:refs/*` fetch 的 refs 逐行一致（471/6/114，missing=0 extra=0）、可达提交一致（9598/316/1560）、5 个工作树 tree 一致、工作区回放三仓 exit 0。
- **未改动源代码，未提交，未推送，未切分支，未重启服务。**
- **阶段 A 可交独立复核**：复核入口见 §10 的 5 条命令。
- **A4 收尾补充**：旧安装回滚演练在修复 harness 后重跑得 `DRILL_ALL_OK`（§0.9.1）；三仓源码备份、快照 refs、显式文件级旧安装恢复均通过；旧 `stack-update.sh` 自动回滚缺陷转阶段 E；服务级与真实前端/网络仍未验证（范围边界）。

---

## 0.8 A4：增量 bundle 关闭「ref 覆盖面」缺口（复核阻断 2）

复核指出：`pitsien-all.bundle` 建于 16:03，`local-pi-snapshot` 建于 16:33，从原 bundle 恢复只得到 **471** 条 ref，缺 `refs/heads/local-pi-snapshot`（对象本身可达，但**ref 名**不在 bundle 里）。

### 0.8.1 新增产物（**不覆盖**原 bundle）

| 文件 | size | sha256 |
| --- | --- | --- |
| `bundles/pitsien-after-snapshot.bundle`（新增） | 123939916 B | `75767d6e199f840809f077e32d728d70405e8738517634f5aec7cd0b1d130765` |
| `bundles/pitsien-all.bundle`（原样保留） | 123947147 B | `520e381a0bf110de62189ce6b8d3d1ec05e3eb309c80c3b96767deb1d200c0f6` |

- 生成命令：`git -C /home/tsien/repos/pitsien bundle create <备份根>/bundles/pitsien-after-snapshot.bundle --all`（exit 0）
- `git bundle verify` → **“The bundle records a complete history”**，sha1 对象格式
- `git ls-remote <bundle>` → **475 条**，含 `refs/heads/local-pi-snapshot`（1 条命中）、`HEAD`、`worktrees/local-pi/HEAD`、`worktrees/pi-170-tsien/HEAD`
- 已追加到 `manifests/SHA256SUMS-bundles.txt`（现 **4 行**），`sha256sum -c` → **4/4 OK，exit 0**

### 0.8.2 独立恢复核对（`manifests/restore_drill_snapshot.sh`，沙箱 `/var/tmp`）

| 项 | 结果 |
| --- | --- |
| 源 refs（live 仓 `for-each-ref`） | **472** |
| 从增量 bundle 独立恢复（`git init --bare` + `fetch 'refs/*:refs/*'`） | **472** |
| missing / extra（`comm -23` / `comm -13`） | **0 / 0** |
| `refs/heads/local-pi-snapshot` | `3e5f0c5d749e07083b5c96efd9241c707cdffa36`（**精确相等**） |
| `3e5f0c5d^{tree}` 源 vs 恢复 | `6d8e38a8acf43f6e0400c16795a2154c4246560f` 一致 |
| `ls-tree -r` 文件数 | **1714** |
| 关键提交 tree 一致（`5fd446ca` / `0103587a` / `3e5f0c5d`） | **3/3 一致** |
| Tag 目标（340 个）逐行 diff | **diff 行数 0** |
| 工作树物化后 `diff -r` vs live `/home/tsien/local-pi` | **exit 0** |

→ 脚本尾部输出 `ALL_OK  refs=472 missing=0 extra=0 snapshot=3e5f0c5d tags=340 tree一致`（exit 0）。
证据：`reports/snapshot-restore-20261129/{snapshot-drill.log,refs-source.txt,refs-restored.txt,refs-diff.txt,missing.refs,extra.refs}`。

**结论**：refs 覆盖面缺口**已关闭**。现可用 `pitsien-after-snapshot.bundle` 单文件恢复全部 472 条 ref（含 `local-pi-snapshot`）；`pitsien-all.bundle` 保留为 A2 时点的历史快照，两者不互相替代。

### 0.9 A4：旧安装隔离回滚演练（复核阻断 1）——**已通过（显式 runbook 路径）；旧自动回滚缺陷转入阶段 E**

计划 §5 阶段 A 步骤 8 要求“在隔离环境执行一次旧安装回滚演练”。A4 以 harness
`manifests/legacy_install_rollback_drill.sh` 在 `/var/tmp/a4-legacy-drill`（隔离 `HOME`）复现，
使用真实 `install-standalone.sh` 与 `stack-update.sh`，**未触碰** 真实 `~/.pi`、`~/pi-stack`、systemd 或 7777。
报告：`reports/legacy-install-rollback-20261129/ROLLBACK_DRILL.md`（含完整日志）。

#### 0.9.1 最终结果（A4 收尾重跑，2026-11-29 17:06–17:09，`DRILL_ALL_OK`）

修复 harness 后在干净沙箱 `/var/tmp/a4-legacy-drill-final2` 全量重跑，结果 `DRILL_ALL_OK`（exit 0）。
完整日志 `reports/legacy-install-rollback-20261129/final-drill.log`（475 行，sha256 `0993f136…`），
runbook 日志 `final-runbook.log`，机读结论 `final-summary.json` / `final-runbook-summary.json`。
首轮失败日志 `drill.log`、`summary.json` 原样保留，未覆盖。

| 验收标准 | 实测 |
| --- | --- |
| 损坏的 pi 无法启动 | 真实启动文件 `dist/bundle/cli.js` 1155 B → 44 B，`node --check` 报 SyntaxError；`pi --version` 与 `pi --offline --no-extensions --help` 双探针均 **exit 1** |
| runbook 恢复 1.6.1-tsien.1 | 11/11 tgz sha256 与清单一致；`npm install -g --prefix …/pi-1.6.1-tsien.1` 离线成功，11 包同版；`RUNBOOK_OK` |
| 四个命令入口 rc=0 | `prefix/bin/pi`、`~/.local/bin/pi`、`<agent>/bin/pi`、`PATH` 上的 `pi` 全部 `rc_version=0 rc_probe=0 version=1.6.1-tsien.1` |
| 配置 hash 与快照一致 | `settings.json` = `dc5240bda564beca…`；`extensions.config.json` = `f1af8b335a56ac3e…` |
| live 环境未变 | `live-before.txt` == `live-after.txt`；真实 `~/pi-stack` 未出现新目录 |

**本轮修掉的 harness 缺陷（3 处）：**runbook 的“真实 HOME”护栏用 `$HOME` 比较，而演练脚本已导出 `HOME=<沙箱>`，导致合法隔离 HOME 被误判 `exit 2`（改为比对 `getent passwd $(id -u)`）；演练 step 2 用 `--skip-extension-sync` 装旧版，安装器因此不写 `extensions.config.json`，旧版基线缺该文件（改为显式 `cp config/extensions.standalone.json`）；`PRODUCT_DEFECT` 未进 `summary.json`（新增 `old_auto_rollback_product_defect`）。

**转入阶段 E 跟踪（产品缺陷，非 harness 缺陷，本阶段不改旧仓源码）：**

1. `stack-update.sh --apply --only pi` 在安装已损坏/版本漂移时**不重装**：`local_ref()` 对非 git 的 `PI_PREFIX` 返回空 → 回落 `stack.json.lastApplied.pi` → `local == target` → 打印“pi 已是最新，跳过”并以 exit 0 结束。最终重跑实测：`回滚后实测 pi --version: "" (exit 1)`，旧 prefix 的 `cli.js` 仍是截断损坏态。
2. 首次 `--apply` 不写 `settings.json` 备份（`applySyncPlan` 仅在文件已存在时 `copyFileSync`），`extension-sync-backups/<ts>/` 为空目录。

修复方向（阶段 E）：回滚前用 `pi --version` 实测版本做判据，不只看 `lastApplied` 记账；首次 `--apply` 也写 settings 备份。
→ 即：**显式文件级 runbook（`manifests/legacy_restore_runbook.sh`）已能恢复旧安装；旧 stack-update 自动回滚路径不可依赖。**

**范围边界（仍未验证，不虚称通过）：**服务级（未装 unit、未启服务、未访问 7777）；真实前端构建（零依赖 stub，`npm ci --offline` 仍 `ENOTCACHED` 缺 `vitest@4.1.4`）；扩展运行时（未开 pi 交互会话）；GitHub Release 真实下载路径；`~/.pi` 下 sessions/memory/db/凭证回滚（`dashboard.env` 仅改 `PI_SCRIPT`）。

#### 0.9.2 首轮记录（2026-11-29 16:50–16:56，`DRILL_FAILED`，原文保留）

以下为**首轮失败**的原始记录，其“未通过”结论已被 §0.9.1 取代，保留用于追溯缺陷发现过程。

- 旧版 `v1.6.1-tsien.1` 在隔离 HOME 可安装（`pi --version` = `1.6.1-tsien.1`，11 个 `@earendil-works` 包同版）。
- 布局：`<prefix>/lib/node_modules/@earendil-works/*` + `<prefix>/bin/pi → ../lib/node_modules/@earendil-works/pi-coding-agent/dist/bundle/cli.js`；`~/.local/bin/pi → <prefix>/bin/pi`，`readlink -f` 端点正确。
- 候选版 `v1.7.0-tsien.1` 可覆盖同一 prefix（11 包全部变 1.7.0）。
- tgz 来源可校验：本地镜像 22 个 tgz 的 sha256 与 `manifests/pi-release-tarballs.SHA256SUMS.txt` **22/22 一致**；全程零下载（`curl` 垫片只读本地文件并记 `MIRRORED`）。
- live 环境 `before == after`（MainPID 2567576 / NRestarts 3 / 7777 监听 / 三个配置 sha256 / 三仓 HEAD 全同）。

**未通过（真实失败）：**

1. **旧回滚流程不重装已损坏的 pi**。`stack-update.sh --apply --only pi` 输出“pi 已是最新，跳过”，实际仍是 1.7.0。原因：`local_ref()` 用 `git describe` 读 `PI_PREFIX`（非 git 仓库）→ 空；空值回落到 `stack.json` 的 `lastApplied.pi`（=旧 tag），于是 `local == target`。→ **回滚判据只看记账、不校验实际安装版本**，版本漂移/安装损坏时旧回滚流程失效。
2. **首次 `--apply` 不产生 `settings.json` 备份**。`applySyncPlan` 仅在 `settings.json` 已存在时 `copyFileSync`；首次安装场景下 `extension-sync-backups/<ts>/` 为**空目录**，文档 §10 的“用备份覆盖回去”无备份可用。
3. 兼容性告警：扩展 peer 要求 `>=0.84.2 <1.0.0 || ^0.85.1-tsien.1`，1.6.1/1.7.0-tsien.1 均不满足（观察项）。

harness 自身另有 3 个缺陷（不影响上面产品结论）：旧版扩展配置因 `bash -c` 子 shell 丢 `EXT_DIR` 未应用；dry-run 因 stub 目录创建顺序 exit 1；损坏注入 1 截断的 chunk 不在启动路径。

**未演练（边界）：** 服务级行为（未装 unit、未启服务、未访问 7777）；真实前端构建（用零依赖 stub 替代，`npm ci --offline` 实测 `ENOTCACHED` 缺 `vitest@4.1.4`）；扩展运行时（未开 pi 会话）；GitHub Release 真实下载路径；`~/.pi` 下 sessions/memory/db/凭证回滚；`--data-dir` 漂移。

→ 首轮结论（已过时）：阶段 A 步骤 8 当时不满足“旧安装能恢复”。§0.9.1 已用修复后的 harness 在干净沙箱重跑并通过（显式 runbook 路径）；旧 `stack-update.sh` 自动回滚缺陷仍转入阶段 E。

---

## 1. 仓库来源与权威路径

| 逻辑仓 | 权威 checkout（runtime 实际使用） | HEAD | 默认分支 | remote |
| --- | --- | --- | --- | --- |
| pitsien | `/home/tsien/repos/pitsien` | `5fd446ca1843682e8da3fec4ceb71c42f56fbace` | `main` | origin `git@github.com:tsiendragon/pitsien.git`；upstream `https://github.com/earendil-works/pi.git` |
| pi-tsien-extension | `/home/tsien/pi-stack/pi-tsien-extension` | `b3e36f02bcb0b24a13a5d55009e7bfe599c4f185` | `main` | origin `https://github.com/tsiendragon/pi-tsien-extension.git` |
| pi-dashboard | `/home/tsien/apps/pi-dashboard` | `dc6758dbb659ddd84392c361e643e73931436c16` | **`master`**（不是 main） | origin `git@github.com:tsiendragon/pi-dashboard.git` |

权威性依据（不是猜测）：

- pi-tsien-extension：`~/.pi/agent/settings.json` 的 26 条扩展加载项全部指向 `/home/tsien/pi-stack/pi-tsien-extension/packages/*`。
- pi-dashboard：`/etc/systemd/system/pi-dashboard.service` 的 `WorkingDirectory=/home/tsien/apps/pi-dashboard`。

三个仓库均为 sha1 对象格式，`repositoryformatversion=0`。

### 1.1 重复 checkout（已记录差异）

| 重复副本 | 与权威副本关系 |
| --- | --- |
| `/home/tsien/apps/pi-tsien-extension` | HEAD 相同 `b3e36f0`；`git diff` **逐字节相同**；未跟踪文件列表相同且 sha256 相同（`docs/secret-guard-rollout.md`、5 个 test 文件）；`git status --porcelain` 完全一致 |
| `/home/tsien/repos/pi-dashboard` | HEAD 相同 `dc6758db`；`git diff` 空；未跟踪文件 `android/HANDOFF-group-delete.md` sha256 相同 |

→ 重复副本与权威副本**没有工作区分歧**，不需要决定丢弃任何修改。证据：`manifests/workspace-manifest.json` 中 `kind=duplicate-checkout-check` 两条记录（`differing_files: []`）。

---

## 2. 真实 git status（含未跟踪、不含 ignored）

命令：`git -C <repo> status --porcelain=v2 --branch --untracked-files=all`

| 仓库 | ahead/behind upstream | 变更条目 | 内容 |
| --- | --- | --- | --- |
| pitsien | `+0 -2507`（落后 origin/main 2507） | 3 | `.M .husky/pre-commit`（+23 行）；`?? docs/MONOREPO_MIGRATION_PLAN.md`；`?? docs/UNIFIED_AGENT_TECH_DESIGN.md` |
| pi-tsien-extension | `+0 -0` | 9 | `.M` cli.ts / config.ts / rules.ts（`packages/pi-tsien-secret-guard/src/`）；`?? docs/secret-guard-rollout.md`；`?? packages/pi-tsien-secret-guard/test/{config-guard,rules-accuracy,rules-integrity,runner}.test.ts`、`vitest.config.ts` |
| pi-dashboard | `+0 -0` | 1 | `?? android/HANDOFF-group-delete.md` |

三仓均无 staged 变更（无 `1 <XY>` 中 X≠'.' 的条目）、无冲突、无 stash、无进行中的 merge/rebase、无 submodule（无 `.gitmodules`）、无 git-lfs（未安装，且三仓 `.gitattributes` 无 `filter=lfs`，pitsien 历史中也从未出现过）。

**被忽略但实质是内容的文件**（`--ignored=matching` 人工分类后，仅剩这些非依赖/非构建产物）：

| 文件 | 判定 |
| --- | --- |
| `pitsien/.secret-guard.local.json`、`pi-tsien-extension/.secret-guard.local.json`、`pi-dashboard/.secret-guard.local.json` | 三份同为 149 B、`sha256=ed32f91f…`（pitsien）；本地规则文件，按策略不归档（规则名命中 `.secret-guard.local.json`） |
| `pi-dashboard/frontend/src/generated/plugin-registry.tsx` | 构建生成物（gitignore 明示 "GENERATED — do not edit"），不归档 |
| `pi-dashboard/frontend/public/mobile-session-activity-mock.html` | 原型 mock（gitignore `/frontend/public/*-mock.html`），不归档；恢复演练中作为忽略物被排除 |
| `pi-dashboard/android/app/build/` | 构建产物，不归档 |

---

## 3. 分支拓扑与 merge-base

命令与结果（全部真实执行，见 `manifests/pitsien.topology.txt`）：

```text
merge-base main tsien:        5fd446ca1843682e8da3fec4ceb71c42f56fbace
merge-base main origin/main:  5fd446ca1843682e8da3fec4ceb71c42f56fbace
merge-base tsien origin/main: fb0fe823539f6d04850f6e34748c01f01f212e1f
rev-list --left-right --count main...tsien:        0    2509
rev-list --left-right --count main...origin/main:  0    2507
rev-list --left-right --count tsien...origin/main: 31   29
rev-list --left-right --count origin/main...upstream/main: 0 0
rev-list --left-right --count main...origin/stable: 0   2509
```

- 本地 `main` = `5fd446ca`，**不含**任何定制：它是 `tsien` 的祖先，落后 `origin/main` 2507 个提交，落后 `tsien` 2509 个。
- `origin/main` == `upstream/main` == `b9aae359`：**已发布的默认分支与官方上游完全一致，不含定制提交。**
- 真正的定制线是 `tsien` / `origin/tsien` / `origin/stable`（三者同点 `0103587a`），相对 `origin/main` 是 `31 ahead / 29 behind`。
- 本地其他分支：`trial/1.7.0-tsien`（`49a53c979`）、`tsien-1.7.0-work`（`10cdbcf2c`）。
- 远端分支计数：origin 5 条（main、tsien、stable、agent/apitest-20260928、agent/probe-20260928）；upstream 121 条。
- 计划 §3/§5 步骤 6 要求的"确定当前定制来源"在此可**回答**：定制来源是 `tsien`（`0103587a`），不是 `main`。但仍需人来确认这是否是期望的发布线（见 §8 阻断 2）。

### 3.1 worktree（pitsien 独占，3 个）

| 路径 | HEAD | 分支 | 工作区 |
| --- | --- | --- | --- |
| `/home/tsien/repos/pitsien` | `5fd446ca` | main | 3 条变更（见 §2） |
| `/home/tsien/local-pi` | `3e5f0c5d` | **detached** | 干净（0 条；`packages/ai/src/providers/data/` 为 ignored 生成物） |
| `/tmp/pi-170-tsien` | `0103587a` | tsien | 干净（0 条） |

pi-tsien-extension / pi-dashboard 各自只有 1 个 worktree。

**关键发现**：detached worktree 的 `3e5f0c5d` 不被任何分支或 tag 包含（`git branch -a --contains` 为空，`for-each-ref --contains` 为空）。它只能通过 `refs/worktrees/local-pi/HEAD` 被 `--all` 覆盖。**如果没有这层覆盖，这个 1714 文件的已提交工作树会丢失。** 本 bundle 已确认包含它（§5）。

---

## 4. Tag 清单

| 仓库 | tag 数 | 形态 | 备注 |
| --- | --- | --- | --- |
| pitsien | **340** | 6 个 annotated（v0.0.1、v0.0.2、v0.5.43、v0.7.8、v0.85.1-tsien.1、v1.7.0-tsien.1），其余 lightweight | 上游 `v0.0.1`–`v1.7.0`；定制 `v0.85.1-tsien.1`、`v1.6.1-tsien.1`、`v1.7.0-tsien.1` |
| pi-tsien-extension | **2** | `v0.1.0`（annotated）、`rollback/pre-update-20261129`（lightweight） | |
| pi-dashboard | **111** | 全 lightweight | `android-v<semver>-build<n>`（v2.2-build3 … v5.85-build116，序列有缺号）+ `backup/pre-sync-20261020` |

Tag 命名冲突（阶段 B 的 `legacy/<repo>/<tag>` 映射必须处理）：`rollback/*` 与 `backup/*` 两个前缀、以及 111 个 `android-v*`，都不能直接进 monorepo 顶层 `refs/tags`。`v0.85.1-tsien.1` 等 `-tsien.*` 后缀也不符合计划里 `pitsien-v*` 触发发布的命名。

---

## 5. 备份产物

根目录 `/home/tsien/backups/pitsien-monorepo-20261129/`（全部在仓库之外）：

```text
bundles/
  pitsien-all.bundle                  123947147 B  sha256 520e381a0bf110de62189ce6b8d3d1ec05e3eb309c80c3b96767deb1d200c0f6
  pitsien-after-snapshot.bundle       123939916 B  sha256 75767d6e199f840809f077e32d728d70405e8738517634f5aec7cd0b1d130765   ← A4 新增（含 local-pi-snapshot，472 refs）
  pi-tsien-extension-all.bundle         2582455 B  sha256 612e19d0a814826a4d2ab30ff3471521ee301ac99041ada8fae3899bde23fb05
  pi-dashboard-all.bundle              30910695 B  sha256 076b0a4ee8644296385b6a36ccd3bb8e9884b862accab20af8d6b2089ca3dc45
manifest/s   ← 目录名为 manifests
  SHA256SUMS-bundles.txt              sha256sum -c 通过（A4 后 4/4 OK，含增量 bundle）
  pi-release-tarballs.SHA256SUMS.txt  A4 新增：22 个本地 release tgz（1.6.1 与 1.7.0 各 11）的 sha256，供隔离演练校验来源
  SHA256SUMS-workspace.txt            工作区归档文件校验和
  workspace-manifest.json             10 个归档文件（含 sha256/大小/权限）+ 3 个 withheld + 重复副本比对结果
  excluded-fingerprints.json          withheld 文件与本地配置的 size/sha256/mtime（不含内容）
  withheld-classification.json        3 个 withheld 令牌的布尔判定（token 文本未记录）
  pitsien.refs.txt / .status.txt / .head.txt / .log20.txt / .topology.txt / .worktrees.txt / .worktree-status.txt
  pi-tsien-extension.refs.txt / .status.txt / ...
  pi-dashboard.refs.txt / .status.txt / ...
  runtime.txt                         版本、pi 入口、服务状态、配置指纹、基线命令
  capture.sh / capture_runtime.sh     本次采集脚本（可复跑）
  restore_drill_snapshot.sh           A4 新增：增量 bundle 独立恢复核对（472 refs）
  legacy_install_rollback_drill.sh    A4 新增：旧安装隔离回滚演练 harness（隔离 HOME）
  archive_workspace.py                工作区逐文件归档 + 密钥模式扫描
  restore_drill.sh                    恢复演练（可复跑）
  workspace_roundtrip.sh              工作区回放演练（可复跑）
  fingerprint_excluded.py / classify_withheld*.py
reports/
  restore-drill.log                   完整命令与退出码
  workspace-roundtrip.log
  <repo>.refs-source.txt / <repo>.refs-restored.txt   471/6/114 条 ref 逐行对照
```

### 5.1 bundle 的 ref 覆盖

生成命令：`git -C <repo> bundle create <out> --all`（exit 0 ×3；`git bundle verify` 均输出 "The bundle records a complete history."）

| 仓库 | 源 refs | bundle heads | 差集 |
| --- | --- | --- | --- |
| pitsien | 471 | 474 | 多出 `HEAD`、`worktrees/local-pi/HEAD`、`worktrees/pi-170-tsien/HEAD`；**无缺失** |
| pi-tsien-extension | 6 | 7 | 多出 `HEAD` |
| pi-dashboard | 114 | 115 | 多出 `HEAD` |

> 记录一次失败并说明原因：单独为 detached worktree 提交打包 `git bundle create … 3e5f0c5d` 返回 **exit 128 / "fatal: Refusing to create empty bundle."**（该提交已被 `--all` 经由 `refs/worktrees/local-pi/HEAD` 覆盖，因此"从该提交起算不可达"为空集）。不需要第二个 bundle。

### 5.2 工作区未提交/未跟踪内容

策略：逐文件复制到仓外，记录 size/sha256/mode，并对每个文件做密钥模式扫描（**只记录命中标签，不输出内容**）。默认排除 `node_modules`、构建产物、`dashboard.env`、`*.env`、`stack.json`、`.secret-guard.local.json`。

- **已归档 10 个文件**（清单 + sha256 见 `manifests/workspace-manifest.json` 与 `manifests/SHA256SUMS-workspace.txt`）：
  - pitsien：`.husky/pre-commit`、`docs/MONOREPO_MIGRATION_PLAN.md`、`docs/UNIFIED_AGENT_TECH_DESIGN.md`
  - pi-tsien-extension：`docs/secret-guard-rollout.md`、`src/{cli,config,rules}.ts`、`test/{runner.test.ts,vitest.config.ts}`
  - pi-dashboard：`android/HANDOFF-group-delete.md`
- **按规则跳过 0 个**（`node_modules` 等原本就不在未跟踪清单里）。
- **withheld 3 个**（命中密钥模式，**内容未复制**，仅记录 hash/大小/mtime）：
  `packages/pi-tsien-secret-guard/test/{config-guard,rules-accuracy,rules-integrity}.test.ts`
  - 命中 3 个不同 token / 4 处：20 字符（AWS AKIA 形态）、53 字符（出现 2 次）、29 字符。
  - 布尔判定（`manifests/withheld-classification.json`）：三者**均未出现在该仓任何已提交历史**（`git log --all -S` = 0 次）、**均未出现在 `dashboard.env`/`settings.json`**；1 个含占位符标记且位于 `assert.ok(!categories(...))` 断言行内；2 个（20 字符、53 字符）无占位符标记、熵 4.22 / 5.46 bit/char，函数形态是"正确解析一条伪造 secret fixture 的字符串"。
  - 语义确认（已脱敏）：命中位置分别是 `const secret = 'const key = "<20c>";'`、`const <redacted 53c>;`、`assert.ok(!categories('<29c>').includes("high_entropy"))`。即它们是**测试夹具**，不是可用凭证。
  - 但按"无法确定是否含密钥时跳过并在清单标记"的约束，A2 **不归档、不删除、原文件原地不动**，需要人工放行（见 §8）。

### 5.3 本地配置（只指纹，不复制）

`manifests/excluded-fingerprints.json` 记录了 `dashboard.env`（657 B，6 个键，内容从未复制）、`settings.json`（6892 B）、`extensions.config.json`（6916 B）、`.git/info/exclude`、systemd unit 的 sha256。`stack.json` 在三个候选位置**均不存在**（`~/pi-stack/pitsien/stack.json`、`~/.pi/agent/stack.json`、`~/pi-stack/stack.json`）。

---

## 6. 恢复演练（在 /tmp 独立完成）

目录 `/tmp/a2-restore-20261129/`、`/tmp/a2-mirror-20261129/`、`/tmp/a2-ws-20261129/`。脚本 `manifests/restore_drill.sh` 可复跑；完整日志 `reports/restore-drill.log`。

1. **备份自身校验**：`sha256sum -c manifests/SHA256SUMS-bundles.txt` → 3/3 `OK`。
2. **bundle 自校验**：`git bundle verify` ×3 → exit 0，均 "complete history"。
3. **字面 ref 恢复**（`git init --bare` + `git fetch 'refs/*:refs/*'`，不做 clone 命名空间重写）：

   | 仓库 | 源 refs | 恢复 refs | missing | extra |
   | --- | --- | --- | --- | --- |
   | pitsien | 471 | 471 | 0 | 0 |
   | pi-tsien-extension | 6 | 6 | 0 | 0 |
   | pi-dashboard | 114 | 114 | 0 | 0 |

   逐行对照见 `reports/<repo>.refs-source.txt` vs `refs-restored.txt`（`comm -23`/`comm -13` 均为空）。
4. **`git clone --mirror` 复核**：refs 逐行一致 `YES` ×3（pitsien 471、ext 6、dash 114）。
5. **可达提交数**：pitsien 9598 = 9598（`comm -3` 空集）；ext 316 = 316；dash 1560 = 1560。
   （过程中出现过一次 `rev-list --all --count` 读 9597 的瞬时值，随后连续 5 次与集合对比均为 9598，判定为计数抖动，已用集合差集验证为 0 差异。）
6. **工作树物化**（从恢复库 `worktree add --detach`，比较 tree hash 与源仓同 commit 的 tree）：

   | 目标 | tree 一致 | 文件数 |
   | --- | --- | --- |
   | pitsien `5fd446ca`（main） | YES | 1929 |
   | pitsien `3e5f0c5d`（local-pi detached） | YES | 1714 |
   | pitsien `0103587a`（tsien / v1.7.0-tsien.1） | YES | 5245 |
   | pi-tsien-extension `b3e36f0` | YES | 486 |
   | pi-dashboard `dc6758db` | YES | 1337 |

   `diff -r /home/tsien/local-pi <恢复的 3e5f0c5d 工作树>`（排除 `.git`/`node_modules`/`dist`/ignored `data`）→ **exit 0**。
7. **Tag 目标校验**：pitsien 340、ext 2、dash 111 个 tag，轻量 tag 的 `^{commit}` 与 annotated tag 的 `^{tag}` 对象逐一比对，**mismatch = 0**。
8. **明文 `git clone` 的行为记录**（供阶段 B/C 参考，不是缺陷）：clone 会把非 `refs/heads`/`refs/tags` 的命名空间重映射（`refs/remotes/upstream/*` → `refs/remotes/origin/*` 只保留 HEAD+main，`refs/worktrees/*` 丢弃），因此 clone 出来的 `rev-list --all --count` 是 9170（pitsien），但抽查 2000 个提交 + 全部 ref 的对象存在性 → `missing_objects_in_sample=0`，工作区干净。**结论：用 clone 校验 ref 会误报；必须用 mirror 或 `refs/*:refs/*` fetch。**
9. **工作区回放演练**（`manifests/workspace_roundtrip.sh`）：把 bundle 恢复成工作树再覆盖归档文件，与真实源目录 `diff -r`（排除 documented 忽略项）→ **三仓 exit 0**，唯一残留 `android/app/build/` 属 gitignore 构建产物。

---

## 7. 运行时只读状态

| 项目 | 值 |
| --- | --- |
| node / npm / git | v22.22.1 / 9.2.0 / 2.53.0（git-lfs 缺失） |
| pi CLI | `1.7.0-tsien.1`；`~/.local/bin/pi` 与 `~/.pi/agent/bin/pi` 都指向 `/home/tsien/pi-stack/pi/lib/node_modules/@earendil-works/pi-coding-agent/dist/bundle/cli.js`（sha256 `e79626f2…`） |
| dashboard 服务 | **active (running)**，MainPID 2567576，NRestarts 3，启动于 2026-11-28 14:22:22，`WorkingDirectory=/home/tsien/apps/pi-dashboard`，监听 `127.0.0.1:7777`，子进程 esbuild 0.27.7 |
| 本次操作 | 全程只读：`systemctl show` / `ss` / `ps`；**未 start/stop/restart/kill**，未写任何配置 |
| 扩展配置 | 26 条加载项指向 `pi-stack/pi-tsien-extension`；`settings.json` sha256 `eebfe0a8…`、`extensions.config.json` sha256 `171edd25…` |
| 安装布局 | `~/pi-stack/` 下无 `pitsien/releases/current` 版本化布局；无 `stack.json` |
| 基线命令（已记录，A2 未执行） | pitsien: `npm run build` / `npm test`；ext: `npm run typecheck`、`npm test`、`npm run parity:check`；dash: `./run.sh`、`./restart.sh [--build]`、`npm run typecheck`、`vitest run --config vitest.backend.config.js` |

---

## 8. 风险与阻断项

### 8.0a A4 复核阻断的现状（2026-11-29）

| # | 复核提出的阻断 | A4 处置 | 状态 |
| --- | --- | --- | --- |
| R1 | 旧安装回滚演练未执行（硬阻断，计划级） | 已写 harness 并在隔离 HOME 演练；修复 3 处 harness 缺陷后 **`DRILL_ALL_OK`**（显式文件级 runbook 恢复 1.6.1-tsien.1，四入口 rc=0，配置 hash 与快照一致）。旧 `stack-update.sh --apply` 自动回滚缺陷（不重装、首次 `--apply` 无 settings 备份）**转入阶段 E** | **已关闭（限定显式 runbook 路径）**，见 §0.9 |
| R2 | bundle 早于 `local-pi-snapshot`，ref 名不在 bundle 里 | 新增 `bundles/pitsien-after-snapshot.bundle`（sha256 `75767d6e…`），独立恢复得 **472/472 refs，missing=0 extra=0** | **已关闭**（§0.8） |
| R3 | 计划仍以 `main@5fd446ca` 表述基线 | `MONOREPO_MIGRATION_PLAN.md` 基线改为 `tsien@0103587a`，`main` 仅作历史说明 | **已关闭** |
| R4 | 恢复脚本直写 `$B/reports/*.log` 会覆盖既有证据 | 新增脚本 `restore_drill_snapshot.sh`、`legacy_install_rollback_drill.sh` 默认写 `/var/tmp/<sandbox>/reports/`；旧脚本未改（复核时靠重定向） | **已缓解，旧脚本仍保留风险** |

### 8.0 A2 三项阻断的现状（A3 已全部关闭）

| # | A2 阻断项（历史记录） | A3 处置 | 状态 |
| --- | --- | --- | --- |
| 1 | 3 个 withheld 测试文件需人工放行 | 用户确认是伪造测试夹具 → 已归档到 `workspace/pi-tsien-extension/…/test/`（13 文件，§0.4），sha256/mode 校验通过 | **已关闭** |
| 2 | `main` 不含定制，需决定迁移起点 | 用户决定迁移输入 = `tsien@0103587a`；`main@5fd446ca` 仅保留为历史事实（§0.2） | **已关闭** |
| 3 | detached `3e5f0c5d` 无任何 ref | 已创建本地分支 `local-pi-snapshot` = `3e5f0c5d749e07083b5c96efd9241c707cdffa36`（§0.3） | **已关闭** |

> 下面第 1–3 条为 A2 原文，保留作为历史事实，不再代表当前状态。

1. ~~**3 个 withheld 测试文件需人工放行。** 它们是 `pi-tsien-secret-guard` 的未跟踪测试夹具，尚未进入任何后端/前端测试入口。证据表明是伪造 fixture（不在历史、不在 live 凭证、含断言行），但 A2 按约束不自行归档。**放行方式**：人工确认后从原路径复制到 `workspace/pi-tsien-extension/…`，重跑 `sha256sum` 并更新 `workspace-manifest.json`。~~ → 已按该方式完成（`manifests/archive_released.py`）。
2. ~~**`main` 不含定制，`origin/main` == `upstream/main`。** 计划 §3 的基线 `main@5fd446ca` 已经落后于 `origin/main`（2507）且不承载定制；定制在 `tsien`（`31 ahead / 29 behind origin/main`）。这不是备份问题，而是"以哪条线作迁移起点"的产品决策，A2 不替用户决定。~~ → 用户已决定：`tsien@0103587a`。
3. ~~**detached worktree `3e5f0c5d` 无任何 ref。** 它目前只靠 `refs/worktrees/local-pi/HEAD` 存活；`local-pi` 一旦 `git gc` + `worktree prune` 就可能变不可达。建议立即 `git -C /home/tsien/repos/pitsien branch local-pi-snapshot 3e5f0c5d`（本任务未执行，属写操作）。bundle 已包含该提交，所以**备份层面已安全**。~~ → 已执行（未推送、未切换分支、未提交）。

### 非阻断但需在 B/C 处理

4. **Tag 命名空间冲突**：111 个 `android-v*`、`rollback/*`、`backup/*`、`-tsien.*` 后缀，均不能直接进 monorepo 顶层 tags，需按计划 `legacy/<repo>/<tag>` 映射。
5. **版本漂移**：`pi-dashboard/package.json` 把 `@earendil-works/*` 钉在 `v1.7.0-tsien.1` 的 release tarball，而 `scripts/install-standalone.sh` 默认 `PI_RELEASE_TAG=v1.6.1-tsien.1` → 全新安装会落到上一版。
6. **安装路径只有 release tarball**（`PI_SOURCE=release`），没有源码 checkout 安装路径，C/D 阶段必须补，否则迁移后的仓库无法端到端验证。
7. **26 条绝对路径扩展加载**（`~/.pi/agent/settings.json`）+ `pi-extension-sync.mjs` 与 Dashboard 双写，是绝对路径依赖与并发写风险，属 D2 范围。
8. **remote URL 不一致**：pitsien/dashboard 用 SSH，extension 用 HTTPS；bundle 不含凭证（已确认 bundle 只有对象与 ref，无 config）。
9. **无 git-lfs**：三仓均未使用 LFS（无 `.git/lfs`、`.gitattributes` 无 lfs filter、历史无 lfs 提交），因此不构成缺口；但本机缺 `git-lfs` 意味着将来若引入会失败。
10. **无 `stack.json`**（三个候选路径都不存在）→ `stack-update.sh` 的更新行为在本机未验证。
11. **无 `official_pi` / `release` 分支、无版本化安装目录**：符合 C 阶段前置状态，但也意味着计划里"从 upstream/main 建 official_pi"在本机零演练。

### 回滚说明

- 备份是**纯增量**：只新建了 `/home/tsien/backups/pitsien-monorepo-20261129/`，未修改任何仓库、未碰运行安装、未重启服务、未推送、未提交。
- 恢复任一仓库：`git clone <bundle> <dst>` 或 `git init --bare && git fetch <bundle> 'refs/*:refs/*'`；然后再覆盖 `workspace/<repo>/` 下对应文件即可复原工作区（已验证 exit 0）。
- 若要放弃本次备份：`rm -rf /home/tsien/backups/pitsien-monorepo-20261129`（不影响任何仓库）。

---

## 9. 对 A1 报告的纠正

| A1 说法 | 实测结论 |
| --- | --- |
| "git status 无法获取，是硬阻断" | 已获取，见 §2，条目数 3/9/1 |
| "merge-base 未计算" | 已计算，见 §3 |
| "pi-tsien-extension tag 2 个、dashboard ~116 个" | ext 2 个（正确）；dashboard **111** 个（A1 说 ~116） |
| "pitsien tag 约 300 个" | **340** 个 |
| "worktrees: none found"（A1 对 pitsien） | **3 个** worktree，含一个 detached |
| "重复 checkout 可能内容不同" | 逐字节相同，无分歧 |
| "local main 与 origin/main 关系不明 / 可能误 force-push" | `origin/main` 与 `upstream/main` 同点，local `main` 是其后代（0 ahead / 2507 behind），不是 force-push 的迹象 |

---

## 10. 复现命令

```sh
# 基线采集（只读）
/home/tsien/backups/pitsien-monorepo-20261129/manifests/capture.sh
/home/tsien/backups/pitsien-monorepo-20261129/manifests/capture_runtime.sh

# 备份生成（已执行，勿重复运行以免覆盖证据；如需重跑先换目录）
git -C /home/tsien/repos/pitsien           bundle create <out>/pitsien-all.bundle --all
git -C /home/tsien/pi-stack/pi-tsien-extension bundle create <out>/pi-tsien-extension-all.bundle --all
git -C /home/tsien/apps/pi-dashboard       bundle create <out>/pi-dashboard-all.bundle --all
cd <out> && sha256sum bundles/*.bundle > manifests/SHA256SUMS-bundles.txt

# 工作区归档（逐文件 + 密钥扫描）
python3 /home/tsien/backups/pitsien-monorepo-20261129/manifests/archive_workspace.py

# A3：归档用户放行的 3 个测试夹具（内容不回显）+ 逐文件校验
python3 /home/tsien/backups/pitsien-monorepo-20261129/manifests/archive_released.py
python3 /home/tsien/backups/pitsien-monorepo-20261129/manifests/verify_workspace.py

# 恢复演练（在 /tmp 独立进行）
/home/tsien/backups/pitsien-monorepo-20261129/manifests/restore_drill.sh
/home/tsien/backups/pitsien-monorepo-20261129/manifests/workspace_roundtrip.sh

# A4：增量 bundle 的独立恢复核对（472 refs，含 local-pi-snapshot）
#   默认写 /var/tmp/a4-restore-<ts>/reports/，不碰备份目录里的既有证据
bash /home/tsien/backups/pitsien-monorepo-20261129/manifests/restore_drill_snapshot.sh \
     --dest /var/tmp/a4-restore-check
#   期望尾部：ALL_OK  refs=472 missing=0 extra=0 snapshot=3e5f0c5d tags=340 tree一致

# A4：旧安装隔离回滚演练（隔离 HOME，不碰真实 ~/.pi / ~/pi-stack / systemd / 7777）
#   修复后应得到 DRILL_ALL_OK；旧 stack-update 自动回滚缺陷只取证、不阻断（见 §0.9）
bash /home/tsien/backups/pitsien-monorepo-20261129/manifests/legacy_install_rollback_drill.sh \
     --sandbox /var/tmp/a4-legacy-drill-final3
bash /home/tsien/backups/pitsien-monorepo-20261129/manifests/legacy_install_rollback_drill.sh \
     --sandbox /var/tmp/a4-legacy-drill-final3 --clean
```

### 10.1 阶段 A 独立复核（5 条命令，全只读）

```sh
# 1) 快照 ref 精确等于 3e5f0c5d
git -C /home/tsien/repos/pitsien rev-parse local-pi-snapshot
#   期望 3e5f0c5d749e07083b5c96efd9241c707cdffa36

# 2) bundle 3/3 校验
cd /home/tsien/backups/pitsien-monorepo-20261129 && sha256sum -c manifests/SHA256SUMS-bundles.txt

# 3) 工作区 13 个文件的 size/sha256/mode 全通过（期望 ALL_OK，exit 0）
python3 manifests/verify_workspace.py

# 4) 三仓工作区回放一致（期望三次 diff exit 0，ALL_OK）
sh manifests/workspace_roundtrip.sh && tail -n 40 reports/workspace-roundtrip.log

# 5) 确认未提交/未推送/未切换分支
git -C /home/tsien/repos/pitsien rev-parse --abbrev-ref HEAD   # main
git -C /home/tsien/repos/pitsien status --porcelain | grep -c '^'  # 仅本报告 + A2 既有变更
```

判定标准：1) 输出等于 `3e5f0c5d749e07083b5c96efd9241c707cdffa36`；2) 3 个 OK；3) `ALL_OK`；4) 三次 `diff source vs restored+overlay exit=0` 且 `ALL_OK`；5) HEAD 仍在 `main`。