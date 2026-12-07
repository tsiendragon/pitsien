package com.sam.pidash.ui.markdown

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.view.ViewGroup.LayoutParams
import androidx.compose.foundation.background
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.sam.pidash.MainActivity
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Checks the painted bitmap, not just the bounds of its semantics node. Coordinates in device px. */
class InlineMathBaselineInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun normalSize() = checkParagraph(1f)
    @Test fun largeSize() = checkParagraph(2f)

    private fun checkParagraph(scale: Float) {
        val formulas = listOf("\\psi", "x^2", "\\frac{1}{2}", "y_i=x", "\\dfrac{x^2}{y_i}")
        val lines = listOf("上文") + formulas.map { "中 x  \$$it\$ 后" } + "下文"
        val renderer = compose.activity.mathRenderer
        val rendered = mutableMapOf<String, MathLayout>()
        val recording = object : MathRenderer {
            override fun render(request: MathRequest) = renderer.render(request).also {
                if (it.bitmap != null) rendered[request.tex] = it
            }
        }
        compose.runOnUiThread {
            // Keep the Activity's attached renderer host alive behind this independent paragraph.
            val view = ComposeView(compose.activity)
            compose.activity.addContentView(view, LayoutParams(-1, -2))
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale),
                    LocalMathRenderer provides recording) {
                    PiDashTheme(darkTheme = false) {
                        MarkdownBody(lines.joinToString("\n"), style = PiType.body,
                            modifier = Modifier.background(androidx.compose.ui.graphics.Color.White))
                    }
                }
            }
        }
        compose.waitUntil(20_000) { compose.runOnUiThread { rendered.size == formulas.size } }
        val node = compose.onNodeWithText("上文", substring = true, useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val text = layout.layoutInput.text.text
        assertEquals(lines.joinToString("\n").replace("$", ""), text)
        val dir = File(compose.activity.cacheDir, "inline-baseline/$scale").apply { mkdirs() }
        val screen = node.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        screen.save(File(dir, "paragraph.png"))
        val rows = JSONArray()
        val deltaEm = mutableListOf<Float>()
        formulas.forEachIndexed { i, tex ->
            compose.onNodeWithContentDescription(tex, useUnmergedTree = true).assertExists()
            val math = rendered.getValue(tex)
            val bitmap = checkNotNull(math.bitmap)
            bitmap.save(File(dir, "bitmap-$i.png"))
            val box = checkNotNull(renderer.diagnostics(math.request)).getJSONObject("settledBox")
            val cssBaselinePx = box.getDouble("baseline") * compose.activity.resources.displayMetrics.density
            val rect = requireNotNull(layout.placeholderRects[i])
            val lineStart = text.indexOf(lines[i + 1].replace("$", ""))
            val line = layout.getLineForOffset(lineStart)
            val baseline = layout.multiParagraph.getLineBaseline(line)
            val band = Rect(0, layout.getLineTop(line).toInt(), screen.width, layout.getLineBottom(line).toInt())
            fun prose(charOffset: Int): Rect {
                val b = layout.getBoundingBox(lineStart + charOffset)
                return screen.ink(Rect(floor(b.left).toInt(), band.top, ceil(b.right).toInt(), band.bottom), ::isDark)
            }
            val raw = bitmap.ink(Rect(0, 0, bitmap.width, bitmap.height)) { Color.alpha(it) >= 32 }
            val painted = screen.ink(Rect(floor(rect.left).toInt(), band.top, ceil(rect.right).toInt(), band.bottom), ::isDark)
            // Recover the bitmap origin from pixels in the Activity window; rect.top alone would
            // miss a bad offset, centering or clipping of the Image inside a correctly sized box.
            val origin = painted.top - raw.top
            val delta = (origin + cssBaselinePx - baseline).toFloat()
            val chinese = prose(0)
            val latin = prose(2)
            // Independent visual oracle: the unscripted x of x² stands on the Latin x's
            // baseline. Different glyph hinting can move an ink edge by a pixel at each end.
            if (tex == "x^2") assertTrue("x² base vs Latin x: $painted, $latin", abs(painted.bottom - latin.bottom) <= 2)
            rows.put(JSONObject().put("tex", tex).put("fontPx", math.request.fontSizePx.toDouble())
                .put("bitmapSize", "${bitmap.width}x${bitmap.height}").put("settledBox", box)
                .put("bitmapInk", raw.toShortString()).put("screenInk", painted.toShortString())
                .put("chineseInk", chinese.toShortString()).put("latinInk", latin.toShortString())
                .put("placeholder", rect.toString()).put("line", band.toShortString())
                .put("textBaseline", baseline.toDouble()).put("cssBaselinePx", cssBaselinePx)
                .put("baselineDelta", delta.toDouble()))
            assertTrue("$tex placeholder crosses adjacent line: $rect vs $band",
                rect.top >= layout.getLineBottom(line - 1) && rect.bottom <= layout.getLineTop(line + 1))
            assertTrue("$tex ink cropped or scaled", abs(raw.height() - painted.height()) <= 2)
            deltaEm += delta / math.request.fontSizePx
        }
        File(dir, "rows.json").writeText(rows.toString(2))
        // One physical pixel for integer placement, one for the two antialias thresholds.
        // The target is zero at the actual scaled em, not the optical centre of each shape.
        val emPx = rendered.values.first().request.fontSizePx
        assertTrue("CSS baseline minus Compose baseline (em), scale=$scale: $deltaEm", deltaEm.all { abs(it) <= 2f / emPx })
    }

    private fun isDark(pixel: Int) = Color.red(pixel) < 225

    private fun Bitmap.ink(region: Rect, predicate: (Int) -> Boolean): Rect {
        val r = Rect(width, height, 0, 0)
        for (y in region.top until region.bottom) for (x in region.left until region.right) {
            if (predicate(getPixel(x, y))) {
                r.left = minOf(r.left, x); r.top = minOf(r.top, y)
                r.right = maxOf(r.right, x + 1); r.bottom = maxOf(r.bottom, y + 1)
            }
        }
        check(!r.isEmpty) { "No ink in $region" }
        return r
    }

    private fun Bitmap.save(file: File) = file.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
}
