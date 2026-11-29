# pitsien 统一 Agent 工具：Monorepo 与开发发布技术设计

- 状态：设计已确认，尚未实施
- 适用项目：`pitsien`、`pi-tsien-extension`、`pi-dashboard`
- 开发模式：单人开发，可能跨多台机器
- 最后更新：2026-11-29（完善实施与验收设计）

## 1. 背景与目标

目前完整产品由三层组成：

1. `pitsien`：带定制扩展 API 的 Pi 宿主。
2. `pi-tsien-extension`：运行在 Pi 宿主中的扩展集合。
3. `pi-dashboard`：Web、移动端和后端服务，通过 RPC 管理 Pi 会话进程。

三层已经通过安装脚本、固定版本依赖、Unix Socket 协议、共享数据目录和扩展配置形成紧耦合产品。分仓维护导致版本漂移、协议重复、跨仓绝对路径依赖以及重复的安装和测试流程。

本设计的目标是将三层统一为一个 Agent 产品，降低跨机器开发和持续迭代成本：

- 一个 Monorepo 管理源码和集成测试。
- 一个安装、开发、检查和诊断入口。
- 明确且低成本的单人开发分支流程。
- 每个正式版本可复现、可验证、可回滚。
- 保留同步 Pi 官方上游的能力。

## 2. 核心决策

采用 **Monorepo，而不是 Monolith**：

- 源码、协议、测试和发布编排统一。
- Pi 核心、扩展和 Dashboard 仍是独立模块。
- 不为了统一而合并运行时进程或破坏故障隔离。
- 不要求所有内部包使用同一个版本号。

分支采用轻量 trunk-based 流程，不引入永久 `dev` 和 `bug` 分支：

- `main` 是产品默认开发与集成分支。
- `release` 是当前正式发布版本。
- `official_pi` 是 Pi 官方上游镜像。
- 功能、普通修复、紧急修复和上游集成使用短期分支。

## 3. 目标仓库结构

以 `pitsien` 为 Monorepo 基座，将现有定制并入 `main`。建议目标布局：

```text
pitsien/
├── packages/                    # Pi 核心包与共享包
│   ├── coding-agent/            # 以下核心包尽量保持上游结构
│   ├── ai/
│   ├── tui/
│   ├── ...
│   └── tsien-protocol/          # Dashboard 与扩展的共享协议
├── extensions/                  # 原 pi-tsien-extension
│   ├── pi-tsien-live-session/
│   ├── pi-tsien-subagent-workbench/
│   ├── pi-tsien-memory/
│   └── ...
├── apps/
│   └── dashboard/               # 原 pi-dashboard
│       ├── backend/
│       ├── frontend/
│       ├── ios/
│       └── android/
├── releases/                    # 随发布提交、不可变的产品版本清单
│   └── pitsien-v1.0.0.json
├── scripts/
│   ├── bootstrap                # 安装和初始化
│   ├── dev                      # 本地开发入口
│   ├── check                    # 分层检查和集成检查
│   └── release                  # 发布编排
├── stack.example.json           # 本机安装选择模板，不是正式发布记录
└── docs/
```

最终目录名可以在迁移实施前确定，但必须满足以下约束：

- Pi 核心包保持接近官方上游的路径，减少后续 merge 冲突。
- 扩展和 Dashboard 的迁移以新增目录为主，不大规模重排核心源码。
- 共享协议只有一个权威定义。
- 每机配置、凭证、数据、日志和绝对路径不进入仓库。

## 4. 保留的运行时边界

Monorepo 不改变以下运行时设计。

### 4.1 每个会话保留独立 Pi 子进程

Dashboard 继续通过 `pi --mode rpc` 为每个会话 slot 启动子进程，以保留：

- 工作目录和会话状态隔离。
- 崩溃及内存问题隔离。
- 独立 abort、重启和空闲回收。
- 单个会话故障不拖垮 Dashboard。

### 4.2 保留 Unix Socket 桥接

Live Session Broker 与 Extension Bridge 不改成进程内函数调用。它们继续承担：

- 跨进程事件和命令传输。
- 每 slot token 与 broker token 校验。
- Dashboard 或 Pi 重启后的重连。
- 不同运行入口下的一致行为。

