# 1.8.0 安装目录的原地热替换记录

> **后续：本记录描述的偏离已于 2026-12-03 通过发布 1.8.1 消除。** 1.8.1 是一个干净的
> `install.mjs` 产物，`current` 已切换到它；被替换过的 1.8.0 目录已删除（原始
> dashboard bundle 存档在 `~/pi-stack/pitsien/backup/dashboard-1.8.0-original/`，
> sha256 `f928c2bb867982f1501ceacad178d8dcaee8d91818224c7c5a86805582b41ff6`）。
> 下文保留作为背景与「为什么不要就地改已安装版本」的案例。

## 结论先行

`~/pi-stack/pitsien/releases/1.8.0/` 这个已安装版本目录**不再是 install.mjs 当初生成的快照**。
它的 `dashboard/server.mjs` 在 2026-12-03 被手工替换成一个更新的构建产物，因此：

- `install.json` 里的 `buildTreeSha256`（`a03f335a...`）已经不反映目录的真实内容
- 该目录与 `releases/pitsien-v1.8.0.json` 记录的组合不再逐字节一致

这是**已知且有意的偏离**，不是意外损坏。切换 `current` 之外的一切 install.mjs 行为（回滚、prune）不受影响，
因为它们只读目录、不校验这个摘要。

## 替换了什么

| 项 | 值 |
| --- | --- |
| 文件 | `releases/1.8.0/dashboard/server.mjs` |
| 替换前 sha256 | `f928c2bb867982f1501ceacad178d8dcaee8d91818224c7c5a86805582b41ff6` |
| 替换后 sha256 | `7dec7cf3a658cef560f3b5c0a92610bc51c6b1f82146a52bd27f26472d4af34a` |
| 备份文件 | `dashboard/server.mjs.bak-20261203-124025` |
| 替换时间 | 2026-12-03 12:41:39 +08 |
| 生效时间 | 2026-12-03 13:00:15（`systemctl restart` 后新进程加载） |

替换后的大小为 13,550,107 字节，原文件为 13,544,143 字节。

## 为什么这么做

源码改动 `apps/dashboard/backend/live-sessions/compact.ts`（commit `677e185fa`）让 compact 投影
整块删除 thinking part，只下发 `piThinkingCount`，从而不再把手机上从不显示的思考正文传下去。

这个改动需要进入已被安装的 dashboard bundle 才能生效。当时评估过两条路：

1. **走完整发版流程**（升 product 版本 → 生成新 manifest → install.mjs 安装新版本目录）——**走不通**，
   原因见下一节。
2. **原地替换 bundle + 重启**——可行，代价是破坏版本目录的不可变性。

选 2 是因为改动只涉及 dashboard 后端的一个函数，不涉及 runtime、扩展或协议版本。

## 为什么完整发版走不通

`npm run version:patch` 的第二步 `npm install --package-lock-only` 需要解析升级后的 workspace 内部依赖：

```json
"@earendil-works/pi-ai": "1.8.1"
```

npm 会向 registry.npmjs.org 查询 `@earendil-works/pi-ai@1.8.1`。**本 fork 不发布 npm 包**
（见 `TSIEN_FORK.md` 的分发方式一行），因此查不到，`ETARGET` 失败。

尝试过的绕过方式均无效：`--offline`、`--workspaces`、`--prefer-offline`、指向不可达 registry。

而 `manifest.mjs` 会记录 `lockfileSha256`、`install.mjs` 会校验它，所以**不更新 lockfile 就无法生成
一个对 1.8.1 有效的 manifest**。这条链路在本 fork 里是断的。

注意：`TSIEN_FORK.md` 描述的 tgz + GitHub Release 发布方式属于旧的 pi fork 架构，与当前
pitsien 单体仓库（manifest + 版本目录 + 原子切换）已经脱节。1.8.0 是如何产生的，仓库里没有留下
可复现的记录。

## 发版链路：已修复

上面说的 lockfile 阻碍**已经去除**。`scripts/sync-versions.js` 现在会直接从 checkout 重写两处
lockfile（根 `package-lock.json` 与 `packages/coding-agent/install-lock/`），只改 workspace 包
自身的 `version` 和指向它们的精确版本依赖，外部依赖的 `version` / `resolved` / `integrity`
原样保留。`version:patch` / `version:minor` / `version:major` 里的
`npm install --package-lock-only` 已删除，整条链路不再访问 npm registry。

已实测的完整链路（2026-12-03）：

```text
npm run version:patch          -> 结束于 1.8.1，44 处依赖 + 48 处 lockfile 引用更新
node scripts/release/manifest.mjs --version 1.8.1  -> 写出 pitsien-v1.8.1.json
node scripts/release/manifest.mjs --check          -> 3 manifest(s) valid; content verified for 1.8.1
```

幂等性成立：连续跑两次 `sync-versions.js`，`git diff` 不变。验证后已把工作区恢复到 1.8.0
（这次只修工具，没有真的发布 1.8.1）。

下次要发一版：

```bash
npm run version:patch                                   # 或 version:minor / version:major
node scripts/release/manifest.mjs --version <x.y.z>
npm run build                                           # install.mjs 只检查产物，不负责构建
node scripts/release/install.mjs --no-switch            # 先装不切，确认无误
node scripts/release/install.mjs                        # 原子切换 current
```

注意 `TSIEN_FORK.md` 关于 `generate:models` 的警告：它会从线上拉模型数据，可能与仓库分片漂移
而使类型检查失败。另外该文档描述的 tgz + GitHub Release 发布方式属于旧的 pi fork 架构，与当前
pitsien 单体仓库已经脱节；现在的分发规则见仓库根 `AGENTS.md` 的「Distribution in this fork」。

## 回滚

恢复原状：

```bash
cp ~/pi-stack/pitsien/releases/1.8.0/dashboard/server.mjs.bak-20261203-124025 \
   ~/pi-stack/pitsien/releases/1.8.0/dashboard/server.mjs
systemctl restart pi-dashboard.service   # 或 App 上的「重启 Dashboard」
```

回滚会让 thinking 正文重新开始传输（手机端仍不显示，只是多占流量），其他功能不受影响。

## 相关 commit

- `677e185fa` — android 离线历史、缓存预算可配置、移除 thinking（含 `compact.ts`）
- `c61733d5f` — dashboard 网卡速率采样（同期合入，与本替换无关）
- 后续发版 1.8.1 由 `818c29102` 之后的工作产生；发版步骤与常见失败见仓库根 `AGENTS.md`
  的「Cutting a backend release」。

两者都已推送到 `origin/main`。