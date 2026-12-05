# 会话详情 Mock 复核 B：生产接入架构 / 数据真实性 / 回归风险

审查对象（未修改任何被审文件）：
- `apps/dashboard/android/app/src/main/java/com/sam/pidash/ui/mock/SessionDetailMock.kt`（964 行）
- `apps/dashboard/android/app/src/test/java/com/sam/pidash/SessionDetailMockScreenshotTest.kt`
- `apps/dashboard/android/docs/session-detail-mock-plan.md`
- 生产：`ui/live/NativeTranscriptCards.kt`、`ui/live/ActivityDetail.kt`、`ui/live/NativeActivityCard.kt`、
  `ui/live/ActivityDetailDialogs.kt`、`ui/live/SubagentWorkflowDialog.kt`、`ui/live/BackgroundCommandsDialog.kt`、
  `ui/live/LiveSessionScreen.kt`（topBar / rows / 详情弹层 / viewMode 区域）、
  `domain/model/TranscriptGrouping.kt`、`domain/model/LiveModels.kt`、`data/remote/LiveProtocol.kt`、
  `data/remote/LiveFeatures.kt`、后端 `backend/live-sessions/{compact,git-info}.ts`、
  `packages/coding-agent/src/core/bash-executor.ts`。
- 未运行任何测试（按要求）。

---

## 0. 结论先行

**同意**把 Mock 的**交互骨架**当基线：`正文结论 → 工具摘要卡 → 步骤列表 → 单项详情`，返回保留上下文，
复制有独立反馈，子代理另开一层。层级、密度、可读性这套判断是真问题，值得照此实现。

**不同意**照搬它的**数据形状与字段**：Mock 里有 4 类信息在当前协议下**不存在**，
照搬等于在生产里造假状态（详见 §1）。也不同意照搬它的弹层实现方式（§3）。

---

## 1. 现有工具数据到底有什么（核对结果）

### 1.1 `LiveTimelineItem`（`domain/model/LiveModels.kt:253-278`）是唯一步骤载体

字段全集：`id, role, text, timestamp, thinkingCount, toolName, isError, entryId, forkable,
channel, status, intermediate, images, toolCallId, toolArgs, toolArgsOmitted,
toolOutputOmitted, imagesOmitted`。

| Mock 需要的字段 | 生产是否有 | 来源 / 缺口 |
|---|---|---|
| `command` | **有（间接）** | `toolArgs` 里的 JSON `"command"`，由 `ActivityDetailDialogs.kt:51-58` 的 `toolArgsObject`/`text()` 解析；不是独立字段 |
| `description`（"说明"） | **有（间接）** | 同上，`toolArgs["description"]`；模型不写就没有 |
| `output` | **有** | `item.text`（toolResult 正文），`LiveProtocol.kt:227` 在 65 536 字符截断 |
| `durationLabel`（每步耗时） | **没有** | 协议里没有任何 per-call 起止时间。前台 tool call 的 `timestamp` 只有调用时间，且被 `put()` 合并后只留一个 |
| `exitCode` | **没有（前台）** | `LiveModels.kt:131` 的 `exitCode` 属于 `LiveBackgroundTask`，即"后台命令"feature snapshot；前台 toolResult 只解析 content 文本，`bash-executor.ts:30` 里存在的 exitCode 在 details 中，`LiveProtocol` 根本没读 details |
| `status` 成功/失败 | **有，且比 Mock 多两态** | `status ∈ done / running / error`，另有 `status != done` 的"状态未确认"（`ActivityDetailDialogs.kt:63`） |
| `title`（步骤标题） | **没有** | 生产用 `toolName` + 一行参数预览（`toolArgumentPreview`），没有人工标题 |

### 1.2 子代理消息：现有数据里**没有消息体**

`LiveSubagentWorkflow`（`LiveFeatures.kt:333-350`）只有
`agents: List<LiveSubagentRecord>(id, label, status, needsAttention, stalled, workflowId)` 与
`workflows: List<LiveWorkflowRecord>(id, label, status, currentStage, stageCount, taskTotal, taskDone, taskFailed)`。

`SubagentWorkflowDialog.kt` 明确写着"扩展未提供子 Agent 明细"、"只读：启动、重试、暂停和审批仍在 Pi Workbench 中操作"。
`decodeSubagentWorkflow` 对 workflow 子会话**故意不计入**（注释：避免一个 task 算两次）。

