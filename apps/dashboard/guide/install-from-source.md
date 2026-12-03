# 从源码自建安装（A1：不依赖任何发布物）

目标：在一台**干净的机器**上，**只用 git 仓库本身**装出一套可用的 pitsien（pi 运行时 + dashboard + 扩展），
不下载任何 tgz、不访问 npm registry 里的 `@earendil-works/*`、不依赖 GitHub Release。

适用对象：想自己搭一套、或给外部同事一份可复现步骤的人；也适合内网/受限网络环境。

> 与 [standalone-install.md](standalone-install.md) 的区别：那份是「dashboard 独立安装」，
> 会从 GitHub Release 拉 11 个 tgz 装 pi，并从另一个仓库克隆扩展。
> **本文装的是同一个仓库里的全部东西**，装完是一个自足的版本目录。

---

## 0. 一句话结论

```bash
git clone https://github.com/tsiendragon/pitsien.git && cd pitsien
npm run build                              # 先构建 packages/* 的 dist（bootstrap 的自足 bundle 依赖它）
node scripts/bootstrap.mjs                 # 装依赖 + 生成模型数据 + 构建前端与自足 bundle
node scripts/release/manifest.mjs          # 生成本 checkout 的版本清单
node scripts/release/install.mjs           # 装到 ~/pi-stack/pitsien 并切换 current
```

> **顺序不能颠倒**：`bootstrap.mjs` 的 dashboard-selfhost 步骤要读
> `packages/coding-agent/dist/bundle/index.js`；先跑 bootstrap 会报
> `缺少 SDK 自足产物`，先 `npm run build` 才行。
>
> `manifest.mjs` 在 `official_pi` 上没有可用的 upstream tag 时会以 `--upstream-tag` 报错退出；
> 本地装上用 `node scripts/release/manifest.mjs --force --upstream-tag v1.7.0`。

装完：`~/pi-stack/pitsien/current/bin/pi` 可执行。

---

## 1. 为什么不发包也能装

`scripts/release/install.mjs` 装的是**当前 checkout**，不是下载物。它按固定布局**拷贝构建产物**：

| 从 checkout 拷 | 到 `<prefix>/releases/<version>/` |
|---|---|
| `packages/coding-agent/dist/bundle/` | `runtime/dist/bundle/`（`cli.js` 是入口） |
| `apps/dashboard/dist-selfhost/server.mjs` | `dashboard/server.mjs` |
| `apps/dashboard/frontend/dist/` | `frontend/dist/` |
| `extensions/packages/*` | `extensions/packages/*` |
| 从 checkout `node_modules` 解析出的依赖闭包 | `node_modules/`（扁平化，52 个包约 26 MB） |

**全程不读 `apps/dashboard/package.json` 里的 tgz URL，不联网。** 那些 tgz 只服务于
「在仓库里开发 dashboard 时能 typecheck」这一个场景（`apps/dashboard` 不是 workspace 成员，
拿不到 `@earendil-works/*` 的符号链接）；正式安装走的是 esbuild 打出的自足 bundle。

安装是**不可变 + 原子切换**的：

```text
<prefix>/releases/<version>/     一个版本一个完整目录
<prefix>/current -> releases/<version>
<prefix>/shared/                 跨版本保留的配置与数据，从不清理
<prefix>/stack.json              已应用的版本记录
```

中途失败只会留下 `.tmp-*` 临时目录，`current` 不受影响。

---

## 2. 前置要求

- Linux x64 或 macOS（本文档在 linux-x64 验证）
- **Node.js 22+**（`node -v`）
- npm、git
- 能访问 GitHub 与 npm registry（`packages/*` 的第三方依赖从这里装）
- 编译 `node-pty` 的工具（Debian/Ubuntu：`sudo apt install -y build-essential python3`）
  linux-x64 通常有 prebuilt，但没有时脚本会尝试本地重建
- 模型凭证：装完后在 pi 里 `/login`，或设 `DASHSCOPE_API_KEY` / `ANTHROPIC_API_KEY` 等