### 4.3 明确扩展配置的唯一写入方

采用“**同步服务独占写入，Dashboard 通过该服务修改**”的模式。保留 Dashboard 扩展管理页面的编辑能力，但页面和后端不得直接写扩展配置文件；`pi-extension-sync.mjs` 也只是同一同步服务的命令行入口，不维护另一套写入逻辑。

同步服务必须统一实现：

- 跨进程互斥锁，避免 CLI 与 Dashboard 并发覆盖。
- 完整读取、校验、临时文件写入和原子替换；失败时保留原文件。
- 写入前备份，检测到锁外修改时拒绝覆盖并报告冲突。
- 明确新增、删除和严格同步的语义；不得静默删除 Dashboard 新增的扩展。
- 记录操作结果，供 `pitsien doctor` 诊断最后写入方、写入时间和失败原因。

一致性测试必须覆盖并发写入、进程中断、无效配置、外部修改和备份恢复。

### 4.4 共享协议兼容规则

`packages/tsien-protocol` 是消息类型、协议版本、feature 名单、错误码和消息大小限制的唯一权威定义。Dashboard 和扩展都从该包构建，禁止复制后单独修改。

协议包使用 SemVer，并遵守以下规则：

- 新增可选字段、可选 feature 或其他向后兼容变更提升 minor。
- 修改既有消息语义、新增必填字段、删除消息或其他不兼容变更提升 major。
- 建连握手交换协议版本和实际支持的 feature 集合；major 不同则拒绝连接并给出明确错误。
- 同一 major 内，接收方忽略未知字段和未知事件；未知命令必须返回“不支持”错误，不能静默成功。
- 调用方只能使用双方共同支持的 feature；版本相同不代表可以跳过 feature 协商。
- token 校验、消息大小限制、超时和重连错误在共享包中定义，双方不得自行放宽。

契约测试除验证当前 Dashboard 与当前扩展外，还要覆盖上一正式产品版本的组合、major 不匹配、feature 缺失、未知消息和超限消息。共享同一份代码不能替代跨版本兼容测试。

## 5. 模块与版本边界

### 5.1 发布组

不同模块保留独立发布节奏：

- Pi 核心包：继续使用 lockstep 版本。
- 扩展包：可以独立版本、独立 npm 发布。
- Dashboard：作为应用独立版本和构建。
- 产品栈：用一个产品版本和兼容清单绑定经过验证的组合。

核心发布脚本需要支持发布组白名单，不能通过简单地把扩展标为 `private` 来掩盖版本冲突。

### 5.2 产品版本清单

每个正式产品版本在 `releases/pitsien-v<version>.json` 保存一份清单，并随发布候选提交。Tag 之后不得修改；发现错误必须发布新版本，而不是原地替换。

清单至少记录：

```json
{
  "schemaVersion": 1,
  "product": "1.0.0",
  "officialPiBase": {
    "tag": "<上游 tag>",
    "commit": "<上游完整 commit>"
  },
  "runtime": "<定制运行时版本>",
  "dashboard": "<Dashboard 版本>",
  "extensions": {
    "pi-tsien-live-session": "<扩展准确版本>"
  },
  "protocol": "<协议 SemVer>",
  "node": "<已验证 Node.js 准确版本>",
  "packageManager": "<包管理器及准确版本>",
  "lockfileSha256": "<锁文件 SHA-256>",
  "platforms": ["<已验证的 os-arch>"]
}
```

产品源码 commit 由指向该清单的发布 Tag 和构建证明记录，不在清单中保存自身 commit，避免自引用。构建证明与 `pitsien-v<version>.sha256` 作为发布产物保存，记录源码 commit、构建环境、每个产物摘要和验证结果。

该清单是安装、兼容性检查、问题定位和回滚的依据，职责区分如下：

- `releases/pitsien-v<version>.json`：正式、不可变、随 Git 历史保存的产品组合。
- `stack.example.json`：本机安装选择模板，只说明如何指定产品版本或安装源。
- 本机 `stack.json`：安装器读取的本地选择，可包含安装目录等机器信息，不提交，也不能覆盖正式清单中的组件版本。
- 实际安装状态：由安装器写入版本化安装目录，`pitsien doctor` 将其与选定正式清单逐项比较。

