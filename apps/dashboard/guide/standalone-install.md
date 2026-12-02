# 独立安装指南（pi-dashboard + 配套扩展）

目标：在**一台干净的机器**上装出一套可用的 pi coding agent Web 工作台，只包含公共的通用能力，
不引入任何组织内部/专有市场内容（业务插件、规则、技能）。

适用对象：想自己搭一套、或给外部同事/朋友一份可复现安装步骤的人。

---

## 1. 这套系统由什么组成

| 组件 | 作用 | 来源 |
|---|---|---|
| **pi CLI（补丁构建）** | agent 运行时，负责模型调用、会话、工具；dashboard 的 live session / `run_code` / 子 Agent 原生全屏依赖本 fork 的扩展 API | `github.com/tsiendragon/pitsien` 的 GitHub Release 资产（11 个 tgz，默认 `v1.6.1-tsien.1`；资产名带构建 hash） |
| **dashboard** | Web/iOS 前端 + 后端，管理多会话、文件、终端 | 本仓库 `apps/dashboard`（`github.com/tsiendragon/pitsien`） |
| **pi-tsien-extension** | 一批配套 Pi 扩展（sidebar / schedule / subagent / live session / 后台命令 / goal / memory / git-graph …） | `github.com/tsiendragon/pi-tsien-extension` |
| **pi-web-tools** | 网页抓取工具扩展，已 vendored 在 pi-tsien-extension 内 | 同上 `vendor/pi-web-tools` |

**不包含**：任何组织内部/专有市场的包及其插件、规则、技能（默认都不装）。

> 装完之后的**日常更新**（多台机器、各自选扩展/版本）见 [stack-update.md](stack-update.md) 与 `scripts/stack-update.sh`。

> **为什么不用官方 npm 版 pi**：官方 `@earendil-works/pi-coding-agent`（至少到 `0.87.1`）缺少
> `executeTool`、`extension_ui` / `respondExtensionUi` / `extension_ui_notify`、`aboveStatus`、
> `fullscreen` 这些扩展 API。用官方版时 `run_code` 会直接报错（`Code Mode requires a Pi runtime
> with executeTool support`），live session 断桥，子 Agent 降级为非全屏布局。
> 所以本套默认装 fork 构建；确实想用官方版时用 `--official-pi`，想换其他 fork 构建用
> `--pi-release <repo@tag>`。

扩展的安装机制：pi-tsien-extension 提供同步器 `scripts/pi-extension-sync.mjs`，
读取 `~/.pi/agent/extensions.config.json`，把有序的 `packages` / `extensions` 写进 Pi 的
`~/.pi/agent/settings.json`。独立安装用的配置是仓库内的
`config/extensions.standalone.json`（**25 个 package、25 个 extension**；扩展仓库已重构为
npm workspaces 单仓，根目录是伞形包，部分包已发布到公共 npm）。

> 本文是**手动逐步版**（本目录内）；安装/部署的权威总览与分模块说明见 [`README.md`](README.md)。
> 扩展的三种装法（npm / git 伞形包 / 本地路径）与发布状态见 [`extensions.md`](extensions.md)。

