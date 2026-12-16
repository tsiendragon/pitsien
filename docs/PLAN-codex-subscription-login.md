# PLAN: app 端 OpenAI Codex 订阅登录

范围：只做 **OpenAI Codex（ChatGPT Plus/Pro）订阅 OAuth 登录**。
不做 Claude（Anthropic）订阅登录，不做 Gemini（Google AI Ultra / 旧 Gemini CLI）订阅登录。
凭据落在 Dashboard 主机的 `~/.pi/agent/auth.json`（pi 自己的 OAuth 凭据存储），
不引入新的凭据存储，不改 pi 的 `models.json` API Key 逻辑。

## 背景事实（已核实）

- `pi-ai`（Dashboard 依赖的 1.7.0-tsien.1，及仓库 `packages/ai` 1.8.6 同源）已内置
  `openai-codex` provider 的 OAuth：`packages/ai/src/auth/oauth/openai-codex.ts`
  （dist: `apps/dashboard/node_modules/@earendil-works/pi-ai/dist/auth/oauth/openai-codex.js`）。
- 该流程先发一个 `select` prompt 选择登录方式：
  - `browser`：本地 1455 回调 + 手动粘贴 redirect URL/code，发 `auth_url` 通知；
  - `device_code`：发 `device_code` 通知（`userCode` / `verificationUri` = `https://auth.openai.com/codex/device`），
    轮询直到完成。手机端可用这一条。
- 凭据结构：`{ type: "oauth", access, refresh, expires, accountId }`，通过
  `Models.login('openai-codex', 'oauth', interaction, { getDeviceId })` 写入
  `CredentialStore`（pi 的 `auth.json`，由 `ModelRuntime.create({ authPath })` 管理，
  默认 `${PI_CODING_AGENT_DIR:-$HOME/.pi/agent}/auth.json`）。
- Dashboard 现有 `backend/routes/model-config.ts` 只读写 `models.json`，明确不碰 `auth.json`；
  Android `ModelProvidersScreen.kt` 只显示 `keySource == "pi-oauth"` / `piAuth` 状态。
- Dashboard 后端目前没有创建 `ModelRuntime` 的登录路径；`@earendil-works/pi-coding-agent`
  包导出 `ModelRuntime` 和 `getAgentDir`（`dist/index.js`），`pi-ai` 包导出
  `createModels` / `InMemoryCredentialStore` / `lazyOAuth` 等。
- Dashboard 的认证中间件：`requireBrowserAuth(auth)`（`backend/routes/require-browser-auth.ts`），
  所有改机器状态的 route 都复用它。

## 设计

### 后端（`apps/dashboard/backend`）

新增 `routes/codex-auth.ts`，`registerCodexAuthRoutes({ app, auth })`，全部走 `requireBrowserAuth(auth)`。
使用独立、短命的 `ModelRuntime` 实例（或 `pi-ai` 的 `createModels` + 文件 `CredentialStore`），
每次登录创建一个 attempt（UUID），串联 pi-ai 的 `AuthInteraction` 到一个可轮询的 JSON 状态机：

- `POST /api/codex-auth/attempts`：body `{ method: "device_code" | "browser" }`；
  启动 `login('openai-codex', 'oauth', ...)`，返回 `{ attempt, method }`。
  - `method` 直接决定选择 prompt 的答案（不把 `select` prompt 暴露给前端）。
  - 登录 interaction 的 `prompt()`：`select` 立即答 `method`；`manual_code` 挂起，等待前端
    调用 answer 接口（仅 `browser` 方式会用到）。
  - `notify()` 把 `auth_url` / `device_code` / `progress` / `info` 写入该 attempt 的 `events`。
  - `getDeviceId`：使用 Dashboard 共享的稳定设备 ID（例如 `settings.json` 里已有的 deviceId 或
    首次写入的 UUID，不能每次换）。
- `GET /api/codex-auth/attempts/:id`：返回 `{ status: "working"|"needs_code"|"done"|"failed",
  events: [...], prompt?: { id, message, placeholder }, error?: string }`；不返回任何 token。
- `POST /api/codex-auth/attempts/:id/answer`：body `{ value }`，回答挂起的 `manual_code` prompt。
- `POST /api/codex-auth/attempts/:id/cancel`：abort 该次登录并清理。
- `DELETE /api/model-config/codex-auth` 或 `DELETE /api/codex-auth`：执行 `logout('openai-codex')`，
  从 `auth.json` 删除凭据。
- `GET /api/codex-auth/status`：返回 `{ signedIn: boolean, accountId?: string }`（只读 `auth.json`，
  不返回 token；不要暴露 access/refresh）。
- 尝试记录 15 分钟超时清理；同一时间只保留有限个 attempt（例如每客户端 1 个，或按 attempt map
  TTL 清理，避免内存泄漏）。
- 凭据写入完全交给 `ModelRuntime.login()`（它内部走 `CredentialStore.modify`，串行化写，
  处理锁与 0600 权限），不要在 route 里手写 `auth.json`。

### Android（`apps/dashboard/android`）

在 `ui/backends/ModelProvidersScreen.kt` 的 OpenAI Codex 服务商行/编辑面板增加订阅登录入口
（或页面顶部“订阅登录”卡片）：

- 调用新的 `/api/codex-auth/*` 接口（在 `LiveSessionClient.kt` 增加方法，`LivePiRepository.kt`
  包装，`ModelAdmin.kt` 增加 DTO）。