---

## 3. 分步安装（推荐，可排障）

```bash
git clone https://github.com/tsiendragon/pitsien.git
cd pitsien
```

### 3.1 构建运行时（先做这一步）

```bash
npm run build
```

产出 `packages/coding-agent/dist/bundle/{cli.js,index.js}` 等，安装脚本要拷的就是这些。
`bootstrap.mjs` 之后的 dashboard-selfhost 步骤需要 `dist/bundle/index.js`，所以这一步排在前面。

> Node 22 无法直接执行 `.ts`，`packages/ai` 的脚本统一走 `tsx`（已写在它的 `package.json` 里）。
> 如果自己调用这些脚本，也用 `npx tsx`，不要用 `node xxx.ts`。

### 3.2 装依赖并生成构建输入

```bash
node scripts/bootstrap.mjs
```

这一步做四件事（可重复执行，幂等）：

1. 在根、`extensions/`、`apps/dashboard/`、`apps/dashboard/frontend/` 各跑一次 `npm ci --ignore-scripts`
2. 需要时重建 `apps/dashboard` 的 `node-pty`、构建 `frontend/dist` 与 `dashboard/dist-selfhost`
3. 构建 `packages/tsien-protocol`（它没有别的构建步骤会产出 `dist/`）
4. 用 `nix/model-catalog.json` 钉住的快照灌 `packages/ai/src/providers/data/`

> **不要跑 `npm run generate:models`**。它会从 `models.dev` 现拉数据，与仓库提交的 `*.models.ts`
> 分片漂移（例如 `glm-5.2` → `glm-5.3`），会让类型检查失败。`bootstrap.mjs` 用的是钉住快照，这是对的。

### 3.3 生成版本清单

```bash
node scripts/release/manifest.mjs
```

写出 `releases/pitsien-v<version>.json`。安装脚本会校验清单与 checkout 是否一致
（lockfile 摘要、各组件版本、上游基线），不一致会拒绝安装。

### 3.4 安装

```bash
node scripts/release/install.mjs                        # 默认装到 ~/pi-stack/pitsien
node scripts/release/install.mjs --prefix /data/pitsien # 换安装根
node scripts/release/install.mjs --no-switch            # 只装不切换 current
node scripts/release/install.mjs --json                 # 机器可读报告
```

常用变体：

| 目的 | 命令 |
|---|---|
| 装到别处 | `--prefix /data/pitsien` |
| 先验证不切换 | `--no-switch` |
| 回滚到上一版 | `--rollback` |
| 删旧版本（至少留 2 个） | `--prune --keep 2` |

安装根也可用环境变量：`PI_STACK_ROOT=/data/pitsien node scripts/release/install.mjs`。

### 3.5 验证

```bash
ls ~/pi-stack/pitsien/releases/                    # 应有 <version>/ 目录
readlink ~/pi-stack/pitsien/current                # 指向该版本
~/pi-stack/pitsien/current/bin/pi --version        # 期望与 packages/ai/package.json 的 version 一致
ls ~/pi-stack/pitsien/current/extensions/packages/ | wc -l   # 期望 29
test -f ~/pi-stack/pitsien/current/frontend/dist/index.html && echo frontend OK
```

`bin/` 下有 3 个入口：

| 入口 | 用途 |
|---|---|
| `pi` | Pi 运行时（`PI_TSIEN_EXTENSION_ROOT` 自动指向本版本的 extensions） |
| `pitsien` | 同上，产品名入口 |
| `pitsien-dashboard` | 启动 dashboard 服务 |

实测（linux-x64, Node 22.22.1）：安装后 `bin/pi --version` 输出 `1.8.0`，
`bin/pitsien-dashboard` 启动后 `curl http://127.0.0.1:7777/` 返回 `200`。

---

## 4. 启动

```bash
~/pi-stack/pitsien/current/bin/pitsien-dashboard
```

浏览器打开 `http://localhost:7777`（端口用 `PI_DASH_PORT` 改）。

