# 下一轮 Android 会话体验整合结果（未提交、未发布）

基线：5.94/build125 提交 `01c24e40b`。工作目录从 `<worktree>` 移至
`<repo>`（`/tmp` 是 98% 满的 tmpfs，Robolectric 会 ENOSPC），
已执行 `git worktree repair`，源码与 Git 状态保留。

## 最终验证（2026-12-06，均为 `--rerun-tasks` fresh run）

| 检查 | 结果 |
| --- | --- |
| `:app:testDebugUnitTest` | **859 tests / 0 failures / 0 errors / 0 skipped**（100 suites） |
| `:app:verifyRoborazziDebug` | 通过（全部截图基线已重录并逐张人工确认） |
| `:app:assembleDebug` | BUILD SUCCESSFUL，APK 16.58 MB |
| APK SHA-256 | `139efb6ca0ae0d2a8f1807e4733270986762dba61f86b3ca990b6cec4ded5946` |

## 已整合的功能

- 历史向前分页：服务端 `/entries?before&limit` 已接入；每页 ≤200、内存 4000 条上限、稳定 ID
  去重、会话切换/重连防串、前插保持滚动位置。
- 加密缓存：默认 64 会话 / 全局 128 MiB / 每会话 16 MiB；保留用户已持久化值；图片不缓存。
- 启动：`cacheLoading` 覆盖磁盘读取窗口；有缓存先显示，失败保留并标「上次同步」。
- 子 Agent / 工作流：摘要位于对话末尾，真实状态/阶段/任务计数；运行呼吸灯；stale 不冒充实时；
  失败红叉 + 文字；无正文明确「接口未提供输出正文」。
- Goal：标题副行小入口，真实 active/paused/complete 与待处理提示。
- Markdown：表格真实对齐（统一列宽 + 对齐生效）、窄表铺满正文列、宽表可横滑并有文字提示、
  长单元格换行不裁切；代码块等宽/高亮/复制/长代码全文；预览按块边界裁剪。

## 本轮修掉的真实缺陷（都有失败证据）

1. **表格整体被居中裁切**（截图发现，原测试全绿却没抓到）：`requiredWidth` 溢出被父级居中，
   grid 起点 x=-110，「MarkdownParser.kt」显示成「ownParser.kt」、首列表头「文件」不可见。
   修法：`TableViewport` 改为显式 `Layout`（子节点按 `Constraints.Infinity` 测量，
   `placeRelative(-scroll, 0)`），并新增 `shrinkToFit` 只从已换行列回收宽度。
2. **列宽 clamp 只比较未应用**：`measureColumns` 现在真正 `.coerceIn(56.dp, 240.dp)`。
3. **横滑在 Robolectric 下不可观察**：`horizontalScroll` 的语义 bounds 被裁剪成静止值；
   改为 `draggable + ScrollState + Modifier.offset` + draw 阶段 `clipRect`，并补
   `horizontalScrollAxisRange`/`scrollBy`，无障碍滚动同样可用。
4. **单元格文字未填满列宽**：`textAlign` 永远无效（同列 60 vs 17）；`TableCell` 内
   `fillMaxWidth()` 后 start/center/end 才真正生效。
5. **`splitRow` 边界管道**：`|| a | b ||` 曾解析成 4 列，现按连续边界管道纠正。
6. 新增 `noCellDrawsItsTextOutsideItsOwnBox`：断言网格从视口左缘开始、每格文字不被裁切，
   专门防止第 1 条复发。

## 测试基础设施修正

- `app/build.gradle.kts`：`unitTests.all { maxHeapSize = "1g" }`。200% 字号截图会在
  `DataBufferInt.<init>` 处 OOM，默认堆不够。
- **Gradle 缓存陷阱**：`testDebugUnitTest` 可能 UP-TO-DATE 并恢复旧 test-results XML，
  读到过期坐标。验证一律 `rm -rf app/build/test-results/testDebugUnitTest` + `--rerun-tasks`。

## 仍需真机验收

历史分页滚动惯性、离线缓存命中、系统大字体、TalkBack 朗读表格/代码、WebView HTML 预览与
PDF 渲染、冷启动骨架时序。JVM/Robolectric 结果不能替代这些。

未改版本、未提交、未发布；线上最新仍是 5.94/build125。