- 流程：
  1. 点「登录 OpenAI Codex」→ 选择方式（默认 device code，可选浏览器）；
  2. `device_code`：显示 `userCode` 与验证链接（可复制/用外部浏览器打开），轮询状态，
     每 2 秒或按 `intervalSeconds`，直到 done/failed/cancel；
  3. `browser`：显示 `auth_url` 链接（外部浏览器打开），若状态为 `needs_code` 则显示输入框粘贴
     redirect URL / code，提交 answer；
  4. 完成后刷新 provider 列表（`keySource == "pi-oauth"`），提示“新会话或重启 Pi 会话后生效”。
- 已登录时显示账号状态 + 「退出登录」（调用 DELETE），并保留现有“订阅登录由 pi 管理”的
  只读语义；退出登录需确认对话框。
- 手机端不保存 token；所有 token 只在 Dashboard 主机。

### 测试与验收

- 后端单元测试（`apps/dashboard/backend/__tests__/codex-auth.test.ts`）：
  - 用 stub/fake interaction 或本地 mock 替代真实 OpenAI 请求，覆盖 attempt 生命周期：
    start（device_code + browser）、轮询 events、manual_code answer、cancel、超时/失败、
    status/logout、`authPath` 隔离（使用 `PI_CODING_AGENT_DIR` 临时目录）。
  - 不在单测里发真实网络请求、不碰真实 `~/.pi/agent/auth.json`。
- 类型检查：`cd apps/dashboard && npm run typecheck:backend`（以及 `typecheck` 全量）。
- Android：`ktlint`/编译可用的最小验证若环境缺少 JDK 则以 Gradle/代码审查为准，并在计划里
  注明；不伪造真机验收。
- 文档：在 `apps/dashboard/HANDOFF.md`（或对应交接文件）补充登录入口与限制（仅 Codex）。

## 任务拆解与委派

### 任务 1（后端 OAuth 路由）— code 子代理
- 目标：新增 `apps/dashboard/backend/routes/codex-auth.ts`，实现上述 `/api/codex-auth/*` 路由，
  并在 `apps/dashboard/backend/server.ts` 注册（放在 `registerModelConfigRoutes` 附近）。
- 输入/约束：
  - 复用 `requireBrowserAuth`；不修改 `model-config.ts` 的现有语义；
  - 用 `@earendil-works/pi-coding-agent` 的 `ModelRuntime`（`ModelRuntime.create`）或等价的
    pi-ai `createModels`+文件 `CredentialStore` 完成 `login('openai-codex','oauth',...)`/`logout`，
    凭据写入 `getAgentDir()/auth.json`；不要手写 auth.json；
  - `getDeviceId` 必须稳定（可复用 dashboard 的 settings/device id，或首次生成并持久化）；
  - 返回的 JSON 绝不包含 access/refresh token；
  - 不改 Android、不改前端、不提交 git。
- 验收：
  - `cd apps/dashboard && npx tsc -p backend/tsconfig.json --noEmit` 通过；
  - 新增 `backend/__tests__/codex-auth.test.ts` 通过：`cd apps/dashboard && npx vitest run --config vitest.backend.config.js backend/__tests__/codex-auth.test.ts`；
  - 手工 `curl` 路线或测试证明 attempt 状态机（device_code / manual_code / cancel / status / logout）
    在 mock 下正确。

### 任务 2（Android 登录 UI + client）— code 子代理（依赖任务 1 的 API 约定，但可先按约定实现）
- 目标：在 `apps/dashboard/android/app/src/main/java/com/sam/pidash/ui/backends/ModelProvidersScreen.kt`
  增加 OpenAI Codex 订阅登录入口，并在 `LiveSessionClient.kt` / `LivePiRepository.kt` / `ModelAdmin.kt`
  增加对应 DTO 和调用。
- 输入/约束：
  - API 约定以任务 1 的 `codex-auth.ts` 为准（若已落盘直接读该文件；否则按本计划“设计”节）；
  - 不把 token 存到手机；只展示 userCode/链接/输入 code；
  - 外部链接用 `Intent.ACTION_VIEW`（参考 `BackendsScreen.kt:493` / `LiveSessionScreen.kt:720`）；
  - 保留现有 provider 编辑/API Key 逻辑；不提交 git。
- 验收：
  - Kotlin 代码可被现有工程编译（若本机无 JDK/Gradle，记录该限制并至少做静态检查/关键逻辑单测）；
  - 手动走查：添加/编辑 `openai-codex` 时能看到登录入口；device code 显示 code 与链接；
    browser 显示 auth_url 与 paste code 输入；已登录时显示状态与退出登录。

### 任务 3（复核）— review 子代理（依赖 1、2）
- 目标：独立复核后端路由与 Android 实现是否满足上述约束（token 不外泄、auth.json 由 pi 管理、
  超时/清理、鉴权、错误提示、测试覆盖）。
- 输出：复核结论 + 需修复项；不修改代码。

## 风险与说明

- 仅 OpenAI Codex；后续若要 Anthropic 订阅登录，可复用同一路由骨架（不同 provider 的
  `AuthInteraction`：Claude 需要 `manual_code` 或浏览器回调），Gemini 需要另行解决自建
  Google OAuth client 与上游 provider 未进 main 的问题。
- Codex OAuth 使用 pi-ai 内置的公开 client id（与 pi 本身一致）；不新建 OAuth 应用。
- 长流程发生在 Dashboard 后端（浏览器回调端口在主机上监听；device code 由手机展示 code），
  手机端只做状态轮询。