模型凭证三种写法，效果一样：

```bash
# 1) 环境文件（推荐，dashboard 会传给它派生的每个 pi 子进程）
cat >> ~/.pi/agent/dashboard.env <<'EOF'
DASHSCOPE_API_KEY=sk-...
EOF

# 2) pi 里交互式登录
~/pi-stack/pitsien/current/bin/pi    # 然后 /login

# 3) 启动 dashboard 的 shell 里 export
```

---

## 5. 更新到更新版本

```bash
cd pitsien
git pull
node scripts/bootstrap.mjs          # 幂等；只重做变化的部分
npm run build
node scripts/release/manifest.mjs
node scripts/release/install.mjs    # 新版本装进新目录，current 原子切换
```

旧版本目录**默认保留**，所以回滚是一条命令：

```bash
node scripts/release/install.mjs --rollback
```

确认没问题后再清理：

```bash
node scripts/release/install.mjs --prune --keep 2
```

---

## 6. 装到另一台机器（都是 linux-x64）

两条路，按你的网络条件选。

**路 1：目标机自己构建（最干净，推荐）**

目标机上重复 §2 → §3。仓库和依赖都从网络拉，产物在本地生成。

**路 2：这台机构建，只传产物**

```bash
# 构建机
node scripts/release/install.mjs --prefix /tmp/pitsien-out --no-switch
# 把整个版本目录传过去
rsync -a /tmp/pitsien-out/releases/<version>/ other-host:/data/pitsien/releases/<version>/
rsync -a /tmp/pitsien-out/stack.json other-host:/data/pitsien/
# 目标机建 current 链接
ln -sfn releases/<version> /data/pitsien/current
```

限制：`dashboard/node_modules/node-pty` 是**原生二进制**，两机的 Node 主版本（ABI）必须一致，
平台必须相同。否则目标机上重跑一次 `node scripts/bootstrap.mjs` 让它本地重建。

---

## 7. 常见问题

| 现象 | 原因 / 处理 |
|---|---|
| `manifest was not verified against this checkout` | 改了代码但没重跑 `node scripts/release/manifest.mjs`；或确实要装不一致的组合，加 `--force` |
| `refusing to copy an undefined path` / 缺 `dist/bundle` | 忘了 `npm run build` |
| `缺 dist-selfhost` / dashboard 起不来 | `node scripts/bootstrap.mjs` 没跑完，或 `apps/dashboard` 依赖没装 |
| `node-pty` 加载失败 | 装 `build-essential python3`，然后 `node scripts/bootstrap.mjs --force` |
| 类型检查因为模型数据失败 | 别跑 `generate:models`；重跑 `node scripts/bootstrap.mjs` 恢复钉住快照 |
| dashboard 起来但会话找不到 pi | 用 `current/bin/pitsien-dashboard` 启动，而不是仓库里的 `run.sh` |
| 想退回上一版 | `node scripts/release/install.mjs --rollback` |
| `live session broker lock is owned by pid N` | 同一台机器上已有一个 dashboard 在跑（它独占 broker 锁）。先停掉旧的，或用另一台机器/另一个 `PI_STACK_ROOT`。若旧进程已死，删 `<agent dir>/run/pi-dashboard/` 下的锁文件 |

---

## 8. 与 standalone-install.md 的关系

| 你的情况 | 用哪份 |
|---|---|
| 只要 dashboard + 扩展，pi 用 GitHub Release 的 fork 构建 | [standalone-install.md](standalone-install.md) |
| 要**整个仓库**装成一套自足版本（含 runtime），可回滚、可多版本共存 | 本文 |
| 只想装个 `pi` 命令行 | `npm install -g` 11 个 tgz，见 TSIEN_FORK.md §3 |

两者产出的目录布局不同：本文是 `<prefix>/releases/<version>/` 的版本化布局，
standalone 是 `~/pi-stack/pi` + 独立 dashboard 目录。**不要在同一台机器上混用两种布局指向同一个 dashboard。**