每个扩展具体做什么，见 [§6 扩展清单](#6-扩展清单)。

---

## 2. 前置要求

- Linux 或 macOS，能访问 GitHub 与 npm registry
- **Node.js 22+**、npm、git
- 编译 `node-pty` 需要的构建工具（Debian/Ubuntu：`sudo apt install -y build-essential python3`）
- 模型凭证之一：`pi` 里 `/login`，或对应的环境变量（如 `DASHSCOPE_API_KEY` / `ANTHROPIC_API_KEY`）
- `npm install` 请用项目脚本：前端依赖里存在几处历史 peer 冲突（`@xterm/addon-web-fonts` vs
  `@xterm/xterm 6.0.0`、`@vitest/mocker` 要求 vite ≥6 而项目是 vite 5），这份 lockfile 就是在忽略
  peer 冲突的模式下生成的。`npm run build-frontend` 已经带上 `--legacy-peer-deps`，所以**用脚本装**；
  如果你要手动装前端依赖，请自己加同样参数：`cd frontend && npm install --legacy-peer-deps`。

不需要 GPU，不需要 conda，不需要 Tailscale（远程访问另见 §8）。

---

## 3. 一键安装

```bash
git clone https://github.com/tsiendragon/pitsien.git
cd pitsien/apps/dashboard
bash scripts/install-standalone.sh            # 交互式；加 -y 免确认
```

常用变体：

```bash
bash scripts/install-standalone.sh -y --start          # 装完后台启动
bash scripts/install-standalone.sh -y --service        # 装成 systemd 服务（需 sudo）
bash scripts/install-standalone.sh --dry-run           # 只打印将要执行的动作
bash scripts/install-standalone.sh --dir ~/tools --port 8899
bash scripts/install-standalone.sh --ext-dir ~/src/pi-tsien-extension   # 复用已有 checkout
bash scripts/install-standalone.sh --pi-release tsiendragon/pitsien@v1.6.1-tsien.1   # 指定 fork 构建
bash scripts/install-standalone.sh --official-pi        # 改装官方 npm 版（功能会降级）
bash scripts/install-standalone.sh --skip-pi --pi-prefix ~/pi/bin   # 自备 pi
bash scripts/install-standalone.sh --data-dir /data/pi  # trace/计时/用量/表情包放数据盘
```

全部参数见 `bash scripts/install-standalone.sh --help`。

### 脚本做了什么

1. 检查 git / node(≥22) / npm，缺失构建工具时给出提示
2. 取扩展仓库（默认克隆到 `~/pi-stack/pi-tsien-extension`）
3. `npm install` 扩展依赖
4. 备份 `~/.pi/agent/extensions.config.json` → 写入 standalone 配置 → 先 dry-run 预览，再 `--apply` 同步到 Pi 设置
5. `npm install` dashboard 依赖，构建前端（`npm run build-frontend`）
6. 装 pi：默认从 `tsiendragon/pitsien` 的 Release 枚举并下载 11 个 tgz（资产名带构建 hash，
   不能按包名拼 URL），一起装到 `<安装根>/pi`，
   并把 `PI_SCRIPT=<安装根>/pi/bin/pi` 写进 `<agent dir>/dashboard.env`（dashboard 启动时自动加载，
   并传给每个 pi 子进程；见 [config.md](config.md) §2）
7. 数据目录（trace / 计时 / 用量 / 表情包）：装到 `$HOME` 下时保持默认 `<agent dir>/...`，
   装到数据盘（`--dir /data/pi-stack`）时自动写 `<安装根>/data` 下的 6 个变量；
   也可以用 `--data-dir /data/pi` 显式指定。已存在的键一律不覆盖（见 [config.md](config.md) §2.5）

   > 推荐：复制、构建可以放在 home，但 **trace 和用量账本放数据盘**——它们没有自动清理，
   > 长期跑会一直长（见 [config.md](config.md) §2.5）。
8. 可选：安装 systemd 服务（unit 带 `PI_CODING_AGENT_DIR`）/ 后台启动

> 安全提示：同步器是**严格模式**——不在配置里的 package/extension 会从 Pi 设置移除，
> `~/.pi/agent/extensions/` 下未托管的单文件扩展会被移入 `extension-quarantine/`。
> 原 `settings.json` 会备份到 `~/.pi/agent/extension-sync-backups/<时间戳>/`。
> 如果机器上已有引用外部市场包的配置，脚本会先告警并要求确认。

---

## 4. 手动等价步骤（排障用）

```bash
EXT=~/pi-stack/pi-tsien-extension
git clone https://github.com/tsiendragon/pi-tsien-extension.git "$EXT"
npm --prefix "$EXT" install --no-audit --no-fund

mkdir -p ~/.pi/agent
cp "$EXT/config/extensions.standalone.json" ~/.pi/agent/extensions.config.json
node "$EXT/scripts/pi-extension-sync.mjs"                 # 预览
node "$EXT/scripts/pi-extension-sync.mjs" --apply         # 应用

# 注意：同步器默认读 ~/.pi/agent。要装到别的 agent 目录（或用隔离环境测试）时必须显式指定，
# 一行都不能少，否则它会去读你原来的配置：
node "$EXT/scripts/pi-extension-sync.mjs" --agent-dir /tmp/agent --apply

cd ~/pi-stack/pi-dashboard            # 或你 clone pi-dashboard 的位置
npm install --no-audit --no-fund
npm run build-frontend

# 装补丁版 pi（等价于脚本第 6 步；资产名带构建 hash，必须枚举 Release 资产）
REPO=tsiendragon/pitsien; TAG=v1.6.1-tsien.1
mkdir -p ~/pi-stack/pi ~/pi-stack/pi-tgz && cd ~/pi-stack/pi-tgz
gh release download "$TAG" -R "$REPO" --pattern '*.tgz'
# 没有 gh 时：curl -fsSL "https://api.github.com/repos/$REPO/releases/tags/$TAG" \
#             | grep -o 'https://[^"]*\.tgz' | xargs -n1 curl -fsSLO
npm install -g --prefix ~/pi-stack/pi ~/pi-stack/pi-tgz/*.tgz --no-audit --no-fund
~/pi-stack/pi/bin/pi --version        # 期望 1.6.1-tsien.1
ls ~/pi-stack/pi/lib/node_modules/@earendil-works/ | wc -l   # 期望 11
mkdir -p ~/.pi/agent && printf 'PI_SCRIPT=%s\n' ~/pi-stack/pi/bin/pi >> ~/.pi/agent/dashboard.env
```

预期结果：同步器最后一行是 `Reload or restart Pi to use the ordered extension set.`，
再次运行会输出 `Pi extensions already match the ordered user config.`。

---

## 5. 启动与访问

```bash
cd <pi-dashboard 目录>
PI_DASH_PORT=7777 ./run.sh     # 构建前端并前台启动
```

浏览器打开 `http://localhost:7777`。

- 后端用哪个 pi：`PI_SCRIPT` → 仓库内自带的 pi（`node_modules/.bin/pi`）→ `which pi`。
  一键安装脚本会把 `PI_SCRIPT` 写进 `<agent dir>/dashboard.env`，所以推荐路径无需手工配置。
- 扩展配置改动后需要让 Pi 生效：在 pi 里执行 `/reload`，或重启 dashboard 的会话进程。

### 扩展管理页面（Extensions）

启动后浏览器打开 **`http://<host>:<端口>/extensions`**（默认 `http://localhost:7777/extensions`）。
它把「Pi 到底会加载什么」变成可核对的事实，并允许直接管理：

| 分区 | 内容 |
|---|---|
| 汇总 | packages / 已加载 / 启用·禁用 / 来自 package / 直接路径 / 未纳管 / 需补丁 / 跨包引用 |
| ① 由 package 提供 | 包名、版本、是否在包 manifest 里声明（declared/undeclared/duplicate/missing） |
| ② 直接路径 | 单文件条目（不伪造版本号） |
| ③ 由 package 自带（autoload） | `pi install` 写入的 string 形态包自带的条目 |
| ④ 自动发现但未纳管 | `<agent>/extensions/*.ts` 里会被同步器移入 quarantine 的散文件 |
| ⑤ 安装 / 卸载 | npm registry 搜索、包名、本地路径、git URL |
| ⑥ 操作审计 | 装/卸/启停/排序/回滚记录（带备份路径，可一键回滚） |
| ⑦ 共享代码（静态扫描） | 哪些包的代码被别的条目 import（说明「禁用 ≠ 卸载代码」） |

**两个必须知道的点：**

1. **写操作需要先认证一次**（只读浏览不需要）。dashboard 默认监听 `0.0.0.0` 且 API 默认无认证，
   所以启停/排序/安装/回滚都要求 live-session 浏览器认证：在终端或 dashboard 的 live-session 页
   粘贴启动日志里的令牌，浏览器随后自动带 cookie。
   想减少暴露面就让 dashboard 只听本机：`PI_DASH_HOST=127.0.0.1`（见 §8）。
2. 每次写 `settings.json` 前会自动备份到 `<agent dir>/backups/settings-<时间>.json`，
   审计写在 `<agent dir>/extension-audit.jsonl`；回滚即用某个备份覆盖回去（回滚本身也会先备份）。

装扩展的两条路（页面里都支持）：

```bash
pi install npm:pi-tsien-web-tools                            # 从公共 npm（前缀 npm: 不能省）
pi install git:github.com/tsiendragon/pi-tsien-extension     # 从 GitHub 一条命令装齐 25 个扩展
```

细节见 `guide/extensions-page.md`；外部用户视角的完整步骤见扩展仓库的 `pi-tsien-extension/docs/quickstart.md`。

### 模型凭证

三种写法，效果一样（都会传给它派生的每个 pi 子进程），选你顺手的：

```bash
# 1) 写进 dashboard 环境文件（推荐：重启 dashboard 后一直有效，systemd 也适用）
cat >> ~/.pi/agent/dashboard.env <<'EOF'
DASHSCOPE_API_KEY=sk-...
ANTHROPIC_API_KEY=sk-ant-...
EOF

# 2) pi 自己的登录（交互式）
pi            # 首次运行后执行 /login，或按提示写入 auth.json

# 3) 导出到启动 dashboard 的那个 shell
./run.sh      # 之前的 shell 里 export DASHSCOPE_API_KEY=...
```

dashboard 启动日志里能看到 `[env] loaded env file(s): …`，说明环境文件被读到。
完整规则（加载顺序、不覆盖已有变量、排查）见 [config.md](config.md) §2。

### dashboard 自身配置（可选）

环境文件管的是「怎么跑起来」；dashboard 自己还读一份 `~/.pi/dashboard.json`，里面的段都是可选的，**只有 live session 需要手填才能用**（`liveSessions.roots`，空数组＝关闭）：

```bash
cp dashboard.json.example ~/.pi/dashboard.json   # 在仓库根执行
# 然后把 /home/you/... 换成你的真实路径；用不到的段整段删掉
```

模板里已经包含 `liveSessions`、`repos`、`tasks`（含 `journal` / `lanes` / `providers` 外部任务源）、`vault` 四段示例；每段字段的逐项说明（以及可选的 `supervisor` 示例）见 [config.md](config.md) §4。

### 开机自启（systemd）

```bash
bash scripts/install-standalone.sh -y --service
sudo systemctl status pi-dashboard
sudo journalctl -u pi-dashboard -f
```

服务文件写到 `/etc/systemd/system/pi-dashboard.service`，`User`/`WorkingDirectory`/`PATH`
按当前安装位置生成。卸载：

```bash
sudo systemctl disable --now pi-dashboard
sudo rm /etc/systemd/system/pi-dashboard.service && sudo systemctl daemon-reload
```

systemd unit 默认带 `Restart=always`。服务启动后，WebUI 的 Live Pi 右侧栏和 Android Live Pi 会话菜单提供「重启 Dashboard」；它只会向 systemd 托管的进程发送优雅退出请求，不执行 sudo，也不会接受客户端传入的命令。重启会暂时断开所有网页、手机和 WebSocket 连接；手动 `./run.sh` 启动时按钮会明确提示不可用。

---

## 6. 扩展清单

standalone 配置一共加载 **25 个扩展**（1 个 web-tools + 24 个 pi-tsien-extension）。
每个扩展现在是一个独立包 `packages/pi-tsien-*`（一功能一包，入口 `src/index.ts`），共享代码在
`packages/pi-tsien-shared`；下面的表格列的是**包名**，不再是 `extensions/*.ts` 的文件名。
（重构已全部完成，行为经 parity 校验与原实现一致。）加载顺序有语义：
`web-tools` 最前，`tool-result-pipeline` 必须紧跟其后（它是 `tool_result` 钩子的唯一入口，
内部再按 `rtk → bash-digest` 有序执行），`trajectory-recorder` 与 `capability` 放在最后。

### 6.1 与 dashboard 直接联动

| 扩展 | 做什么 | 入口 |
|---|---|---|
| `pi-tsien-live-session` | 把 Pi 会话作为可远程接管的 live session 暴露给 dashboard：接管/释放、会话树导航、分叉、触发 reload；会话标题由 agent 设置 | dashboard `/live-sessions`、`set_session_title` 工具、`/dashboard-release`、`/live-session-reload`、`/ls-navigate`、`/ls-fork` |
| `pi-tsien-running-commands` | 前台命令与后台任务统一列表；`Ctrl+B` 把原进程转后台（不重启）；dashboard 的 Background commands 面板与 live session 命令条复用同一套语义 | 四个工具 `background_command_start/status/output/cancel`、`↑` 聚焦命令列表 |
| `pi-tsien-subagent-workbench` | 进程隔离的子代理与可恢复 Workflow，可由 dashboard 的 Workbench 面板查看 | `subagent_start`、`subagent_workflow`、`subagent_workflow_control`、`subagent_results`、`subagent_cancel`、`/subagent-workbench` |

### 6.2 上下文与成本控制

| 扩展 | 做什么 | 入口 |
|---|---|---|
| `pi-tsien-rtk-fork` | `tool_result` 钩子的唯一入口；RTK 过滤与 bash-digest 是有序 stage（前一个的输出喂给下一个），任一 stage 出错只退化为「不改写」 | 8 个 `rtk-*` 命令、`rtk_configure` 工具 |
| `pi-tsien-auto-compact` | 把自动压缩触发点统一到 `min(270000, 0.75 × contextWindow)`，而不是按各模型 50% 窗口 | 无命令；可选 `~/.pi/agent/auto-compact-target.json` |
| `pi-tsien-compact-continue` | 自动压缩完成后补一条隐藏 follow-up，提示 agent 基于摘要继续当前任务，避免长任务在压缩点停住 | 无命令 |
| `pi-tsien-observation-pack` | 把超大工具结果换成「头 + 尾 + observation id」占位符，全文归档，需要时按 offset 精确取回 | `obs_recall` 工具、`/obs-prune`；**默认关闭** |
| `pi-tsien-context-powerline` | footer 显示当前模型、推理等级、上下文用量、自动压缩阈值、本机 CPU/内存 | 无命令（Powerline 项） |
| `pi-tsien-metrics-sidebar` | 逐轮指标浮层：token、prompt cache 读写、耗时 | `/metrics-sidebar [show\|hide\|toggle]` |

### 6.3 TUI 体验

| 扩展 | 做什么 | 入口 |
|---|---|---|
| `pi-tsien-session-ui-fork`（pi-zero） | Powerline 宿主、主题、工作状态消息、Claude Code 风格工具渲染、`/transcript`；`running-commands` 依赖它的 `pre-powerline` 插槽 | `/powerline`、`/vibe`、`/context`、`/ccstyle`、`/transcript` |
| `pi-tsien-sidebar` | 当前会话信息侧栏：模型、上下文组成、用量、缓存（不展示子代理/子会话） | `/sidebar [show\|hide\|toggle\|close]`、`Ctrl+Alt+S` |
| `pi-tsien-side-chat` | 与主任务隔离的只读侧聊浮窗（不能写文件/执行命令），用来临时问一句不污染主会话 | `/btw` |
| `pi-tsien-git-graph` | 当前仓库提交概览浮层，含本地/远端引用 | `/git-graph [1-2000]` |
| `pi-tsien-session-aliases` | 补上 `/clear`（新会话）与 `/exit`（退出）两个别名 | `/clear`、`/exit` |
| `pi-tsien-prompt-inspector` | 把「模型实际收到的最终 payload」可视化：优先用 `before_provider_request` 落盘的真实载荷，没有时实时重建一份近似视图 | `/prompt [raw\|path]` |
| `pi-tsien-thinking-level` | 直接调整当前模型的 thinking level | `/effort [off\|minimal\|low\|medium\|high\|xhigh\|max]` |
| `pi-tsien-default-system-prompt` | 用 `~/.pi/agent/DefaultSystemPrompt.md` 覆盖系统提示开头并调整 Guidelines 段落 | 无命令；缺该文件时静默跳过 |

### 6.4 记忆与目标

| 扩展 | 做什么 | 入口 |
|---|---|---|
| `pi-tsien-memory` | 本地 SQLite/FTS5 长期记忆、自动召回、候选审核、遗忘与撤销 | `memory_search`、`memory_remember`、`memory_update`、`memory_forget`、`/memory ...`；数据在 `~/.pi/tsien-memory/` |
| `pi-tsien-goal` | 持久化目标 + 验收标准 + 进度/阻塞项、每 20 分钟自动 continuation、可说明原因的暂停 | `get_goal`、`create_goal`、`propose_goal_draft`、`complete_goal`、`pause_goal`、`update_goal_graph`、`update_goal_progress`、`/goal ...` |

### 6.5 工具与可观测性

| 扩展 | 做什么 | 入口 |
|---|---|---|
| `pi-tsien-code-mode`（Code Mode） | 用一个模型生成的 TypeScript 程序编排多个已有工具，把中间结果留在程序里而不是上下文里，减少往返 | `run_code` 工具 |
| `pi-tsien-capability` | 注册工作区里可复用的「能力」，区分 draft/trusted，并作为技能暴露给 agent | `capability_ls`、`capability_run`、`/capability [ls\|promote\|demote]` |
| `pi-tsien-web-tools`（自研重写） | 联网检索与网页正文抓取；没有搜索 provider key 时回退到 DuckDuckGo lite | `WebSearch`、`WebFetch` 工具 |
| `pi-tsien-schedule` | 当前会话内的定时/周期任务，用于长任务跟进与轮询 | `schedule` 工具、`/schedule` |
| `pi-tsien-usage-analytics` | 本地统计工具与技能使用频率（不上传提示词/参数/输出，也不自动卸载） | `/usage [tools\|skills\|unused\|export\|reset]`；数据在 `~/.pi/agent/usage-analytics.json` |
| `pi-tsien-trajectory-recorder` | 记录可复现的 agent 轨迹，并额外写一份紧凑计时账本供 dashboard 时间分析 | 无命令；`PI_TRACE_DIR` / `PI_TIMING_DIR` 可覆盖路径 |

> **占磁盘的扩展（装之前请确认）**：下面这几个会在本地持续写数据，长期使用会累积占用磁盘。
> 按需保留，不要就从清单里去掉。
>
> | 扩展 | 写什么 | 默认位置 | 不要怎么去 |
> |---|---|---|---|
> | `pi-tsien-trajectory-recorder` | agent 轨迹 + 计时账本 | `<agent dir>/pi-traces`、`<agent dir>/pi-timing` | 从 `config/extensions.standalone.json` 的 `loadOrder` 删掉对应行再 `--apply` |
> | `pi-tsien-observation-pack` | 超大工具结果归档（**默认关闭**） | `<agent dir>/archiv` | 同上，或保持默认关闭 |
> | `pi-tsien-memory` | 本地记忆（SQLite/FTS5） | `~/.pi/tsien-memory/` | 同上 |
> | `pi-tsien-usage-analytics` | 工具/技能使用频率统计 | `<agent dir>/usage-analytics.json` | 同上 |
>
> 默认落盘位置都在 `<agent dir>/...`（即可移植的 `~/.pi/agent/...`），可用 `PI_TRACE_DIR` /
> `PI_TIMING_DIR` / `PI_OBSERVATION_DIR` 改到别处。同步器是严格模式：从 `loadOrder` 删后续跑即可
> 把它从 Pi 设置里移除。

---

## 7. 可选组件

| 想要的功能 | 加装方式 |
|---|---|
| 网页搜索/抓取工具 | 默认已含（`vendor/pi-web-tools`） |
| 知识库检索（knowledge_search） | 克隆 `github.com/nczz/pi-knowledge`，在 `extensions.config.json` 的 `packages` 加一条该路径、`loadOrder` 加 `{"package":"knowledge","path":"extension.js"}`，再 `--apply` |
| Slack / Outlook / Lark 通道 | pi-dashboard 的 `channels/`、`plugins/pi-slack`、`plugins/pi-outlook`，按各自 README 配置；Lark 网关在没有账号配置时自动跳过 |
| iOS App / Electron 桌面端 | `apple/`（Xcode 构建）、`desktop/`（见 README） |
| 组织内部/专有市场的包 | 本指南刻意不覆盖；需要时按该市场的安装流程走 |

---

## 8. 远程访问

详见 `guide/remote-access-deployment.md`。要点：pi-dashboard 的 API 默认**没有认证**，
安全模型是「网络不可达」，所以：

```bash
# Tailscale（推荐）
http://<tailscale-ip>:7777

# 或 SSH 隧道
PI_DASH_HOST=your-server PI_DASH_USER=you ./pi-dash-connect.sh
```

**不要把 7777 直接暴露到公网**，需要公网访问时在前面加 nginx + HTTPS + basic auth。

---

## 9. 验证清单

装完后按顺序确认：

1. `node -v` ≥ v22
2. `node ~/pi-stack/pi-tsien-extension/scripts/pi-extension-sync.mjs` 输出
   `Pi extensions already match the ordered user config.`
3. `~/.pi/agent/settings.json` 的 `packages` 有 25 项、`extensions` 有 25 项，且都不指向任何外部市场包
4. `curl -sS -o /dev/null -w '%{http_code}\n' http://localhost:7777/` 返回 `200`
5. 在 dashboard 里发一条消息，能正常流式返回（说明模型凭证正确）
6. 终端里 `pi` 能启动，且 `/sidebar`、`/effort`、`/schedule` 等命令存在（说明扩展已加载）
7. 打开 `http://localhost:7777/extensions`，清单里的条目数与 `settings.json` 一致、`drift` 为空；
   页面顶部「跨包引用」能看到 `pi-tsien-shared` 被哪些条目 import

---

## 10. 常见问题

| 现象 | 原因 / 处理 |
|---|---|
| `node 版本过低` | 需要 22+；用 nvm/fnm 切换后再跑脚本 |
| `node-pty` 编译失败 | 缺 `python3` / `make` / `g++`，装 `build-essential` 后重跑 `npm install` |
| 同步器报 `Cannot resolve ${…ROOT}` | 你用的配置引用了外部市场包；独立安装请用 `config/extensions.standalone.json` |
| 同步器报某 extension 不存在 | 扩展仓库版本过旧，`git pull` 后重试 |
| dashboard 起来但会话报找不到 pi | 确认 `node_modules/.bin/pi` 存在（重跑 `npm install`），或全局安装 pi CLI |
| 扩展命令/面板没生效 | 在 pi 里 `/reload`；live session 等页面需要重开会话进程 |
| 端口被占用 | `--port` 指定别的端口，或 `lsof -i :7777` 找占用进程 |
| 想让 Pi 配置回滚 | `~/.pi/agent/extension-sync-backups/<时间戳>/settings.json` |

---

## 11. 卸载

```bash
# 1. 停服务（若装了）
sudo systemctl disable --now pi-dashboard 2>/dev/null || true

# 2. 清 Pi 侧扩展配置（保留备份即可）
#    删掉 records 前先确认没有别的机器/项目在共用这些路径
mv ~/.pi/agent/extensions.config.json ~/.pi/agent/extensions.config.json.unused
#    再手动移除 settings.json 里的 packages/extensions，或恢复备份

# 3. 删代码目录
rm -rf ~/pi-stack
```

业务数据（会话记录、内存、日志）在 `~/.pi/` 下，与代码目录分离，按需保留或清理。