→ Mock 的 `author + "22 秒 · 只读" + Markdown 正文` 结构**无法从现有数据实现**，
不是"少一个字段"，是后端 feature snapshot 不自带内容。要做得先扩 `subagent-workflow` 或新增接口。

### 1.3 头部 `repo` 行：可以实现，但不是现在这样

`LiveGitInfo(root, branch, remoteUrl)`（`LiveModels.kt:37-43`，后端 `git-info.ts` 已做凭据脱敏）
挂在 `summary.git` 上。**信息存在**，只是 `LiveSessionScreen.kt:742` 当前副标题打的是
`projectName · model.id`。改成 `remoteUrl · branch` 有据可依，但要保留 `git == null`（非 git 目录）时的降级，
不能像 Mock 那样恒定显示 `github.com/tsien/finnote-web · feat/ci-cache`。

### 1.4 Mock 里的假统计（逐条）

- `totalDurationLabel = "6 分 46 秒"` 是**字面量**（`SessionDetailMock.kt` 的 `MockSessionDetailContent`），
  不是从 steps 求和（0.2+0.1+182+96+128=406.3s 只是碰巧对上）。搬进生产必须删掉整列，否则就是假统计。
- `summaryLabel = "$succeeded 成功 · $failed 失败 · $totalDurationLabel"`：计数是真的（从 steps 派生），
  耗时段假的。
- `contentDescription = "查看 5 个命令步骤"` 硬编码 5（两处），截图测试也断言 `"查看 5 个命令步骤"`。
- `MockStepStatus` 只有 `Succeeded/Failed`，无法表达 `running` 与"状态未确认"——而"进行中"是长会话里最常见的状态。
- `"重新运行"` 按钮：生产**没有**任何 re-run 协议能力，Mock 里老实退化成"复制命令"，但作为交互基线会让人以为下一步要做重跑。
- Composer 是假的（发送只出提示），生产的 composer 有 attachments / deliverAs / 语音，不作为规格。

### 1.5 唯一能拿到耗时/退出码的真实路径

`LiveBackgroundTask`（`LiveModels.kt:120-138`）：`command, startedAt, endedAt, exitCode, exitReason,
outputTail, outputBytes, outputTruncated, status`；`LiveFeatures.kt:256-258` 的 `elapsedSeconds`。
`BackgroundCommandsDialog.kt:83-110` 已经在显示 `elapsedSeconds + pid + exitCode + outputTail`。
→ 想先做"耗时 + 退出码"的详情，正确起点是**后台命令**这一层，而不是前台 tool call。

---

## 2. 分级问题清单

### Blocker（不解决就会出现假状态/假统计）

**B1. 每步耗时、退出码无数据源。**
Mock 的"步骤 3/5 · 失败 · 3 分 02 秒 · 退出码 1"是整个体验的核心信息，但前台 tool call 两者都没有。
必须以 1.5 为界：后台命令可显示真实 `elapsedSeconds/exitCode`；前台步骤只能显示
`toolName + 参数预览 + 状态`，耗时/退出码要么省略，要么先补协议（把 `details.exitCode` 经 `LiveProtocol`
透出），否则就是编造。

**B2. 子代理消息弹层无数据源。**
`LiveSubagentWorkflow` 不含消息体（1.2）。当前只能做"子 Agent / 工作流"只读清单。
若要按 Mock 呈现完整消息，属于后端能力缺口，必须单列依赖，不能在前端"先接上再补数据"。

**B3. 精简同步的 omitted 状态在 Mock 里完全缺席。**
生产默认走 compact（`LiveDetail.compact`），此时绝大多数步骤是
`toolArgsOmitted / toolOutputOmitted = true`，`toolOutput()` 返回"输出按需加载；点顶部「加载完整记录」"。
Mock 版详情永远有完整命令与输出 → 作为基线会直接错过**最常见**的真实状态，
接进去第一屏就是空白或死链接。接入前 Mock 必须补这三个状态：未加载 / 加载中 / 加载失败。

