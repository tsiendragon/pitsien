# Pitsien 统一配置：本机迁移预览

## 范围

本轮只读盘点，未创建用户配置、改动服务或切换安装。保持 `~/pi-stack/pitsien` 不变。以下目标布局是提案，并非当前版本已支持的配置格式。

| 当前来源 | 拟迁移到 `~/.config/pitsien/config.json` | 本机预览 |
| --- | --- | --- |
| `~/.pi/agent/settings.json` | `pi` | 默认模型、提供商、思考强度及模型覆盖、模型列表、压缩设置、主题、扩展和包。`lastChangelogVersion` 是运行状态，不当作用户配置导入。 |
| `~/.pi/dashboard.json` | `dashboard` | 当前只有 `liveSessions`。保留现有会话发现及启动行为；`liveSessions.launch` 含启动命令、参数和要清除的环境变量名，导入时应先核对，不自动重写命令。 |
| `~/.pi/agent/models.json` | 首版暂留原处 | 有 5 个提供商，其中 3 个有 `apiKey` 字段（不判断是明文还是引用）。模型定义和凭据拆分前，不整份复制或双写。 |
| `~/.pi/agent/auth.json`、设备配对、会话记录 | 不导入 | 凭据和数据由原有存储继续管理，不复制到普通配置。 |
| 各项目的 `.pi/settings.json` | 不导入 | 保留为可选项目覆盖；仅核对了当前仓库，这里不存在该文件。 |

目标文件尚不存在，因而没有新旧文件覆盖冲突；Pi 与 Dashboard 字段放在独立段落，不做同名字段合并。端口和监听地址目前由部署决定：首轮保持 `127.0.0.1:7777`，不迁移 systemd、Caddy 或手机配对配置。旧 Dashboard 仍在线，不能在它还写旧文件时假定所有修改已经统一。

## 实施和验收顺序

1. 定义统一文件及共享读写接口。Pi 和 Dashboard 都应只更新自己的段落，避免两个进程同时保存时覆盖对方；保留项目覆盖优先级。
2. 实现只读预览和显式导入：默认不改旧文件；目标已存在时不覆盖并报告冲突；输出不含凭据或启动参数值。用测试样本验收，不拿本机数据试写。
3. 用隔离配置验证 CLI 和合并版 Dashboard：网页修改默认模型后，新 CLI 会话读取同一值；反向修改可见；项目覆盖不变；同时保存不同段落不丢数据。正式导入和 Dashboard 切换另做；切换后用手机验证实时连接及历史会话恢复。

## 实施状态

工作流 `work_1fefd95746ac804c` 已结束，交付未验收。共享存储、迁移和接线有初稿，交接见 `.artifacts/pitsien-config-stage1/PARTIAL.md` 和 `.artifacts/pitsien-config-stage2/PARTIAL.md`。子进程夹具和同步锁 lint 已修复；CLI/共享存储相关 35 项通过，见 `.artifacts/pitsien-config-stage1/CHECK_HANDOFF.md`。Dashboard 35 项及前后端类型检查通过，仓库配置读改写已纳入共享锁，见 `.artifacts/pitsien-config-stage2/DASHBOARD_HANDOFF.md`。完整检查与发布包构建通过，但独立复核未通过，详见 `.artifacts/pitsien-config-stage2/RELEASE_REVIEW.md`。修复工作流 `work_c95eab1f14e42e79` 的独立复核因预算中止。源码层独立复测通过（核心 39、Dashboard 77）。复核重试 `work_e69882012b57b20d` 验证前四项和完整检查通过，但实际打包版 Pi 与独立写入者并发时丢失设置，禁止部署。见 `.artifacts/pitsien-config-stage2/BLOCKERS_REVIEW.md`；最后阻塞项已由 `work_70e590d07a1f4bc8` 修复并独立验收。新打包 Pi 的真实安装与卸载保留并发写入，最终 `npm run check` 通过，见 `.artifacts/pitsien-config-stage2/LOCK_FIX_REVIEW.md`。代码验收完成，生产迁移仍未执行。未创建正式配置、安装或切换服务。

## 本机切换准备

只读导入预览确认目标不存在、可以导入。已备份旧 Pi 设置与 Dashboard 配置（目录 `~/.pi/pitsien-pre-switch.9TLD6xmE`，文件权限 0600，逐字节核对），未复制任何凭据文件。独立发布候选准备：`work_eae22ea83335b3b5`；候选验证证据将写到 `.artifacts/pitsien-config-stage2/STAGING_HANDOFF.md`。当前运行版本、配置和 Dashboard 服务未切换。正式切换前应重新核对旧配置是否有更新、检查会话启动命令并安排维护窗口。

## Node 22 候选验收（通过）

按用户决定用 Node 22.22.1 构建，未安装新 Node。候选根目录 `~/.local/share/pitsien-staging/node22-8tYPym`，清单记录 `node=22.22.1`，`--no-switch` 安装成功，候选前缀无 `current`/`stack.json`。已通过：CLI 版本/帮助/模型列表与 faux provider 打印、Dashboard 环回健康检查与页面、鉴权后的统一配置读取、优雅退出（SIGTERM 退出码 0）、真实扩展安装/卸载并保留并发写入字段、核心 99/99、发布 35 通过 + 2 个预期跳过、隔离安装回归 18/18。完整 `npm run check` 仍有 4 项组件失败，在未改动的 `bdff9a2f3` 基线同环境复现，非本次回归。证据：`.artifacts/pitsien-config-stage2/NODE22_HANDOFF.md`。

正式安装目录、`current`、systemd、Caddy、真实 `~/.pi` 与 7777 端口均未改变。

### 迁移执行记录

切换前复核：旧 `settings.json`、`dashboard.json` 与备份（`~/.pi/pitsien-pre-switch.9TLD6xmE`）逐字节一致；线上仍为 `1.7.0-tsien.1`；候选清单记录 `node=22.22.1`。

第一步（安装到正式目录但不切换）：`work_78c9e9a3c8330821`，使用已验证清单、`--no-switch`，不导入配置、不重启服务。

第二步（导入配置 + 切换 `current`）：`work_1fb06d4e3dc2f649`。切换到候选前会把已安装的 `.2` 目录暂移，用标准安装器重新安装并切换，不使用 `--force`；旧 `1.7.0-tsien.1` 保留用于回滚。本步仍不重启服务。

后续步骤：导入统一配置 → 切换到 `1.7.0-tsien.2` → 改 systemd 启动入口 → 手机验收；失败则回滚到 `1.7.0-tsien.1`。

## 复核（只显示顶层字段名，不打印值）

```sh
node -e 'const fs=require("node:fs"),p=require("node:path"),h=require("node:os").homedir();for(const f of [".pi/agent/settings.json",".pi/dashboard.json"]){console.log(f,Object.keys(JSON.parse(fs.readFileSync(p.join(h,f),"utf8"))).sort().join(", "));}'
systemctl show pi-dashboard -p FragmentPath -p MainPID -p KillMode
ss -ltnp | grep ':7777'
```
