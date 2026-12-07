package com.sam.pidash.ui.markdown

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.webkit.WebView
import android.util.Log
import androidx.test.core.app.ActivityScenario
import com.sam.pidash.MainActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.ceil

/** Runs the production renderer in Android's real WebView, never a Robolectric shadow. */
@RunWith(AndroidJUnit4::class)
class WebViewMathRendererInstrumentedTest {
    private val shortTex = "\\sum_{k=1}^{n} k^2 = \\frac{n(n+1)(2n+1)}{6}"
    private val answer = "请看这个公式是否正常排版：\n\n\\[\n$shortTex\n\\]\n\n如果仍显示成原始 TeX，则失败。"

    @Test
    fun shortDisplayAndInlineFormulasProduceNonBlankBitmaps() {
        val blocks = MarkdownParser.parse(answer)
        val block = blocks.filterIsInstance<MdBlock.MathBlock>().single()
        assertEquals(shortTex, block.tex)
        val inline = MarkdownParser.inline("行内公式 \$\\frac{1}{2}\$ 与 \$x^2\$")
            .filterIsInstance<MdInline.Math>()
        assertEquals(listOf("\\frac{1}{2}", "x^2"), inline.map { it.tex })

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var renderer: WebViewMathRenderer
            scenario.onActivity { renderer = it.mathRenderer }
            val requests = (listOf(block.tex to true) + inline.map { it.tex to it.display }).mapIndexed { i, (tex, display) ->
                // Distinct channels also detect one request capturing another request's DOM.
                MathRequest(tex, display, 45f, false, listOf(Color.BLACK, Color.BLUE, 0x80FF0000.toInt())[i])
            }
            requests.forEach { renderer.render(it) }
            val evidence = requests.mapIndexed { index, request ->
                val layout = awaitLayout(renderer, request, index)
                val bitmap = checkNotNull(layout.bitmap) {
                    "Formula $index has no bitmap: ${layout.failureReason}"
                }
                val values = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(values, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val pixels = values.filter { Color.alpha(it) != 0 }
                val box = checkNotNull(renderer.diagnostics(request)).getJSONObject("settledBox")
                val density = context.resources.displayMetrics.density
                assertEquals(ceil(box.getDouble("w") * density).toInt(), bitmap.width)
                assertEquals(ceil(box.getDouble("h") * density).toInt(), bitmap.height)
                val corners = listOf(values.first(), values[bitmap.width - 1], values[values.size - bitmap.width], values.last())
                JSONObject()
                    .put("settledBox", box)
                    .put("argb", String.format("#%08X", request.color))
                    .put("wrongRgbPixels", pixels.count { (it and 0xffffff) != (request.color and 0xffffff) })
                    .put("peakAlpha", pixels.maxOfOrNull(Color::alpha) ?: 0)
                    .put("cornerAlpha", JSONArray(corners.map(Color::alpha)))
                    .put("index", index)
                    .put("tex", request.tex)
                    .put("display", request.display)
                    .put("pageReady", renderer.isPageReady)
                    .put("failed", layout.failed)
                    .put("pending", layout.pending)
                    .put("failureStage", layout.failureStage ?: JSONObject.NULL)
                    .put("failureReason", layout.failureReason ?: JSONObject.NULL)
                    .put("widthPx", layout.widthPx)
                    .put("heightPx", layout.heightPx)
                    .put("nonTransparentPixels", pixels.size)
                    .put("sampleNonTransparentColors", pixels.take(8).map { String.format("#%08X", it) })
                    .put("katexVersion", renderer.diagnostics(request)?.optString("katexVersion"))
                    .put("fonts", renderer.diagnostics(request)?.optJSONObject("fonts") ?: JSONObject())
                    .put("resources", renderer.diagnostics(request)?.optJSONArray("resources") ?: JSONArray())
                    .also { Log.i("MathEvidence", it.toString()) }
            }
            lateinit var geometry: JSONObject
            scenario.onActivity {
                val host = renderer.host
                val view = host.getChildAt(0) as WebView
                geometry = JSONObject().put("attached", view.isAttachedToWindow)
                    .put("visible", view.visibility == View.VISIBLE).put("width", view.width).put("height", view.height)
                    .put("hostWidth", host.width).put("hostHeight", host.height)
                    .put("hostAlpha", host.alpha.toDouble()).put("clipChildren", host.clipChildren)
            }
            writeEvidence(context, evidence, geometry)
            assertTrue("Not attached and visible: $geometry", geometry.getBoolean("attached") && geometry.getBoolean("visible"))
            assertTrue(geometry.getBoolean("clipChildren"))
            assertEquals(0.0, geometry.getDouble("hostAlpha"), 0.0)
            assertTrue(geometry.getInt("width") > geometry.getInt("hostWidth"))
            evidence.forEach { result ->
                assertFalse("KaTeX failed: $result", result.getBoolean("failed"))
                assertFalse("WebView did not answer: $result", result.getBoolean("pending"))
                assertTrue("rasterise produced a blank bitmap: $result", result.getInt("nonTransparentPixels") > 0)
                assertEquals("KaTeX bundle did not load", "0.16.22", result.getString("katexVersion"))
                assertTrue("KaTeX fonts not loaded: $result", result.getJSONObject("fonts").getInt("size") > 0)
                assertEquals("loaded", result.getJSONObject("fonts").getString("status"))
                assertTrue(result.getJSONObject("fonts").getInt("loaded") > 0)
                assertEquals(0, result.getInt("wrongRgbPixels"))
                assertEquals(Color.alpha(requests[result.getInt("index")].color), result.getInt("peakAlpha"))
                for (corner in 0..3) assertEquals(0, result.getJSONArray("cornerAlpha").getInt(corner))
                val box = result.getJSONObject("settledBox")
                assertTrue(box.getBoolean("ready"))
                // Chromium may omit file: resources from its timing API. Check the resolved
                // URLs in the live DOM, stylesheet application and bundle version independently.
                assertEquals(MathDocumentUrl, box.getString("documentUrl"))
                assertEquals(MathAssetPrefix + "katex.min.js", box.getString("scriptUrl"))
                assertEquals(MathAssetPrefix + "katex.min.css", box.getString("styleUrl"))
                val resources = result.getJSONArray("resources")
                (0 until resources.length()).forEach { resourceIndex ->
                    val resource = resources.getJSONObject(resourceIndex)
                    assertTrue(
                        "Non-APK resource loaded: $resource",
                        resource.getString("name").startsWith("file:///android_asset/katex/"),
                    )
                }
            }
        }
    }

    private fun awaitLayout(renderer: WebViewMathRenderer, request: MathRequest, index: Int): MathLayout {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            val layout = renderer.render(request)
            if (!layout.pending) return layout
            SystemClock.sleep(20)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Formula $index remained pending; pageReady=${renderer.isPageReady}")
    }

    private fun writeEvidence(context: Context, results: List<JSONObject>, host: JSONObject) {
        val payload = JSONObject()
            .put("deviceWebView", true)
            .put("host", host)
            .put("webViewVersion", WebView.getCurrentWebViewPackage()?.versionName)
            .put("sourceMathBlock", MarkdownParser.parse(answer).filterIsInstance<MdBlock.MathBlock>().single().tex)
            .put("results", JSONArray(results))
        File(context.cacheDir, "math-renderer-evidence.json").writeText(payload.toString(2))
    }
}
