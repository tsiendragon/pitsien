# Dashboard UX 首轮优化

范围：已获用户同意的首轮交互修复，以及后续报告的 subagent 运行状态问题。

## 进行中

- [x] Clear：运行中需页内两步确认，普通状态保持一键行为。接手任务 `work_91e49d504fad2f43`；目标测试 3/3 通过，全量 151 文件 / 1480 测试通过，`npx tsc -b --noEmit` 通过，日志 `/tmp/fulltest.log`。
- [x] 搜索：streaming 时回调引用变化不重复滚动。任务 `work_a291edb7c27d079d`；`npx vitest run src/test/messageSearchJump.test.tsx` 4/4 通过，旧实现同测 3 失败。
- [x] 移动导航：Chat / Live Pi / Tasks / Settings + 更多，保留全部路由。独立验收 `work_73da2ec933dd5638`：17 项导航测试通过，`tsc -p tsconfig.app.json --noEmit` 通过，桌面导航未变；详见 `apps/dashboard/MOBILE_NAV_ACCEPTANCE.md`。320/390px 真机布局、安全区、虚拟键盘尚未实机验证。
- [x] Session 状态：后端 `backend/live-sessions/registry.ts` 现聚合 lineage 后代状态；临时断线保留 busy，重连快照清除旧 ownStatus。接手任务 `work_a813c87f0f93e07f`：目标测试 10/10，后端全量 1105 通过 / 1 跳过，`npm run typecheck:backend` 通过。

## 验收

- 各改动有针对性测试并通过，静态检查无新增问题。
- 移动端导航不删除路由，桌面导航保持不变。
- subagent 状态与列表显示采用同一事实来源，不仅修改显示文字。
- 独立复核关键产物后汇总，不提交 git。
