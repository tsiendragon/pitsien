package com.sam.pidash.ui.markdown

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A typesetter that reports measurements instead of pixels, and counts every call.
 *
 * Robolectric has no working KaTeX page — a WebView there does not execute JavaScript, so a real
 * typesetting pass would produce nothing to assert. Injecting this double through
 * [LocalMathRenderer] keeps the *layout* contract (placeholder width, centring, fallback, cache
 * reuse, large fonts) honest without pretending the WebView was exercised: that part is listed as
 * device-only in `docs/markdown-math-result.md`.
 *
 * The size model is deliberately naive and deterministic — 0.55 × font size per character, 1.7 ×
 * font size per line — so a test can predict a box and prove which request produced it.
 */
private class FakeMathRenderer(
    private val failFor: (String) -> Boolean = { false },
) : MathRenderer {
    var calls = 0
        private set
    /** Every distinct request asked for, in order. */
    val requests = mutableListOf<MathRequest>()

    override fun render(request: MathRequest): MathLayout {
        calls++
        if (request !in requests) requests += request
        if (failFor(request.tex)) return failedLayout(request)
        val width = (request.tex.length * request.fontSizePx * 0.55f).roundToInt().coerceAtLeast(1)
        val height = (request.fontSizePx * if (request.display) 2.4f else 1.7f).roundToInt().coerceAtLeast(1)
        return MathLayout(request, width, height)
    }
}