**B4. 弹层实现方式不同，且 Mock 自己承认是绕路。**
Mock 用两个 `ModalBottomSheet`（注释：因为"sheet 会保留创建时的状态"，所以列表与详情必须是两个 sheet，
详情用 `skipPartiallyExpanded=true` + `expand()` 强制到顶）。
生产是 `Dialog(usePlatformDefaultWidth=false)`（`ActivityDetail.kt`）+ `AlertDialog`（`StepDetailDialog`）。
换 sheet 会带进新的窗口/IME/返回键/滚动位置问题（截图测试为此专门用 `assertSheetIsLaidOut`、
关掉手动时钟等一堆规避），这是**新增回归面**，不是等价替换。要么明确"只复用视觉，不换载体"，
要么单独立项验证 sheet 在真实会话页（带 composer/IME/软键盘可见性）下的行为。

### Major

**M1. 三个详情面并存，重构边界未定义。**
现有实现已三套：`NativeStepCard` 内联展开（完整记录页）、`StepDetailDialog`（活动卡点击）、
`DetailTraceBlock`（两组折叠）。再加 Mock 的步骤列表 + 详情 = 四套。必须写清：
新层**替换**哪个、保留哪个、共享哪些 composable，否则必然漂移（`ActivityDetail.kt` 里
"so the feed and the full-record page can no longer drift" 的注释说明这个坑已经踩过一次）。

**M2. 摘要卡的容量行为没搬过来。**
活动卡是 `heightIn(max = 480.dp) + verticalScroll + testTag("activity-steps-window")` 的固定窗口；
Mock 摘要卡把 5 条全铺开且高度无限。真实会话里步骤数会是 20+，照 Mock 做会把 feed 撑成墙。

**M3. `MockStepStatus` 缺 running / unknown。**
`TranscriptRow.Steps.failed/running`、`ActivityDetailRow.Trace.failedCount/runningCount/unknownCount`
都已具备三态计数，Mock 的二分法与之冲突。摘要文案应直接派生自
`DetailTraceBlock` 已有的 `states`（"N 失败 / N 进行中 / N 状态未确认"），不要再发明一套。

**M4. 硬编码的 `contentDescription = "查看 5 个命令步骤"` + 测试断言 `"查看 5 个命令步骤"`。**
无障碍标签会被读屏念成谎言；测试也把它固定住了。派生为 `"查看 ${n} 个步骤"`。

**M5. `ui/mock` 在 `src/main/java` 下，会进 release 产物。**
964 行 + 5 个 `@Preview` 随 APK 发布（无 `@VisibleForTesting` 之类的边界）。建议挪到 debug sourceSet 或
`src/test`，否则"不进 AppNav"只是逻辑隔离，不是构建隔离。

**M6. "重新运行" 传达了一个不存在的能力。**
生产无 re-run 协议；`BackgroundCommandsDialog` 也只有"移到后台"。在基线里要么删掉，要么降级成
"复制命令"并在设计稿上标注"暂不支持重跑"。

**M7. 步骤列表的"未确认"与 stale 语义。**
`SubagentWorkflowDialog(stale)`、`BackgroundCommandsDialog(stale)` 都有"上次同步 · 只读"标记，
`LiveSessionScreen.kt` 还有 `cachedSnapshot` 横幅。Mock 没有"这是本机缓存/上次同步"的任何状态，
而真实场景里它极常见（离线、断连、compact）。

### Minor

- `copyPlainText(context, ...)` vs 生产 `rememberCopyText()`：两套剪贴板封装，接入时应统一。
- 截图测试断言绝对像素（`720x1280`、`bottom >= 1200f`、`top > 600f`、`top < 300f`）——Mock 专用可接受，
  **不要**把这套阈值搬进生产截图测试。
- 测试在 record 模式会覆写 `src/test/screenshots/*.png`（`recording` 判断处理得对，`verify` 不删文件，这点是对的）。
- Mock 的 `HighlightedCommand` 自带一套 token 高亮正则；生产已有 `codeTextStyle` / `CodeColors`。
  接入时应只保留一份着色实现（Mock 的 `commandTokenColor` 可整体丢弃，除非确认要命令高亮这个新特性）。
- 返回按钮 `onClick = {}`（有意惰性，合理）；但 `MockChrome` 的 `runState` 恒定"运行中"，
  与 `ActivityStatusPill` 的三态（failed/running/waiting）不对齐。
