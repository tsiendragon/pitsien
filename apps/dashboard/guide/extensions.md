# ② pi-tsien-extension 扩展集合

> 一组面向 Pi 的 TypeScript 扩展（sidebar / schedule / subagent / live session / 后台命令 /
> goal / memory / git-graph / code-mode …）。dashboard 的 live session、Workbench、Extensions 页
> 都靠它提供的钩子和工具。

- 仓库：`github.com/tsiendragon/pi-tsien-extension`
- 本机参考位置：`<extension-checkout>`（由安装者选择，不依赖固定用户名或目录）
- 上游参考：`github.com/earendil-works/pi-mono`

---

## 1. 仓库结构（已重构，务必注意）

**不再是散落的 `extensions/*.ts`，而是 npm workspaces 单仓：**

```
pi-tsien-extension/
├── package.json            # 根 = 「伞形包」，pi.extensions 显式列出 25 个扩展入口
├── packages/               # 26 个独立包（一功能一包）
│   ├── pi-tsien-shared/         # 共享库（被其它包 import，本身不是扩展入口）
│   ├── pi-tsien-web-tools/      # 自研 WebSearch / WebFetch
│   ├── pi-tsien-live-session/   # dashboard live session
│   └── …                         # 共 26 个
├── config/
│   ├── extensions.standalone.json   # 独立安装的装载清单（25 packages + 25 extensions）
│   └── examples/                    # 各扩展的配置模板
├── scripts/pi-extension-sync.mjs    # 把清单同步进 Pi 的 settings.json
└── vendor/                          # 打补丁的第三方副本（回滚路径）
```

