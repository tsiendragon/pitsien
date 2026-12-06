# Android inline math overlap — partial result (budget cut)

## Root cause (measured, not assumed)

Compose draws a line at exactly `lineHeight`. A `Placeholder` taller than that is laid out
**outside its own line box**: the line boxes do not grow, so the formula's pixels are drawn over
the neighbouring lines. This is the overlap in the screenshot.

Evidence, from `MathProbe4Tmp` / `MathProbe5Tmp` / `MathProbe6Tmp` (Robolectric, `w360dp-h800dp-xhdpi`,
`density = 2.0`), paragraph style `PiType.body` (`fontSize = 15sp`, `lineHeight = 22sp`):

- placeholder 51 px tall, plain `lineHeight = 22.sp`:
  `placeholder = 28..79`, line bands `0..45 / 45..89 / 89..133`. The box **spans two lines**
  (`contained = false`).
- same placeholder, no `lineHeight` at all: `placeholder = 45..165`, band `45..175`,
  `contained = true` (line 1 grew from 44 px to 130 px).
- placeholder 120 px, `lineHeight = 60.sp`: box `35..155`, bands `0..62 / 62..182` — still
  `contained = false`, i.e. raising `lineHeight` only works once it reaches the formula height.
- real answer paragraph at `fontScale = 2f`: `placeholder[0] = 0.0, -14.0, 1604.0, 143.0` — its
  `top` is **negative**, above the paragraph's own origin. That is the formula floating over the
  line before it, exactly as in `markdown-math-large-font.png`.

Why raising `lineHeight` fixes it: `LineHeightStyleSpan.chooseHeight` **overwrites**
`FontMetricsInt.ascent/descent` with the `lineHeight`-derived values
(`calculateTargetMetrics` in `androidx.compose.ui.text.android.style.LineHeightStyleSpan`,
ui-text 1.7.5). When `lineHeight` is unspecified there is no span, and Android's normal
placeholder-driven ascent allows the line to grow to fit the placeholder.

So the layer that was wrong is the **placeholder height vs. paragraph line-height** contract, not
the parser and not the KaTeX bitmap.

## Fix applied (2 files)

`MathView.kt`
- `InlineMathContent` now returns `InlineMath(content, heightPx)` instead of a bare
  `InlineTextContent`, so the paragraph can learn the real formula height. The placeholder box and
  the drawn box are still the same `MathLayout`, so reserved and drawn sizes cannot disagree.

`MarkdownBody.kt`
- new `internal fun withRoomForInlineMath(style, formulaHeightsPx, density)`: raises
  `style.lineHeight` to the tallest formula in the paragraph (in sp, via the current `Density`),
  and returns the style untouched when empty or when the existing line height already fits, so a
  paragraph without formulas keeps its normal rhythm.
- `InlineText` threads it into `Text(style = ...)`; `inlineContent = mathInline.mapValues { it.value.content }`.
- added `import androidx.compose.ui.unit.TextUnit`.

Status: `./gradlew :app:compileDebugKotlin` → **BUILD SUCCESSFUL**.

## NOT done / unverified

1. **Unit tests were not run to green.** `:app:compileDebugUnitTestKotlin` is currently broken by
   *another session's untracked files* (`app/src/main/java/com/sam/pidash/ui/live/VoiceHoldFab.kt`,
   `VoiceHoldGesture.kt`, `app/src/test/java/com/sam/pidash/VoiceHoldFabTest.kt` — errors like
   `Unresolved reference 'awaitFirstDown'`, `'activityRule'`, `'TYPE'`). They are outside my
   allowed file set, so I did not touch them. `MarkdownMathTest` / `MarkdownMathRenderTest` could
   therefore not be executed after the change.
2. **No regression test was added yet** for the overlap. The intended assertion is:
   every `TextLayoutResult.placeholderRects` entry is contained in a single line band
   (`getLineTop(l) <= rect.top && rect.bottom <= getLineBottom(l)`), for both `fontScale = 1f` and
   `2f`, on the screenshot's real answer. `contained = false` today, `= true` with the fix.
3. **No device verification.** The real `WebViewMathRenderer`/KaTeX path never runs under
   Robolectric; nothing here claims real KaTeX output was seen. `markdown-math*.png` screenshots
   are produced by the `FakeMathRenderer` double and must not be read as proof.

## Temporary probe files to delete (scratch, not part of the change)

`app/src/test/java/com/sam/pidash/ui/markdown/`: `MathProbeTmp.kt`, `MathProbe2Tmp.kt`,
`MathProbe3Tmp.kt`, `MathProbe4Tmp.kt`, `MathProbe5Tmp.kt`, `MathProbe6Tmp.kt`,
plus generated `app/src/test/screenshots/tmp-probe-*.png`.

## Next step for a fresh run

Delete the probe files, wait for (or ask the other session about) `VoiceHoldFab*`, then add the
`placeholderRects` containment assertions to `MarkdownMathRenderTest.kt` and run:

```
cd apps/dashboard/android   # from the repository root
export JAVA_HOME="$JDK17" ANDROID_HOME="$ANDROID_SDK"
PATH=$JAVA_HOME/bin:$PATH ./gradlew :app:testDebugUnitTest \
  --tests "com.sam.pidash.ui.markdown.MarkdownMathTest" \
  --tests "com.sam.pidash.ui.markdown.MarkdownMathRenderTest"
```