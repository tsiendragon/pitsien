# Live 默认活动页连续对话布局 — 实施结果

## 改动文件（仅本功能）
- 新增 `app/src/main/java/com/sam/pidash/ui/live/ConversationTimeline.kt`
  - 纯函数 `groupConversation(timeline) -> List<ConversationRow>`：`Message` / `Thinking` / `Tools`，
    严格按 `projectLiveTimeline` 顺序；工具连续段不被消息或回复跨界合并（单步也成一条摘要）；
    空 assistant 行（无正文/图片/错误/思考）不产生空行。
  - `ConversationTimeline`：默认 LazyColumn + 现有 `NativeMessageCard(compactUser, compactAssistant)`
    + 灰色摘要行 `ConversationToolSummary`（真实 N 步 / 失败 / 进行中 / 状态未确认 + `toolArgumentPreview`
    首个相关步骤，整行 mergeDescendants 语义、≥48dp、右侧 chevron）。
  - 摘要点击打开现有 `StepListSheet`（loading=`fullDetailLoading`、error=`fullDetailError`、
    加载按钮=`onLoadFullDetail`），步骤行再进现有 `StepDetailDialog`；compact 快照打开时复用同一 loader。
  - 思考仅 `thinkingBadge` 徽标文本；复制/引用/批注/真实分叉/长消息展开全部沿用 `NativeMessageCard`。
- 最小修改 `ui/live/LiveSessionScreen.kt`（+42/-3）：
  - 新增 `conversationRows = remember(timeline) { groupConversation(timeline) }`；
  - 活动分支优先渲染 `ConversationTimeline`（不再用 `NativeActivityCard`），旧 activities 分支仅作兜底；
  - `visibleCount/visibleTail` 在活动视角跟随会话行数，保持既有滚动跟随逻辑；
  - 顶栏（返回/标题/项目副行/活动·完整切换/菜单）、审批、附件、输入、后台、目标、完整视图均未改动。
- 新增测试 `app/src/test/java/com/sam/pidash/ConversationTimelineTest.kt`（16 项）。
- 新增截图 `app/src/test/screenshots/conversation-*.png`（10 张）。

未修改 voice / repository / offline / ComposerPill 等他人改动文件，未改版本号，未提交、未发布。

## 测试覆盖
顺序与多工具组（不串轮）、纯分组与计数（失败/进行中/未确认/focus digest）、
摘要→步骤列表→详情→逐层返回、compact 加载/错误、24 步单条摘要 + 列表滚动、
大字体 200%（48dp）、暗色、宽屏（600dp）、长回复展开、消息操作（复制/引用/批注/分叉）。

## 命令与结果
```
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME
./gradlew --offline :app:testDebugUnitTest --tests 'com.sam.pidash.ConversationTimelineTest' -Proborazzi.test.record=true
  -> BUILD SUCCESSFUL（16/16）
./gradlew --offline :app:testDebugUnitTest \
  --tests 'com.sam.pidash.ConversationTimelineTest' --tests 'com.sam.pidash.StepListSheetTest' \
  --tests 'com.sam.pidash.ActivityCardStyleTest' --tests 'com.sam.pidash.LiveCompleteTranscriptTest' \
  --tests 'com.sam.pidash.DetailTraceStyleTest' --tests 'com.sam.pidash.SessionChromeTest' \
  --tests 'com.sam.pidash.DesignTokenGuardTest'
  -> BUILD SUCCESSFUL
./gradlew --offline :app:assembleDebug :app:verifyRoborazziDebug --tests 'com.sam.pidash.ConversationTimelineTest'
  -> BUILD SUCCESSFUL（APK: app/build/outputs/apk/debug/app-debug.apk, 16.4 MB）
```
未运行 npm test。

## 未验证 / 限制
- 未在真机跑：对话阅读、滚动跟随、键盘/IME、返回手势、TalkBack 实播均未实测（仅 Robolectric 语义断言）。
- `LiveSessionScreen` 整体没有 UI 级测试（该文件无 Compose 测试挂载点）；其活动分支由
  `ConversationTimelineTest` 的组件级测试 + 编译/assembleDebug 覆盖。
- 截图是 Robolectric 渲染，非真实设备像素基线。