- `MockSessionDetailContent.meta` 用 `listOf("会话 #mock-42", "主 Agent 空闲", "上下文 32%")`——
  "主 Agent 空闲"与 "运行中" 自相矛盾（小瑕疵，但正是"假状态"的味道）。

---

## 3. 最小接入步骤（建议，按依赖排序）

1. **只抽视觉，不抽数据。** 新建/复用 `ui/live/` 下的 `StepListSheet`，入参是
   `TranscriptRow.Steps` 或 `ActivityDetailRow.Trace` + `List<LiveTimelineItem>`，
   **不是** `MockCommandStep`。步骤行 = `toolName` + `toolArgumentPreview(item)` + 三态状态点，
   **不显示耗时列**。
2. **详情直接复用 `StepDetailDialog` 的既有内容**（说明/命令/其他参数/输出/复制），
   增加"进行中 / 状态未确认 / 上次同步"分支。不要重写第二个详情。
3. **B3 先补**：`toolArgsOmitted / toolOutputOmitted / imagesOmitted` 三个状态 + "加载完整记录" 入口
   （`loadFullDetail()` 已存在）+ 失败提示（`fullDetailError` 已存在）。这一步做完再谈列表。
4. **摘要卡改成派生自 `TraceBlock` 的 states**：`"N 步 · M 失败 · K 进行中"`，容量沿用
   `heightIn(max = 480.dp)` 窗口；**不显示总耗时**。
5. **头部 repo 行**：`git == null` 时退回 `cwd` 末段，不要恒定 repo URL。
6. **耗时/退出码分两步**：
   (a) 先在后台命令面板（真实数据，1.5）里做"耗时 + 退出码 + 输出尾部"；
   (b) 若确实需要前台 per-call exitCode，再做 `LiveProtocol` 从 `result.details` 透出
   （`bash-executor.ts:30` 有来源），这是协议变更，单独立项。
7. **子代理**：保持 `SubagentWorkflowDialog` 只读清单；消息弹层标记为**外部阻塞**，
   待 `subagent-workflow` snapshot 或新接口提供消息体再启动。
8. **构建隔离**：`ui/mock` 移出 `src/main/java`（debug sourceSet / test sourceSet），并保留"不进 AppNav"。

---

## 4. 是否同意以 Mock 为交互基线

- **同意**：三级阅读路径、摘要卡的"先看结论再下钻"、详情里"说明 → 命令 → 输出 → 退出码"的次序、
  返回保留列表上下文、复制有独立反馈、子代理/步骤各自独立一层。这些是 Mock 最有价值的部分，
  生产目前没有等价体验（`NativeStepCard` 内联展开 + `StepDetailDialog` 是两跳，不是三级）。
- **不同意**：把 `durationLabel`、`exitCode`、`subagentMessages`、固定 `5 步`、
  `"重新运行"`、恒定 `repo/branch`、`"主 Agent 空闲"` 当作既有事实。这些必须按 §3 逐条判定
  "派生 / 省略 / 补协议 / 阻塞"。
- 判据：凡是 Mock 里的数字/状态，生产接入时必须能指到一个字段或一个 `count {}`。
  指不到的一律不显示——空字段优于假字段。

---

## 5. 复现（只读核对）

```bash
cd apps/dashboard/android
sed -n '253,278p' app/src/main/java/com/sam/pidash/domain/model/LiveModels.kt    # LiveTimelineItem 字段
sed -n '120,138p' app/src/main/java/com/sam/pidash/domain/model/LiveModels.kt    # exitCode 只在 LiveBackgroundTask
sed -n '51,70p'   app/src/main/java/com/sam/pidash/ui/live/ActivityDetailDialogs.kt  # command/description 从 toolArgs 解析
sed -n '333,352p' app/src/main/java/com/sam/pidash/data/remote/LiveFeatures.kt   # 子代理只有 label/status，无消息体
sed -n '77,130p'  app/src/main/java/com/sam/pidash/ui/live/ActivityDetailDialogs.kt # 未加载/空态文案
grep -n "totalDurationLabel\|查看 5 个命令步骤\|MockStepStatus" app/src/main/java/com/sam/pidash/ui/mock/SessionDetailMock.kt
```

未运行测试（按要求）。以上全部为静态阅读结论。