### 5.3 工作区与根配置所有权

Node.js 包统一使用 npm workspaces，根 `package-lock.json` 是唯一 Node.js 锁文件。原有包级 TypeScript、测试和构建配置保留，只有安装与编排入口统一。iOS、Android 的原生依赖管理器及其锁文件继续保留，不由 npm 替代。

根 `package.json`、根锁文件、workspace 配置、产品脚本和 GitHub Actions 由产品集成负责。上游合并时不得直接采用上游根配置覆盖这些文件，也不得为了不解决冲突而删除上游依赖变更；必须在 `upstream/*` 分支中合并依赖并重新验证 hoist、peer 和可执行文件解析。

发布组件必须声明自己的直接依赖和 peer range，不依赖偶然的 hoist 结果。安装测试至少覆盖仓库开发模式和从发布产物安装两种模式。

## 6. 分支模型

### 6.1 长期分支

| 分支 | 用途 | 规则 |
| --- | --- | --- |
| `main` | 默认开发、日常集成、发布候选来源 | 保持可构建；小型完整改动可直接提交，大型工作使用短期分支 |
| `release` | 当前正式生产版本 | 只接收验证通过的 `main` 或 `hotfix/*`；严格保护 |
| `official_pi` | Pi 官方上游镜像 | 只同步官方历史，不包含产品代码 |

不设置永久 `dev` 和 `bug` 分支。`main` 承担日常开发主线的职责，`bugfix/*` 承担普通 Bug 工作。

现有 `tsien` 分支在迁移期间作为定制来源和回滚线；新模型验证稳定后再归档，不与 `main` 长期并行开发。

### 6.2 短期分支

| 分支模式 | 来源 | 去向 | 生命周期 |
| --- | --- | --- | --- |
| `feature/*` | `main` | `main` | 功能合入后删除 |
| `bugfix/*` | `main` | `main` | 修复合入后删除 |
| `hotfix/*` | 出问题的 release tag | `release` 和 `main` | 修复同步后删除 |
| `upstream/*` | `main` | `main` | 上游版本集成完成后删除 |

只有确实需要长期并行集成的项目才临时建立 `dev/<topic>`，例如 `dev/monorepo-migration`；完成后删除，不形成第二条永久开发主线。

## 7. 单人跨机器开发流程

### 7.1 开始工作

每台机器都开始于同一个远端状态：

```bash
git status
git fetch origin --prune
git switch main
git pull --ff-only
```

存在未提交工作时，先提交到当前任务分支或明确收尾，不在有在途修改的目录里切换任务。

新功能：

```bash
git switch -c feature/unified-agent-cli
```

普通 Bug：

```bash
git switch -c bugfix/live-session-reconnect
```

### 7.2 开发中

- 小步提交，不等待整个大功能完成后才提交。
- 换机器前将当前分支推送到 `origin`。
- 未完成任务允许明确的 WIP 提交，但不得合入 `main` 或 `release`。
- 不依赖网盘、目录复制或整个工作区同步交接源码。
- 个人分支整理提交需谨慎；不改写或强推 `main`、`release`、`official_pi`。

推送任务分支：

```bash
git push -u origin feature/unified-agent-cli
```

### 7.3 合入主线

合入前同步 `main`，并运行与改动范围匹配的检查。个人开发可以使用 PR 让 CI 执行检查，但不要求人工审批。允许小型完整改动直接提交到 `main`，但推送前仍须通过变更范围检查；PR 和合入发布候选必须通过必需 CI，不能以单人开发为由跳过。

```bash
git switch main
git pull --ff-only
git merge --no-ff feature/unified-agent-cli
git push origin main
```

随后删除本地和远端任务分支。若检查失败，只允许修复后推送，不把失败的 WIP 留在 `main`。

### 7.4 并行任务

同时处理功能和紧急修复时使用 `git worktree`，不要在同一运行目录频繁切换分支：

```bash
git worktree add ../pitsien-hotfix hotfix/session-crash
```

开发 checkout 与实际安装/运行目录分离，例如：

