# 移动端导航补丁 · 独立验收记录

日期：2026-12-04　范围：仅验收，不扩展实现（未修改任何产品代码/测试）。

## 改动面

- `frontend/src/App.tsx`（已修改，+10/−16 净变化）：内联 `<nav>` 替换为 `<MobileTabBar items={visibleNav} isActive={isNavActive} onNavigate={navigate} hidden={keyboardOpen || isNativeApp}>`，
  子节点 `PendingConfirmationBadge collapsed` / `SupervisorAgentSidebarButton` 原样保留。
- `frontend/src/components/MobileTabBar.tsx`（新增，183 行）：`splitMobileNav` + 底栏 + “更多” sheet。
- `frontend/src/test/AppMobileNav.test.tsx`（新增，138 行）、`frontend/src/test/MobileTabBar.test.tsx`（新增，155 行）。

## 结论：通过（附 1 项非阻塞 a11y 观察）

| 验收点 | 结果 | 证据 |
| --- | --- | --- |
| 桌面导航未变 | 通过 | `<aside className="pidash-sidebar hidden md:flex …">` 与 `groups.map` 渲染逻辑零改动；`App.test.tsx` 中 “renders nav items / primary navigation” 仍通过 |
| 移动端核心入口 | 通过 | 底栏按钮序列断言为 `Chat, Live Pi, Tasks, Settings, 更多` |
| “更多”保留全部路由 | 通过 | 溢出 11 项逐一点击并断言目标页面渲染：会话总览/工作监督台/Cost·Time/System/Memory/Repos/Extensions/Logs/服务/Jobs/表情包；`splitMobileNav` 另有“无丢失”不变量测试 |
| 任务禁用时降级 | 通过 | `tasks` 缺失时主栏为 3 项且不凭空生成条目 |
| 面板选中态 | 通过 | 底栏 `aria-current="page"`；sheet 内当前项 `aria-current="page"` + `bg-accent-subtle` |
| Esc 关闭 | 通过 | 关闭后仍停留原页面（`/logs` 内容仍在），焦点回到“更多”按钮 |
| 遮罩点击关闭 | 通过 | 点面板内部（Tools 分组标题）不关闭；点遮罩关闭 |
| 焦点行为 | 通过 | 打开时焦点进入面板；Esc/关闭按钮后回“更多”；从条目跳转后不回焦（避免抢焦点） |
| 其他入口兼容 | 通过 | `/tasks/events`、`/live-sessions/graph` 路由仍可达 |

## 实际执行的命令与结果

```
cd frontend
node ./node_modules/vitest/vitest.mjs run src/test/AppMobileNav.test.tsx src/test/MobileTabBar.test.tsx
# exit=0 · Test Files 2 passed (2) · Tests 17 passed (17) · Duration 2.58s
# 日志：/tmp/accept/vitest-mobile.log（含 verbose 逐条：/tmp/accept/vitest-verbose.log）

node ./node_modules/typescript/lib/tsc.js -b --noEmit            # exit=0
node ./node_modules/typescript/lib/tsc.js -p tsconfig.app.json --noEmit   # exit=0（0 行输出）

npx eslint src/App.tsx src/components/MobileTabBar.tsx \
  src/test/AppMobileNav.test.tsx src/test/MobileTabBar.test.tsx   # ✓ No issues found
```

### tsc 可信度说明（重要）

`tsc -b --noEmit` 的 `✓ Build successful (0 units compiled)` 不能单独当作类型证据：
`--verbose` 显示 `tsconfig.app.json is out of date because output file 'src/App.js' does not exist`，
但该配置 `noEmit: true`，所以增量构建实际未编译任何文件。因此补充执行了
`tsc -p tsconfig.app.json --noEmit`（真正全量检查，exit=0），并做了**阳性对照**：
临时写入 `src/__tmp_typeprobe.tsx`，传 `hidden="yes"` 得到
`error TS2322: Type 'string' is not assignable to type 'boolean | undefined'`（exit=2），
确认检查确实生效后已删除该临时文件。

已知边界：`tsconfig.app.json` 的 `exclude` 含 `src/test`，故两个新增测试文件不在项目类型检查范围内；
用临时包含配置单独检查时仅报出**既有**的 `src/test/helpers.tsx:16`（`preloadedState` 中 `dashboard` 键，与本补丁无关），
新测试文件本身无类型错误。

## 观察（非阻塞，未修改）

1. `/live-sessions/gallery` 与 `/live-sessions/graph` 下底栏同时有 **2 个** `aria-current="page"`
   （`Live Pi` 与 `更多`），因为 `App.isNavActive` 把 `/live-sessions` 判为任意 `/live-sessions/*` 活跃，
   而 gallery 又在溢出里。语义上是“父项 + 自身都选中”，不算路由/功能缺陷，但严格 a11y 只应有一个 current。
   复现：临时探针（已删除）输出 `["Live Pi","更多"]`，数据见 `/tmp/probe-out.json`。

## 未做的验证

- **未做真机 / 视口截图验证**：320px 与 390px 下底栏不换行、sheet 高度 `max-h-[70dvh]` 滚动、
  `env(safe-area-inset-bottom)` 安全区、iOS 虚拟键盘弹出时 `hidden` 效果、原生壳（`isNativeApp`）内隐藏，
  这些只能靠人工/截图确认，本次未执行。
- 未跑全量前端套件（按要求跳过耗时套件）；仅额外跑了 `src/test/App.test.tsx`（1 passed）确认桌面导航回归。
- 未验证深链直达“更多”内路由后 sheet 的滚动定位（未要求）。

## 可复现命令

```
cd /home/tsien/repos/pitsien/apps/dashboard/frontend
node ./node_modules/vitest/vitest.mjs run src/test/AppMobileNav.test.tsx src/test/MobileTabBar.test.tsx
node ./node_modules/typescript/lib/tsc.js -p tsconfig.app.json --noEmit
```

注：本机 `npx` 包装层会吞掉/改写部分输出（只回 “✓ Build successful”“✅ N passed”），
需要原始日志时直接用 `node ./node_modules/<pkg>/…` 调用。