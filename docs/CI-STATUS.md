# CI 状态与已知问题

最后更新：2026-12-03，对应 commit `f0ba2da25`。

`ci.yml` 在这个 fork 上从未成功运行过一次。2026-12-03 这一轮修掉了其中三层，
以下是当前状态与剩余问题的定位，供接手者继续。

## 当前状态

`gh run view 47104236073` 的结果：

| Job | 状态 |
| --- | --- |
| `test (other)` | ✅ |
| `test (durable)` | ✅ |
| `mcp-conformance` | ✅ |
| `build-check` | ❌ |
| `test (chord)` | ❌ |
| `test (coding-agent)` | ❌ |

`build-check` 里的 `Bootstrap components and model data` 与 `Build` 两步已经通过，
失败发生在之后的 `Check`（跑测试）阶段。

## 这一轮修掉的问题

### 1. esbuild `Internal error: Expected id 1 but got id 0`

`scripts/bootstrap.mjs` 的 `typescriptEnv()` 往 `NODE_OPTIONS` 里塞了
`--import <tsx loader>`，而 `packages/ai` 的脚本自己已经是 `node --import tsx ...`，
于是每个 TypeScript 入口把 loader 加载了两次。

esbuild 的同步 transform 跑在 worker 线程上，靠自增 id 匹配回包。第二份模块在同一个
port 上又注册了一次 handler，一个请求被应答两次，下一次调用就读到上一次的回包：

```
call 1: ok
call 2: Internal error: Expected id 1 but got id 0
call 3: Internal error: Expected id 2 but got id 1
```

关键点：esbuild spawn worker 时传 `execArgv: []`，这能剥掉 CLI 上的 flag，**剥不掉
`NODE_OPTIONS`**。本地 tsx 缓存热、每个进程只做一次 transform，所以只在 CI 暴露。

修法：`typescriptEnv()` 不再注入 `NODE_OPTIONS`；另外给 CI 三个 job 加了
`ESBUILD_WORKER_THREADS: "0"` 兜底（源码 `node_modules/esbuild/lib/main.js:2088`
确认此开关存在，设为 `0` 后走 `runServiceSync`，无 MessagePort、无 id 校验）。

### 2. `official_pi` ref 缺失

`npm run check` → `check:release` → `manifest.mjs --check` 需要 `official_pi`，
而 `actions/checkout` 默认 depth=1 拿不到。`readOfficialPiBase` 用的是裸名
`rev-parse --verify official_pi^{commit}`，所以 refspec 必须落到 `refs/heads/`：

```yaml
- name: Fetch the official Pi base ref
  run: git fetch --depth=1 origin official_pi:refs/heads/official_pi
```

已在深度为 1 的 clone 里实测：fetch 前 `fatal: Needed a single revision`，
fetch 后解析到 `b9aae3596`，随后 `manifest.mjs --check` 输出
`3 manifest(s) valid; content verified for 1.8.1`。

### 3. `sync-versions.js` 跳过纯版本号

曾用一个「只接受纯 semver」的正则做过滤，方向反了：`1.0.0` 和 `^2.0.0` 都被放过，
而这两个都该被 pin 成当前版本（issue #10865 的目的就是不让 `^2.0.0` 装到不兼容的
workspace 版本）。现在改成负向过滤——只跳过非 registry spec（URL、`file:`、`git+`、
`npm:` alias、`*`、`latest`、`workspace:`）。

`apps/dashboard` 的 tarball pin 仍然保持原样，那是这个过滤存在的初衷。

### 4. bootstrap 在 build 之前构建 dashboard bundle

`ensureDashboardSelfhost()` 需要 `packages/coding-agent/dist/bundle/index.js`，那是
`npm run build` 的产物，但 CI 的顺序是 bootstrap → build。现在缺 SDK bundle 时记录
原因并跳过。

### 5. bootstrap 重复 hydrate 已提交的模型数据

数据提交进 git 之后，从 pinned catalog 重新 hydrate 就是拿一份不同的数据集覆盖它
（baseten 在仓库版本里同时有 GLM-5.2-Fast 和 GLM-5.3，pin 的版本只有 GLM-5.3）。
现在 `modelDataValid()` 通过就跳过。CI 里两个 `Restore pinned model data` 步骤一并删除。

## 剩余问题

### `loads tools, extensions, skills, and templates by default`

```
FAIL test/integrated/workbench/pi-rpc-process-provider.test.ts
AssertionError: expected [ '--mode', 'rpc', …(4) ] to include '--no-context-files'
  at extensions/test/integrated/workbench/pi-rpc-process-provider.test.ts:182:20
```

**本地跑同一个文件：27 passed，全过。** 所以是环境差异，不是断言错误。

排查方向：该测试通过子代理进程启动一个真实子进程并读它的 argv。CI 里可能
`extensions/node_modules` 或某个由 bootstrap 生成的文件状态不同，导致实际启动路径变了。
建议先在 CI 里打印被测进程的完整 argv，与本地对比。

### `interrupts an active Run without closing the Conversation`

同样出现在 `build-check` 的 `Check` 阶段，未单独定位。

### `test (coding-agent)` fixture 超时

```
Error: fixture process barrier timed out   (test/pitsien-config.test.ts:449)
Error: fixture synchronization timed out   (test/pitsien-config.test.ts:437)
```

`waitForFile` / `waitForLines` 各轮询 500 次、每次 10ms，即 5 秒上限。该测试只用临时
文件和子进程同步，不访问 git，所以与缺少 ref 无关。判断是 CI runner 上子进程启动较慢，
可考虑提高这两个 helper 的上限；改动前应先确认没有掩盖真实的挂起。

## 读测试结果时的注意事项

本轮多次被测试 reporter 的摘要行误导：TAP 输出是 `3 ok / 0 not ok`、退出码 0，
而摘要行显示成 `0 passed / 1 failed`。判断 CI 或本地测试是否通过时，**以退出码和
原始 `ok` / `not ok` 计数为准**，不要只看汇总行：

```bash
node --test scripts/sync-versions.test.mjs > /tmp/t.log 2>&1; echo "EXIT=$?"
grep -c '^ok ' /tmp/t.log; grep -c '^not ok' /tmp/t.log
```

## 与 PR #1 的关系

PR #1 的功能改动（会话列表显示最近活动）本身没有问题，评审发现的四处问题已修并验证。
上面这些 CI 修复是在同一个 PR 里顺带做的，因为 CI 全红时无法判断合并是否安全。