```text
~/src/pitsien          # 开发
~/pi-stack/pitsien     # 安装和运行
```

## 8. 发布流程

### 8.1 正常发布

发布路径：

```text
feature/* 或 bugfix/* → main → 发布候选提交
→ 构建一次并完整验证 → release/tag → 发布同一份已验证产物
```

发布候选必须包含 CHANGELOG、正式产品清单和回滚说明。候选构建至少执行：

1. 分层类型检查和 lint。
2. 各包测试及跨层集成测试。
3. Pi 定制 API 存在性检查。
4. Dashboard、扩展和共享协议的当前及跨版本契约测试。
5. 扩展 peer 版本与运行时兼容性检查。
6. 干净机器安装、上一版本升级、现有安装切换和回滚测试。
7. 终端 CLI、RPC、Dashboard 的端到端验证。
8. 核对清单、lockfile、构建证明、产物校验和及回滚材料。

验证通过后快进 `release`，Tag 必须指向通过验证的同一源码 commit：

```bash
git switch release
git pull --ff-only
git merge --ff-only main
git tag -a pitsien-v1.0.0 -m "Release pitsien v1.0.0"
git push origin release pitsien-v1.0.0
```

Tag 流水线校验候选构建证明中的源码 commit 和产物摘要，然后提升并发布该产物，**不得从 Tag 重新构建另一份二进制代替已验证产物**。这里的“可复现”首先指同一发布 commit、清单和产物能够重复安装与验证；若未来要求 bit-for-bit 可复现构建，再单独固定构建镜像、时间戳和打包工具链。

发布按“核心依赖包 → 扩展 → Dashboard/运行时 → 产品清单与安装器”的依赖顺序执行。产品清单和 latest 通道最后更新，不能提前指向未发布成功的组件。发布脚本必须幂等，可查询每一步状态，并能在部分组件已发布后继续或按预案回滚；不得简单重跑导致重复上传。

使用 `pitsien-v*` 前缀，避免与 Pi 上游的 `v*` tag 和工作流混淆。GitHub Actions 必须显式区分核心、扩展、Dashboard 和产品栈发布，不允许一个宽泛 tag 同时触发多条不相关流水线。历史 Tag 不得触发任何产品发布。

### 8.2 紧急修复

从实际出问题的发布 tag 创建：

```bash
git switch -c hotfix/live-session-crash pitsien-v1.0.0
```

修复顺序：

1. 添加回归测试，确认其在修复前失败、修复后通过。
2. 检查 `release` 仍指向预期发布基线；若已有其他 hotfix，先合并并验证实际组合。
3. 合入 `release`，按正常发布的构建与产物提升规则发布 `pitsien-v1.0.1`。
4. 将同一修复合入 `main`，可以使用 cherry-pick，但必须保留回归测试并再次验证。
5. 分别验证 `release` 和 `main`，确认下一正常版本仍包含修复。
6. 删除 `hotfix/*`。

### 8.3 多版本支持

当前不维护多条长期 release 线。将来需要同时支持多个正式版本时，再引入 `release/1.x` 等短期维护分支。

## 9. 官方 Pi 上游同步

`official_pi` 保留官方完整 Git 历史，不作为复制源码的孤立分支。初始建立：

```bash
git remote add upstream https://github.com/earendil-works/pi.git
git fetch upstream
git branch official_pi upstream/main
git branch -u upstream/main official_pi
```

例行同步：

```bash
git switch official_pi
git pull --ff-only upstream main
git push origin official_pi
```

然后独立集成本次上游更新：

```bash
git switch main
git pull --ff-only
git switch -c upstream/pi-<版本>
git merge official_pi
```

解决冲突并运行完整验证后合入 `main`。`official_pi` 永远不承接冲突解决或产品修改。

按官方正式版本或固定周期同步，不追随每个上游提交。每次集成都记录上游基线和保留的定制 API。

正式迁移前必须在临时克隆中演练一次最新上游合并，记录实际冲突文件、根配置处理方式和验证命令。若核心路径、workspace 或根 CI 的冲突超出预期，先调整目录与所有权设计，再开始正式搬迁。

## 10. 统一工程入口

目标是提供一致的命令层，实际名称可在实施时确定：