- Pi 直接加载各包的 TS 入口（根 `package.json` 的 `pi.extensions`，多数是 `src/index.ts`），**无需预编译**。
- 包之间用普通 semver 互相依赖，经 npm workspaces 链接进根 `node_modules`，跨包引用写包名。
- `pi-tsien-live-session` 源码新增 `sudo_exec` / `sudo_approval` 时，需要 Dashboard 与 Android 5.10+ 同步更新；旧 npm 包不会自动具备该能力。当前 `sudo_exec` 必须带 `reason`，并在授权前校验字段/文件路径；Android 5.27 可自动取消一次缺少说明的旧请求。若工具列表里没有必填 `reason` 或一直提示“缺少执行说明”，说明仍加载旧工具/旧请求；更新源码后由用户 `/reload`，再让 agent 使用完整参数重新申请，不能只覆盖安装 APK。密码只走专用授权通道，部署要求与安全边界见 [dashboard.md 的 sudo 单次授权](dashboard.md#sudo-单次授权android-510-起)。无需改宿主、sudoers 或以 root 运行服务。
- 同一版本起 `pi-tsien-live-session` 提供 `input_queue` capability 与 `get_queue` / `cancel_queue_item` 命令：Android 5.39+ 在输入框上方显示排队条并支持逐条撤回。撤回只对「扩展还没交给 Pi」的消息生效；已开始执行的一条会返回 `queue_item_active`，不会重试或伪造成功。旧扩展没有该 capability 时客户端自动隐藏排队条。

---

## 2. 三种安装方式

### 2.1 从 npm（推荐，单包或少量）

```bash
pi install npm:pi-tsien-web-tools        # 单个扩展
pi install npm:pi-tsien-live-session     # 依赖 pi-tsien-shared 会自动一起装
pi list                                  # 确认
```

**`npm:` 前缀不能省**（裸名字会被 pi 当作本地路径，报 `Path does not exist`）。
装完落在 `~/.pi/agent/npm/node_modules/`，`settings.json` 记的是 `"npm:pi-tsien-xxx"`。

### 2.2 从 GitHub 一条命令装齐（含未发布到 npm 的）

仓库根是伞形包，`pi.extensions` 列了全部 25 个入口，所以直接装仓库根即可：

```bash
pi install git:github.com/tsiendragon/pi-tsien-extension
```

pi 会 clone 并自动 `npm install --omit=dev`；`workspaces: ["packages/*"]` 把 26 个包链接到同一
`node_modules`。**注意 `git:` 源只支持仓库根**（无子目录语法）。

### 2.3 从本地路径（要改代码，或装未发布的单包）

```bash
git clone https://github.com/tsiendragon/pi-tsien-extension.git
cd pi-tsien-extension && npm install        # 必须在仓库根先装，否则跨包 import 解析不了
pi install /abs/path/to/pi-tsien-extension/packages/pi-tsien-memory
```

---

## 3. npm 发布状态（2026-09-26 实测）

26 个包中 **10 个已发布**到公共 npm（版本 `0.1.0`）：

`pi-tsien-shared`、`pi-tsien-auto-compact`、`pi-tsien-capability`、`pi-tsien-code-mode`、
`pi-tsien-compact-continue`、`pi-tsien-context-powerline`、`pi-tsien-default-system-prompt`、
`pi-tsien-git-graph`、`pi-tsien-goal`、`pi-tsien-live-session`

其余 **16 个尚未发布**（首次批量发布撞 npm 账号级 429 限流，后续补发）：
`pi-tsien-web-tools`、`pi-tsien-memory`、`pi-tsien-metrics-sidebar`、`pi-tsien-observation-pack`、
`pi-tsien-prompt-inspector`、`pi-tsien-rtk-fork`、`pi-tsien-running-commands`、`pi-tsien-schedule`、
`pi-tsien-session-aliases`、`pi-tsien-session-ui-fork`、`pi-tsien-sidebar`、`pi-tsien-side-chat`、
`pi-tsien-subagent-workbench`、`pi-tsien-thinking-level`、`pi-tsien-trajectory-recorder`、
`pi-tsien-usage-analytics`

> 因此**要装齐 25 个扩展，优先用 §2.2 的 git 伞形包**；只挑已发布的几个才用 §2.1 的 npm。
>
> 上面的口径是 2026-09-26 快照。之后新增的 `pi-tsien-big-path-guard`（拦 `/mnt` 大目录上的无界
> 递归遍历，防命令行挂到超时）不在该统计里，也尚未发布 npm；`config/extensions.standalone.json`
> 同样仍是 25 个包。

（发布方补发未上架的包：`npm run publish:packages`，断点续发，已发布的自动跳过。）

---

## 4. standalone 配置与同步器

独立（不接任何外部市场包）安装用的最小清单是 `config/extensions.standalone.json`：
当前是 **25 个 package + 25 条 extension 装载项**（包含 `pi-tsien-web-tools`；
共享库 `pi-tsien-shared` 作为依赖自动带入，不单独列）。它**不含**任何第三方/内部市场来源。

```bash
node scripts/pi-extension-sync.mjs --config config/extensions.standalone.json            # 预览
node scripts/pi-extension-sync.mjs --config config/extensions.standalone.json --apply    # 应用
```

- 同步器把有序的 `packages` / `extensions` 写进 Pi 的 `~/.pi/agent/settings.json`。
- **严格模式**：不在清单里的 package/extension 会被移除；`<agent>/extensions/*.ts` 下未托管的散文件
  会被移入 `extension-quarantine/`。原 `settings.json` 备份到 `<agent>/extension-sync-backups/<时间戳>/`。
- 默认读 `~/.pi/agent`；换 agent 目录或隔离测试时必须显式 `--agent-dir <path>`，否则会读错配置。

`pi-dashboard` 的一键安装脚本会自动应用这份配置（见 `scripts/install-standalone.sh`）。

---

## 5. 占磁盘的扩展（可选安装）

下面几个会**持续在本地写数据**，长期使用会累积占用磁盘。装之前请确认是否都需要；不要的就别装
（或从装载清单里去掉）。

| 扩展 | 写什么 | 默认位置 | 关掉方式 |
|---|---|---|---|
| `pi-tsien-trajectory-recorder` | agent 轨迹 + 紧凑计时账本（dashboard 时间分析用） | `<agent dir>/pi-traces`、`<agent dir>/pi-timing` | 从 `config/extensions.standalone.json` 的 `loadOrder` 删掉该行再 `--apply` |
| `pi-tsien-observation-pack` | 超大工具结果归档（**默认关闭**，需配置启用） | `<agent dir>/archiv` | 保持默认关闭，或同上 |
| `pi-tsien-memory` | 本地长期记忆（SQLite/FTS5） | `~/.pi/tsien-memory/` | 同上 |
| `pi-tsien-usage-analytics` | 工具/技能使用频率统计 | `<agent dir>/usage-analytics.json` | 同上 |

- 默认位置都在 `<agent dir>/...`（`~/.pi/agent/...`），可用 `PI_TRACE_DIR` / `PI_TIMING_DIR` /
  `PI_OBSERVATION_DIR` 改到别处。
- 同步器是**严格模式**：从 `loadOrder` 删掉一行再 `--apply`，它就会从 Pi 设置里移除（不删代码）。

---

## 6. 避免重复加载

如果机器上仍有旧的独立副本，先停用，否则会同时加载两份、命令显示成 `/git-graph:1`、`/git-graph:2`：

```text
~/.pi/agent/extensions/git-graph.ts
~/.pi/agent/extensions/subagent-sidebar.ts
~/.pi/agent/extensions/context-powerline.ts
```

本仓库不会自动修改或删除其他全局 extension。

---

## 7. 在 dashboard 里管理（推荐）

打开 `http://<host>:7777/extensions`（见 `guide/extensions-page.md`）：可查看装载事实、启停、排序、
从 npm registry / 包名 / 本地路径 / git URL 安装、看审计与回滚。

两个前提：
1. **写操作需先在浏览器认证一次**（dashboard 默认监听 `0.0.0.0` 且只读开放）：粘贴启动日志里的令牌即可。
2. 每次写前自动备份 `settings.json` 到 `<agent>/backups/settings-<时间>.json`，审计写在
   `<agent>/extension-audit.jsonl`。

---

## 8. 验证

1. `pi list` 能看到已装条目
2. 终端 `pi` 里 `/sidebar`、`/effort`、`/schedule`、`/btw` 等命令存在
3. `node scripts/pi-extension-sync.mjs` 再次运行输出 `Pi extensions already match the ordered user config.`
4. dashboard `/extensions` 页面条目数与 `settings.json` 一致，无 `drift`
5. 升级 `pi-tsien-live-session` 后，live 会话页顶部出现「◲ 上下文」按钮（bridge 声明 `context_view` 能力）。已经跑着的 Pi 会话需要重载才会认新命令：开着旧版的会话看不到这个按钮，强行请求会得到明确的 `unsupported_command`，而不是静默失败。

外部用户视角的完整步骤与踩坑：扩展仓库 `pi-tsien-extension/docs/quickstart.md`。

---

## 9. 生效条件与 dashboard 功能的依赖

**扩展代码在 Pi 进程启动时加载。** 所以：

- 新装或更新扩展后，只有**新启动的** Pi 进程用新代码；已经跑着的会话（dashboard 每个 slot 都是一个
  `pi --mode rpc` 子进程）需要重启该会话，或在 Pi 里 `/reload`。
- 在 dashboard 的 `/extensions` 页启停、排序、安装后同理：同步器只改 `settings.json`，已加载的
  进程不会热替换。
- dashboard 自己不用重启也能读到扩展新写的数据（例如记忆库）：它直接读这些文件，不加载扩展代码。

缺哪个扩展，dashboard 上对应功能会怎样：

| dashboard 功能 | 需要的扩展包 | 缺了 / 版本不匹配时 |
|---|---|---|
| `/live-sessions` 接管、会话树、分叉、reload；会话页顶部「◲ 上下文」 | `pi-tsien-live-session`（还要求 fork 版 pi 的 `extension_ui`） | 无法远程接管，指令返回 `unsupported_command`；官方 pi 上直接断桥 |
| Workbench 子 Agent 与 Workflow 面板 | `pi-tsien-subagent-workbench`（全屏布局还要求 fork pi 的 `aboveStatus` / `fullscreen`） | 面板没有内容，或降级成非全屏 |
| `run_code` / Code Mode | `pi-tsien-code-mode`（还要求 fork pi 的 `executeTool`） | 报 `Code Mode requires a Pi runtime with executeTool support` |
| Background commands 面板与会话命令条 | `pi-tsien-running-commands` | 面板空，`background_command_*` 工具不存在 |
| `/memory` 记忆页 | `pi-tsien-memory`（包版本 `0.1.0` 起具备页面上用到的表；库在 `~/.pi/tsien-memory/memory.db`） | 页面提示「没有找到记忆数据库」或「结构无法识别」，不是页面 bug |
| 成本 / 耗时与轨迹分析 | `pi-tsien-trajectory-recorder`、`pi-tsien-usage-analytics` | 对应图表无数据 |
| Jobs 定时任务 | `pi-tsien-schedule` | 页面用不了 |
| 工具结果过滤与 digest | `pi-tsien-rtk-fork`（`tool_result` 钩子的唯一入口） | 过滤不生效，行为等同于不改写 |

版本口径：扩展伞形包当前 `0.1.0`（tag `v0.1.0`）。dashboard **不锁扩展版本**——它不 import 扩展代码，
只在运行时用 `PI_SCRIPT` 起 `pi` 子进程，所以版本不一致不会在安装阶段报错，只在功能上暴露。
排错先看 `pi list` 与 dashboard `/extensions` 页的装载事实。
