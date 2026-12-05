# Android 长回复全文弹层 — 收尾状态（部分完成，未提交）

## 已完成

### 1. 链接测试落到真正的 InlineText / MarkdownBody 单元集成测试
新文件 `app/src/test/java/com/sam/pidash/ui/markdown/MarkdownInlineLinkTest.kt`（6 例，全绿）：

- `tappingTheLinkLabelOpensItsUrl` — 短文 `见 [文档](https://example.com/doc)`，点「文」字形 → `onOpenUrl("https://example.com/doc")`
- `tappingTheProseBesideTheLinkOpensNothing` — 同一行点「见」不触发，再点「文」仍触发（证明是瞄着点，不是整行/整段中央碰运气）
- `theLastCharacterOfTheLinkIsStillInsideIt` — 链接最后一个字仍在 link 区间内
- `aRelativeLinkInProseOpensThePathCallbackNotTheUrlOne` — `[配置](docs/config.md)` 走 `onOpenPath`，不污染 `onOpenUrl`
- `aBareUrlIsTappableAtItsOwnGlyphs` — 裸 URL 同样可点
- `everyParagraphKeepsItsOwnLink` — 两段各含链接，点第二段只开第二个

支撑 `app/src/test/java/com/sam/pidash/ui/markdown/TextLayoutProbe.kt`（测试专用，未新增任何生产 API）：

- `textLayoutResult()`：用 Compose 标准语义动作 `SemanticsActions.GetTextLayoutResult` 取回渲染器自己 hit-test 用的 `TextLayoutResult`（不是重新 measure，所以坐标必然与生产一致）。
- `charIndexOf(text)`：在真正被布局的 AnnotatedString 里找字符下标，找不到直接 fail 并打印渲染文本。
- `glyphPoint(index)`：**取字符框 1/4 处，不是中心**。实测 Robolectric 下 `getOffsetForPosition` 吸附到最近光标边界，行末字符的中心正好压在尾随光标上会解析成「下一个字符」；1/4 处稳定落在该字形两个光标之间。
- `tapCharAt(index)`：`performTouchInput { click(glyphPoint) }`。

## 未完成（唯一的剩余缺口）

`ConversationTimelineTest.theSheetCopiesTheBodyAndPassesLinksThrough` 仍然失败，但失败点已经后移：
现在能滚动到 `见 文档` 并拿到真实 layout，**弹层内的这点坐标点击没有触发 `onOpenUrl`**（`opened` 为 null），
而同一套 helper 在裸 `MarkdownBody` 里 6/6 通过。

已排除：截图/record（无关）、节点匹配（`onNodeWithText(..., substring = true)` 已命中）、
链接解析（`MarkdownParserTest` 与上面 6 例都证明 span 正确）。

最可能的差异：弹层正文 `MarkdownBody` 在 `verticalScroll` + `ModalBottomSheet` 里，节点有滚动/位移，
`performTouchInput` 的 offset 在该节点坐标系与实际指针坐标之间不一致（裸用例无滚动、无弹层位移，所以看不出）。
下一次应打印该节点的 `boundsInRoot`、`positionInRoot`、`layout.size`，以及
`layout.getOffsetForPosition(tappedOffset)` 的返回值，确认 offset 是否被卷入了滚动位移；
再据此改用 `percentOffset`（按节点尺寸比例）或减去父级滚动量后点击。

**不该做的事**：点整段中央冒充、删掉链接断言、或把该用例改成弱断言。当前它失败，
故意保留为未通过的真实缺口，没有做假通过。

## 已生成并保留的截图（record 已跑过）
`app/src/test/screenshots/`：`conversation-message-expand-large-font.png`、
`conversation-message-full-text.png`、`conversation-message-full-text-large-font.png`、
`conversation-message-full-text-dark.png`。

## 本轮记录过的验证

- `./gradlew --offline :app:testDebugUnitTest --tests 'com.sam.pidash.ConversationTimelineTest' -Proborazzi.test.record=true`
  → 28 例 1 失败（`theSheetCopiesTheBodyAndPassesLinksThrough`），3 个截图失败随 record 消失。
- `--tests 'com.sam.pidash.ui.markdown.MarkdownInlineLinkTest'` → BUILD SUCCESSFUL（6 例）。
- 改完断言后 `ConversationTimelineTest` 不带 record：29 例 1 失败，仍是同一用例，失败点从「找不到节点」变成「点击未触发回调」。

## 未运行
`TextCopyTest`、`LiveCompleteTranscriptTest`、`assembleDebug`。未跑全量 `npm test`，未提交、未发布。
未触碰工具单行摘要改动与步骤链接透传（`NativeTranscriptCards.kt` / `NativeStepCard` 保持现状）。

## 下一步（单条）
在 `LinkHitProbeTest` 里打印弹层内文本节点的 `boundsInRoot` / `positionInRoot` 与
`getOffsetForPosition` 映射，确定滚动位移，然后修 `ConversationTimelineTest.kt` 的那一处点击坐标；
之后跑 `ConversationTimelineTest`、`TextCopyTest`、`LiveCompleteTranscriptTest`。