```bash
pitsien agent          # 终端 Agent，保留现有 pi 使用方式
pitsien dashboard      # 启动 Dashboard
pitsien doctor         # 版本、扩展、协议、路径和运行状态检查
pitsien update         # 按产品版本清单更新
pitsien dev            # 本地开发模式
```

`pitsien doctor` 至少检查：

- 当前安装与选定正式产品清单、源码 commit 和产物摘要是否一致。
- Node.js、包管理器和锁文件版本。
- Dashboard 使用的 Pi 可执行文件及定制 API。
- 扩展 peer range 和实际加载路径。
- 共享协议版本、握手结果与 feature 集合。
- 是否存在重复扩展加载、配置双写或锁外修改。
- 数据目录、配置 schema 版本和环境变量加载顺序。
- 当前与上一安装是否都存在，以及回滚入口是否可用。

检查结果使用非零退出码表示不兼容或不可运行，并输出机器可读报告，供升级预检和 CI 留存。`pi` 命令继续保留，不因统一入口而破坏现有习惯。

## 11. 迁移计划

各阶段按顺序执行。上一阶段的退出条件未满足时，不通过同时修改功能来“顺带完成”下一阶段；所有验收命令和报告保存在 CI 或迁移证据目录中。

### 阶段 0：保存并验证基线

实施内容：

- 保存三个仓库的 remote、默认分支、所有分支和 Tag 清单，以及包含未跟踪文件的工作区状态。
- 为三个仓库生成 Git bundle；未提交且需要保留的修改另存补丁，不能指望 bundle 保存工作区。
- 记录当前实际安装版本、命令和符号链接、扩展配置、数据目录、运行进程及可复现回滚命令。
- 确认各仓当前权威目录，排除旧备份和符号链接造成的误判。
- 在 `docs/MIGRATION_BASELINE.md` 记录来源 commit、旧测试命令、Tag 映射和恢复方法。

退出条件：在临时目录从 bundle 恢复三个来源仓库并核对 commit；在隔离环境执行一次旧安装回滚演练。恢复失败或有未保存修改时，不开始搬迁。

### 阶段 1：建立 Monorepo 骨架

历史迁入默认使用 `git subtree`：以 pitsien 现有历史为基座，将 `pi-tsien-extension` 迁入 `extensions/`，将 `pi-dashboard` 迁入 `apps/dashboard/`。先在临时克隆完成全流程演练，再对正式仓库执行；不得用复制工作区文件冒充保留历史。

- 来源仓库按完整分支或明确指定的发布分支迁入，记录来源 commit 和目标前缀。
- 历史 Tag 使用 `legacy/<repository>/<original-tag>` 命名空间保存，建立原 Tag 到新 Tag 的映射；Pi 上游 `v*` 保持原义，产品只识别 `pitsien-v*`。
- `main` 承接当前定制主线；首个通过验证的候选才建立或推进 `release`；`official_pi` 只跟踪上游。
- 原 `tsien` 分支仅作为迁移来源和回滚线，迁移稳定后归档，不继续平行开发。
- 第一轮只调整目录、workspace、安装和启动路径，不改变功能。
- 保留旧构建和测试命令作为迁移期验收基线。

退出条件：

- `git log -- <对应目录>` 能追溯三个项目的来源历史，Tag 映射无冲突，历史 Tag 不触发发布。
- 旧构建、测试和 CLI/RPC/Dashboard 冒烟测试全部通过。
- 在临时克隆完成最新上游合并演练，根配置冲突已有明确处理记录。
- 从干净 checkout 安装后，不依赖三个旧仓库的目录或本机绝对路径。

### 阶段 2：消除跨仓重复契约

- 抽取 Live Session 和 Extension Bridge 共享协议包。
- 统一协议 SemVer、握手、消息限制、错误码和 feature 名单。
- 添加当前版本及上一正式产品版本的 Dashboard/Extension 契约测试。
- 移除宿主对本机扩展目录的绝对路径依赖。

退出条件：仓库中不存在第二份协议权威定义；协议不兼容组合会明确失败；契约测试和重连测试通过；改变安装根目录后仍能运行。

### 阶段 3：统一开发、检查和安装

