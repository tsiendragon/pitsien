# REL595 Markdown 表格修复（未完成，交接）

Worktree：`apps/dashboard/android`
环境：`JAVA_HOME=$JAVA_HOME`、`ANDROID_HOME=$ANDROID_HOME`、不设
`GRADLE_USER_HOME`、全部 `--offline`。

## 关键陷阱（先读这条，否则会白跑几十分钟）

Gradle 的 `:app:testDebugUnitTest` 在部分运行下会报 `UP-TO-DATE` 并从 build cache **恢复旧的
test-results XML**，于是你看到的失败/`println` 全是**上一次**的。判断方法：看
`app/build/test-results/.../TEST-*.xml` 的时间戳，或直接
`app/build/tmp/kotlin-classes/debug/.../MarkdownParser.class` 是否含新代码
（`javap -p -c` 查 `removeAt`）。

**每次必须**：

```bash
rm -rf app/build/test-results/testDebugUnitTest
./gradlew --offline :app:testDebugUnitTest --tests '...' --rerun-tasks
```

（本次已两次被误导：源码修改后 `compileDebugKotlin` 仍 UP-TO-DATE、`testDebugUnitTest`
UP-TO-DATE，报告里是旧坐标。）

## 已确认的真实缺陷（复现命令如上，29 tests / 7 failed）

1. `MarkdownBody.kt` `TableCell`：`Box(Modifier.width(width).padding(...))` 里的 `InlineText`
   没有被要求填满内容宽度，`Text` 按自身字形宽度收窄 → 同列宽 60 但单元格节点只有 17/16。
   修法：单元格内 `Modifier.fillMaxWidth()`（`Box` 已有 `width(width)`），
   `Text(..., textAlign=…)` 才能真正生效。
2. `MarkdownBody.kt` `TableBlock`：`Column(Modifier.width(gridWidth))` 未 `fillMaxWidth`
   且 `gridWidth` 是按比例缩放后的和（669 < 720）→ 窄表不铺满阅读列（要求 ≥ 根宽 720）。
   修法：可放下时末列拉伸到 `available - separators - Σ(其余列)`，或整网格 `fillMaxWidth`
   并把余量给最后一列；`overflowing` 用 `total + separators > available` 判断。
3. `MarkdownBody.kt` 横向滚动**在 Robolectric 下无效**：
   - `horizontalScroll` 的 `ScrollBy` 语义动作调用后 `ScrollState.value` 不变
     （probe：`afterScrollBy` 坐标不动）；`swipeLeft()` 在**任何** `horizontalScroll`
     容器上（含 `SelectionContainer` 内、含最小复现）都能让 `state.value` 直接跳到 `maxValue`，
     但**外层**节点的 `boundsInRoot` 不变，只有被平移的子节点 `positionInRoot` 变负（最小复现：
     `unclipped=-100.dp`，`positionInRoot=-200px`）。
   - 结论：`fetchSemanticsNode().boundsInRoot` 是**裁剪后**边界，不能用来断言滚动；
     用 `Modifier.offset { IntOffset(-state.value, 0) }` 手工平移或改用
     `getUnclippedBoundsInRoot()`/`positionInRoot` 才有可观察位移。测试断言
     （`aWideTableScrollsSidewaysAndSaysSo` 的 `after < before - 1f`）在现有实现上不可能通过，
     需要让网格真的平移（自定义 scroll 容器）或改造实现使其子节点位置可观察。
4. `MarkdownParser.splitRow`：已重写（去掉 head/tail 边界 `|`、结果去掉空尾列但保留真正的
   空单元格、`||`/`|` 边界处理），**未验证**（被上面的缓存坑住）。
5. `MarkdownParser.parseSpans` 块边界：探针显示 fence span 是 `startLine=4, endLine=7`
   （4 行，含结束 fence），与测试期望一致；而测试报 `expected 3 but was 4` ——
   **该失败是旧的运行结果**，重跑后需重新确认是否还存在（4 个 span 的可能来源是空白行
   或 `收尾段落` 前的空行被当块）。用 `ParserScratchTest` 同样被缓存坑住，需 `--rerun-tasks`。
6. `columnWidthsAreClampedToTheReadableRange`：长文本节点出现 2 个是因为**表头行与数据行各一个
   节点**（同一文本出现在 80 个 x 的表头 + 数据行）。测试用 `onNodeWithText(...).fetchSemanticsNode()`
   断言"每格一个可断言节点"，需要保证**同一文本在每个单元格只产生一个可断言语义节点**，
   即单元格内不要拆成多个 `Text`（当前实现只有一个，但 `InlineText` 的 tappable 切分会生成
   多个 span —— 若正文含 URL/路径会被拆）。先确认旧/新结果再动。

## 已改动的文件（未验证）

- `app/src/main/java/com/sam/pidash/ui/markdown/MarkdownParser.kt`
  - `splitRow` 重写（边界 `|` 统一在扫描后处理）。
  - `MdBlockSpan` 文档补充"endLine 不含尾随空行"；fence 关闭行注释。
  - **`compileDebugKotlin` 已通过**（2026-12-06 02:04 的 class 含新字节码），单测未跑通验证。

## 下一步（fresh run 直接执行）

```bash
cd apps/dashboard/android
export JAVA_HOME=$JAVA_HOME ANDROID_HOME=$ANDROID_HOME PATH=$JAVA_HOME/bin:$PATH
unset GRADLE_USER_HOME
rm -rf app/build/test-results/testDebugUnitTest
./gradlew --offline :app:testDebugUnitTest --rerun-tasks \
  --tests 'com.sam.pidash.ui.markdown.MarkdownTableTest' \
  --tests 'com.sam.pidash.ui.markdown.TableProbeTest'
```

然后按上面第 1–3 条改 `MarkdownBody.kt`（单元格 `fillMaxWidth`、窄表末列拉伸、横向滚动
可观察位移），再跑：

```bash
./gradlew --offline :app:testDebugUnitTest --rerun-tasks \
  --tests 'com.sam.pidash.ui.live.TranscriptPreviewTest' \
  --tests 'com.sam.pidash.TextCopyTest' \
  --tests 'com.sam.pidash.ui.live.ConversationTimelineTest' \
  --tests 'com.sam.pidash.ui.markdown.MarkdownInlineLinkTest'
./gradlew --offline :app:assembleDebug
```

约束：不改断言/不放宽 expected；不提交、不发布、不改版本；不动 history/goal/voice/offline 文件。