/**
 * Formulas in a rendered transcript.
 *
 * The assertions read node bounds and the file-line boundaries, not "something is visible": a
 * formula that is drawn but left-aligned, or typeset twice per recomposition, is still visible —
 * it is just wrong. Where a Robolectric limitation exists it is written down instead of being
 * papered over with a weaker assertion.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class MarkdownMathRenderTest {
    @get:Rule val compose = createComposeRule()

    private val screenshotTex =
        """H = \sum_{i<j}(1+\epsilon_{ij}), \mathbf{s}_i\cdot\mathbf{s}_j, \qquad \sum_{i<j}|\epsilon_{ij}|\le 10^{-3}."""

    private fun render(
        markdown: String,
        renderer: MathRenderer,
        scale: Float = 1f,
        dark: Boolean = false,
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = scale),
                LocalMathRenderer provides renderer,
            ) {
                PiDashTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            MarkdownBody(markdown, style = PiType.body)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /* ------------------------------------------------------------------ inline */

    @Test
    fun inlineMathSharesTheParagraphWithItsText() {
        val renderer = FakeMathRenderer()
        render("面积是 \$x^2+y^2\$ 平方", renderer)
        // The prose around the formula is still one paragraph node, formula included.
        compose.onNodeWithText("面积是", substring = true).assertExists()
        compose.onNodeWithText("平方", substring = true).assertExists()
        // One typeset, at the paragraph's font size, in the inline (non-display) style.
        val request = renderer.requests.single()
        assertEquals("x^2+y^2", request.tex)
        assertFalse("inline maths must not use the display style", request.display)
        val expected = with(compose.density) { PiType.body.fontSize.toPx() }
        assertEquals(expected.toDouble(), request.fontSizePx.toDouble(), 0.5)

        // The formula sits on the paragraph's own line, not below it: its box is inside the
        // paragraph's vertical extent.
        val paragraph = compose.onNodeWithText("面积是", substring = true).getUnclippedBoundsInRoot()
        val formula = compose.onNodeWithTag(MathInlineTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val paragraphTop = paragraph.top.value
        val paragraphBottom = paragraph.bottom.value
        assertTrue(
            "formula ${formula.top.value}..${formula.bottom.value} must be inside $paragraphTop..$paragraphBottom",
            formula.top.value >= paragraphTop - 1f && formula.bottom.value <= paragraphBottom + 1f,
        )
    }

    @Test
    fun inlineMathDoesNotStretchTheLineBeyondItsFontSize() {
        val renderer = FakeMathRenderer()
        render("前 \$\\frac{1}{2}\$ 后", renderer)
        val paragraph = compose.onNodeWithText("前", substring = true).getUnclippedBoundsInRoot()
        val formula = compose.onNodeWithTag(MathInlineTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        // A single-line paragraph grows past the base line height at most by the formula's own
        // height; it must not become a two-line block.
        val lineHeight = PiType.body.lineHeight.value
        assertTrue(
            "paragraph height ${paragraph.height.value}dp should stay within one formula of $lineHeight dp",
            paragraph.height.value <= lineHeight + formula.height.value + 4f,
        )
    }

    @Test
    fun tallInlineMathExpandsItsOwnLineAtNormalFontScale() = assertTallInlineMathExpandsItsOwnLine(1f)

    @Test
    fun tallInlineMathExpandsItsOwnLineAtLargeFontScale() = assertTallInlineMathExpandsItsOwnLine(2f)

    private fun assertTallInlineMathExpandsItsOwnLine(scale: Float) {
        val renderer = FakeMathRenderer()
        val formula = "\\frac{1}{2}\\sum_{i<j}\\epsilon_{ij}^2"
        render("前文 \$$formula\$ 后文，继续写正文让它在公式之后换到下一行。", renderer, scale)
        val layout = compose.onNodeWithText("前文", substring = true).textLayoutResult()
        assertTrue("scale=$scale must exercise a following prose line", layout.lineCount >= 2)
        assertEquals("math paragraphs must let Android grow their lines", TextUnit.Unspecified, layout.layoutInput.style.lineHeight)
        assertFormulaLinesDoNotOverlap(layout, "scale=$scale")
    }

    private fun assertFormulaLinesDoNotOverlap(layout: TextLayoutResult, label: String) {
        val formulas = layout.placeholderRects.mapIndexedNotNull { index, rect ->
            rect?.let { index to it }
        }
        assertTrue("$label must contain an inline formula", formulas.isNotEmpty())
        formulas.forEach { (index, rect) ->
            assertTrue("$label placeholder[$index] must not be empty: $rect", !rect.isEmpty)
            val containingLines = (0 until layout.lineCount).filter { line ->
                layout.getLineTop(line) <= rect.top && rect.bottom <= layout.getLineBottom(line)
            }
            if (containingLines.size != 1) {
                val bands = (0 until layout.lineCount).joinToString { line ->
                    "$line:${layout.getLineTop(line)}..${layout.getLineBottom(line)}"
                }
                fail("$label placeholder[$index]=$rect must fit exactly one line; bands=$bands")
            }
            val line = containingLines.single()
            assertNotNull(layout.placeholderRects[index])
            for (other in 0 until layout.lineCount) {
                if (other == line) continue
                val overlaps = rect.top < layout.getLineBottom(other) && rect.bottom > layout.getLineTop(other)
                assertTrue(
                    "$label placeholder[$index]=$rect on line $line overlaps line $other " +
                        "${layout.getLineTop(other)}..${layout.getLineBottom(other)}",
                    !overlaps,
                )
            }
            if (line + 1 < layout.lineCount) {
                assertTrue(
                    "$label following line must start below placeholder[$index]",
                    layout.getLineTop(line + 1) >= rect.bottom,
                )
            }
        }
    }

    /* ------------------------------------------------------------------ display */

    @Test
    fun displayMathIsItsOwnCentredRow() {
        val renderer = FakeMathRenderer()
        // A formula that fits the column is the centring case; the wide case is asserted below.
        render("上文\n\n\\[\nH = x\n\\]\n\n下文", renderer)
        val block = compose.onNodeWithTag(MathBlockTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val viewport = compose.onNodeWithTag(MathBlockScrollTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val centreOfFormula = (block.left.value + block.right.value) / 2f
        val centreOfViewport = (viewport.left.value + viewport.right.value) / 2f
        assertTrue(
            "display formula centre $centreOfFormula must match its column centre $centreOfViewport",
            abs(centreOfFormula - centreOfViewport) <= 2f,
        )
        // And it is a block of its own: the prose above ends before it starts.
        val above = compose.onNodeWithText("上文", substring = true).getUnclippedBoundsInRoot()
        assertTrue("the formula must start below the paragraph", block.top.value >= above.bottom.value - 1f)
        assertEquals("H = x", renderer.requests.single().tex)
        assertTrue("a block formula uses the display style", renderer.requests.single().display)
    }

    @Test
    fun aFormulaWiderThanTheColumnStartsAtItsLeftEdgeAndScrolls() {
        val renderer = FakeMathRenderer()
        // The real paper formula is far wider than a phone column: centring it would push its
        // first characters off-screen, so the contract is "left edge, then drag".
        render("\\[\n$screenshotTex\n\\]", renderer)
        val block = compose.onNodeWithTag(MathBlockTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val viewport = compose.onNodeWithTag(MathBlockScrollTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("the formula should be wider than the column", block.width.value > viewport.width.value)
        assertEquals("a formula that does not fit starts at the column's left edge", viewport.left.value, block.left.value, 1.5f)
        assertEquals(screenshotTex, renderer.requests.single().tex)
    }

    @Test
    fun oversizedDisplayMathKeepsItsLeftEdgeInsteadOfBeingClippedOnBothSides() {
        val renderer = FakeMathRenderer()
        val wide = (1..40).joinToString("+") { "x_{$it}" }
        render("\\[$wide\\]", renderer)
        val block = compose.onNodeWithTag(MathBlockTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val viewport = compose.onNodeWithTag(MathBlockScrollTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("the test formula must really be wider than the column", block.width.value > viewport.width.value)
        assertTrue(
            "a formula too wide for the column starts at its left edge (got ${block.left.value} vs ${viewport.left.value})",
            abs(block.left.value - viewport.left.value) <= 1f,
        )
    }

    /* ------------------------------------------------------------------ cache */

    @Test
    fun theSameFormulaIsTypesetOnce() {
        val renderer = FakeMathRenderer()
        val cached = CachingMathRenderer(renderer)
        render("\\[$screenshotTex\\]\n\n\$x^2\$ 和 \$x^2\$", cached)
        // One display formula plus one distinct inline formula: two delegate calls, no matter how
        // many times the composition recomposed.
        assertEquals("distinct formulas only: ${renderer.requests.map { it.tex }}", 2, renderer.calls)
        assertEquals(2, renderer.requests.map { it.tex }.distinct().size)
        assertTrue("the cache must have served repeats", cached.hits >= 1)
        assertEquals(2, cached.size)
    }

    @Test
    fun cacheIsBoundedAndEvictsTheOldest() {
        val renderer = FakeMathRenderer()
        val cached = CachingMathRenderer(renderer, maxEntries = 2)
        val size = 12f
        listOf("a", "b", "c").forEach {
            cached.render(MathRequest(it, false, size, false, android.graphics.Color.BLACK))
        }
        assertEquals("never more than maxEntries", 2, cached.size)
        // `a` was evicted: asking again is a miss and reaches the delegate.
        val before = renderer.calls
        cached.render(MathRequest("a", false, size, false, android.graphics.Color.BLACK))
        assertEquals(before + 1, renderer.calls)
    }

    @Test
    fun darkAndLightAreSeparateCacheEntries() {
        val renderer = FakeMathRenderer()
        val cached = CachingMathRenderer(renderer)
        val light = MathRequest("x", false, 15f, dark = false, color = android.graphics.Color.BLACK)
        val dark = light.copy(dark = true, color = android.graphics.Color.WHITE)
        cached.render(light)
        cached.render(dark)
        assertEquals("a theme change is a new typeset, not a stale bitmap", 2, renderer.calls)
        assertEquals(2, cached.size)
    }

    /* ------------------------------------------------------------------ fallback */

    @Test
    fun aRejectedFormulaFallsBackToItsOwnTex() {
        val renderer = FakeMathRenderer(failFor = { it.contains("\\badcommand") })
        render("前 \$\\badcommand{x}\$ 后", CachingMathRenderer(renderer))
        // The raw tex is on screen, monospace and readable — not a blank gap, not a crash.
        compose.onNodeWithText("\\badcommand{x}", substring = true).assertExists()
    }

    @Test
    fun aFailedFormulaIsCachedSoRecompositionDoesNotRetryIt() {
        val renderer = FakeMathRenderer(failFor = { true })
        val cached = CachingMathRenderer(renderer)
        render("\\[\\badcommand\\]", cached)
        assertEquals("a rejected formula is typeset once, not per frame", 1, renderer.calls)
    }

    /* ------------------------------------------------------------------ font scale */

    @Test
    fun largeFontScaleGrowsTheFormulaWithTheProse() {
        val renderer = FakeMathRenderer()
        render("设 \$\\frac{a}{b}\$ 为商", renderer, scale = 2f)
        val box = compose.onNodeWithTag(MathInlineTag, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val request = renderer.requests.single()
        // The formula is sized in device pixels, so the honest expectation is the very same
        // conversion Compose applies to the prose: 15sp through the *scaled* density (2.0 font
        // scale). Measuring it here instead of assuming `15 * 2 * density` keeps the assertion
        // about "grows with the prose" rather than about an arithmetic identity that the platform
        // does not actually satisfy.
        val expectedPx = with(Density(compose.density.density, fontScale = 2f)) {
            PiType.body.fontSize.toPx()
        }
        assertEquals(
            "formula font size must equal the scaled prose size",
            expectedPx.toDouble(),
            request.fontSizePx.toDouble(),
            1.0,
        )
        assertTrue("2.0 font scale must exceed 1.0", expectedPx > with(Density(compose.density.density)) { PiType.body.fontSize.toPx() })
        assertTrue("the formula box must be taller than one unscaled line: ${box.height.value}", box.height.value > 22f)
    }

    /* ------------------------------------------------------------------ screenshots */

    private val realAnswer = """
        两两相互作用的一维自旋链，能标为

        \[
        $screenshotTex
        \]

        当 $|\epsilon_{ij}| \le 10^{-3}$ 时可按微扰展开，例如 $\frac{1}{2}\sum_{i<j}\epsilon_{ij}^2$。
    """.trimIndent()

    @Test
    fun screenshotWithTheRealFormula() {
        val renderer = FakeMathRenderer()
        render(realAnswer, CachingMathRenderer(renderer))
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-math.png")
        // The screenshot must really contain the formula from the bug report, parsed once.
        assertTrue(renderer.requests.any { it.tex == screenshotTex && it.display })
    }

    @Test
    fun darkScreenshot() {
        val renderer = FakeMathRenderer()
        render(realAnswer, CachingMathRenderer(renderer), dark = true)
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-math-dark.png")
        assertTrue("dark theme is part of the cache key", renderer.requests.all { it.dark })
    }

    @Test
    fun screenshotFormulasStayInsideTheirLinesAtNormalFontScale() = assertScreenshotFormulasStayInsideTheirLines(1f)

    @Test
    fun screenshotFormulasStayInsideTheirLinesAtLargeFontScale() = assertScreenshotFormulasStayInsideTheirLines(2f)

    private fun assertScreenshotFormulasStayInsideTheirLines(scale: Float) {
        render(realAnswer, CachingMathRenderer(FakeMathRenderer()), scale = scale)
        val layout = compose.onNodeWithText("当", substring = true).textLayoutResult()
        assertTrue("scale=$scale must exercise the long formula paragraph", layout.lineCount >= 2)
        assertEquals("scale=$scale must clear fixed line height", TextUnit.Unspecified, layout.layoutInput.style.lineHeight)
        assertFormulaLinesDoNotOverlap(layout, "real answer scale=$scale")
    }

    @Test
    fun largeFontScreenshot() {
        val renderer = FakeMathRenderer()
        render(realAnswer, CachingMathRenderer(renderer), scale = 2f)
        compose.onRoot().captureRoboImage("src/test/screenshots/markdown-math-large-font.png")
        assertFormulaLinesDoNotOverlap(
            compose.onNodeWithText("当", substring = true).textLayoutResult(),
            "large-font screenshot",
        )
    }
}