- 统一 npm workspaces 和依赖安装入口，保留各模块独立 TypeScript/测试配置。
- 明确 workspace hoist 后的 Pi、`.bin`、扩展和 peer 依赖路径解析。
- 收敛安装与更新脚本，实现版本化安装、原子切换和回滚。
- 将 CLI 与 Dashboard 的扩展配置写入统一到同一同步服务。
- 增加 `pitsien doctor`、机器可读诊断报告和兼容性检查。

退出条件：干净安装、上一版本升级、配置并发/中断测试、真实安装路径检查和回滚演练通过；安装失败不破坏当前可用版本。

### 阶段 4：发布流水线和切换

- 建立发布组和 `pitsien-v*` Tag 规则，确认上游及历史 Tag 不触发发布。
- 自动生成产品版本清单、候选构建证明、校验和和回滚材料。
- 验证构建一次、验证后提升同一产物的发布路径。
- 演练正常发布、紧急修复、部分发布失败后的恢复，以及线上安装回滚。

退出条件：至少完成一次正常发布和一次 hotfix 全流程演练，所有产物及证据可追溯。确认旧仓库没有未迁入分支或 Tag、旧安装已有迁移或保留方案后，才将旧仓库设为只读归档；归档不等于删除 remote 或备份。

## 12. 主要风险与控制措施

| 风险 | 控制措施 |
| --- | --- |
| 上游 merge 与 Monorepo 根配置频繁冲突 | 保持核心路径稳定；产品新增代码放在独立目录；根配置归产品集成所有；迁移前演练上游合并 |
| 历史或 Tag 在迁入时丢失、冲突 | 使用 subtree 和来源映射；旧 Tag 加命名空间；阶段 0/1 执行恢复与历史核对 |
| 单一 lockfile/hoisting 改变模块解析 | 明确各包依赖边界；检查 `.bin/pi`、扩展路径和 peer 依赖；执行真实安装测试 |
| 三套工具链被粗暴合并 | 保留模块级 tsconfig、Vitest 和构建配置，只统一编排入口 |
| 多包版本被核心 lockstep 发布脚本阻断 | 引入明确发布组，不全局强绑版本 |
| Tag 误触发多条发布流水线 | 使用产品前缀和显式工作流过滤；历史 Tag 不触发发布 |
| Tag 后重建导致发布物不等于验证物 | 候选只构建一次；Tag 校验摘要并提升同一产物 |
| 部分发布成功导致组合不可用 | 按依赖顺序发布；产品清单最后更新；发布幂等并提供恢复路径 |
| 配置被两处写入并互相覆盖 | 同步服务独占写入；跨进程锁、原子替换、备份和一致性测试 |
| 协议单源但跨版本不兼容 | SemVer、feature 协商和上一正式版本契约测试 |
| 升级破坏当前安装或数据 | 版本化目录、原子切换、迁移前备份、健康检查和回滚演练 |
| 跨机器丢失在途工作 | 任务分支及时 push；开发目录和运行目录分离；禁止依赖本机未提交状态 |
| 合并源码后误合并进程 | 保留 RPC、子进程和 Unix Socket 边界及故障隔离测试 |

## 13. 验收标准与证据

以下命令是统一工程入口的目标接口；实施时参数可以调整，但必须同步更新本文和脚本帮助。每项验收都要保存命令、环境、退出码和机器可读报告，不能只以“本地试过”为准。验证报告放在 CI artifacts 或 `artifacts/verification/<product-version>/`，运行产物不提交仓库。

| 验收目标 | 可执行验证与通过条件 |
| --- | --- |
| 单仓干净安装 | 在不含旧仓库和全局缓存依赖的干净环境运行 `scripts/bootstrap`；CLI、RPC、Dashboard 冒烟测试通过，退出码为 0 |
| 跨机器接续 | 在另一 checkout 获取远端任务分支，运行 `scripts/check --changed`；不依赖来源机器的未提交文件和绝对路径 |
| 统一检查与诊断 | `scripts/check --all` 完成约定检查；`pitsien doctor` 输出机器可读报告，对损坏安装返回非零退出码 |
| 产品组合可追溯 | `pitsien doctor --product <version>` 将实际安装逐项对比 `releases/pitsien-v<version>.json`，版本或摘要不匹配即失败 |
| 上游独立同步 | 在演练分支合入指定上游 Tag；`official_pi` 无产品提交，定制 API 检查和全量测试通过 |
| 发布可追溯 | 每个 `release` 节点都有 `pitsien-v*` Tag、不可变清单、候选构建证明、产物校验和及回滚说明；Tag commit 与构建证明一致 |
| 发布物与验证物一致 | 比较候选和正式发布产物的 SHA-256；必须相同，Tag 阶段不得重新构建替代 |
| hotfix 双向合入 | 从实际发布 Tag 创建 hotfix，回归测试先在旧代码失败；发布后分别验证 `release` 和 `main` 均含修复 |
| 协议唯一且兼容 | 检查协议定义无副本；当前及上一正式版本契约测试通过，不兼容 major 和缺失 feature 明确失败 |
| 配置单写可靠 | 并发、崩溃、无效配置和锁外修改测试通过；无丢失更新，备份可恢复 |
| 升级与回滚安全 | 从上一正式版本升级并验证数据；切回旧版本后 CLI/RPC/Dashboard 可用，必要时能从快照恢复数据 |
| 运行时行为不回归 | 会话进程隔离、独立 abort/回收、Unix Socket 重连和现有 CLI/RPC/Dashboard 端到端测试通过 |

最终切换还必须满足：旧安装回滚入口保留，旧仓库历史和 Tag 完整，正常发布与 hotfix 演练均成功。任何一项失败都阻止旧仓库归档和旧安装流程下线。

## 14. 安装切换、升级与回滚

### 14.1 版本化安装布局

开发 checkout 与实际安装分离。运行安装采用版本化目录和单一当前入口，目标布局为：

```text
~/pi-stack/pitsien/
├── releases/
│   ├── <previous-version>/     # 上一可用版本，含实际安装清单
│   └── <current-version>/
├── current -> releases/<current-version>/
└── shared/                     # 按既有约定保存配置和数据，不随切换删除
```

`pi`、`pitsien` 和 Dashboard 服务只引用 `current` 或受控命令链接，不直接写死某个开发 checkout。至少保留上一已验证版本；磁盘清理由单独命令执行，不能在升级过程中自动删除唯一回滚版本。

### 14.2 升级顺序

1. 运行 `pitsien doctor` 和目标版本预检，核对平台、Node.js、协议、扩展及磁盘空间。
2. 记录当前版本和实际安装清单，优雅停止或排空会话及 Dashboard，禁止升级中继续写配置。
3. 备份扩展配置、共享数据和 schema 信息，验证备份可读。
4. 将目标版本安装到新的版本化目录，从发布校验和验证产物；不覆盖当前版本。
5. 执行配置或数据迁移，先写新版本所需副本或兼容结构，并记录迁移结果。
6. 原子切换 `current`，重启服务，执行 CLI、RPC、Dashboard、扩展握手和数据读取冒烟测试。
7. 健康检查通过后才将目标版本标记为可用；失败则切回旧入口并按数据兼容性方案恢复。

切换前失败不影响当前版本。切换后失败必须显示当前入口、失败步骤和可执行的回滚命令，不能只留下升级日志。

### 14.3 数据迁移与回滚约束

每个配置或数据 schema 变更都要声明旧版本是否可直接读取。优先使用向后兼容的扩展式迁移，使代码回滚无需降级数据。

若迁移不可逆，必须在发布回滚说明中明确标注，并在切换前创建一致快照；回滚时停止写入方，恢复代码入口和数据快照后再启动。不得出现只恢复旧代码、却让旧代码直接读取未知新格式的情况。升级与回滚测试必须使用上一正式版本的真实迁移样本，而非只测试空数据目录。

## 15. 非目标

本设计不包括：

- 将所有功能合并为一个进程。
- 为单人开发引入完整 Git Flow 和永久 `dev`/`bug` 分支。
- 强制所有包统一版本或统一发布。
- 为了统一技术栈而一次性重写 Dashboard、移动端或所有扩展。
- 将本机凭证、运行数据、配置或安装绝对路径提交到仓库。
