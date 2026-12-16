package com.sam.pidash

import android.graphics.Bitmap
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.data.remote.LoopbackHttpServer
import com.sam.pidash.ui.markdown.MarkdownBody
import com.sam.pidash.ui.markdown.MarkdownParser
import com.sam.pidash.ui.markdown.MdBlock
import com.sam.pidash.ui.markdown.MdInline
import com.sam.pidash.ui.theme.PiDashTheme
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

class MarkdownImageParserTest {
    @Test fun standaloneImageIsABlockWithAltAndUrl() {
        val blocks = MarkdownParser.parse("前文\n\n![架构图](/tmp/architecture.png)\n\n后文")
        assertEquals(3, blocks.size)
        assertEquals(MdBlock.Image("架构图", "/tmp/architecture.png"), blocks[1])
    }

    @Test fun imageInsideParagraphIsInlineAndKeepsNeighbouringFormatting() {
        val block = MarkdownParser.parse("看 **这里** ![截图](file:///tmp/a.png) 结束").single() as MdBlock.Paragraph
        val inline = MarkdownParser.inline(block.text)
        assertEquals(MdInline.Image("截图", "file:///tmp/a.png"), inline.filterIsInstance<MdInline.Image>().single())
        assertTrue(inline.any { it is MdInline.Strong })
        assertEquals("看   结束", inline.filterIsInstance<MdInline.Text>().joinToString("") { it.value })
    }

    @Test fun imageAltMayBeEmptyAndRemoteUrlsAreNotRewritten() {
        assertEquals(
            MdBlock.Image("", "https://example.com/a.png?size=2"),
            MarkdownParser.parse("![](https://example.com/a.png?size=2)").single(),
        )
    }

    @Test fun escapedImageAndUnclosedImageStayVisibleText() {
        assertTrue(MarkdownParser.inline("\\![图](a.png)").none { it is MdInline.Image })
        val text = MarkdownParser.inline("![未闭合](a.png")
            .filterIsInstance<MdInline.Text>().joinToString("") { it.value }
        assertEquals("![未闭合](a.png", text)
    }

    @Test fun codeAndFenceContentsAreNotParsedAsImages() {
        assertTrue(MarkdownParser.inline("`![图](a.png)`").none { it is MdInline.Image })
        val code = MarkdownParser.parse("```md\n![图](a.png)\n```").single() as MdBlock.Code
        assertEquals("![图](a.png)", code.code)
    }

    @Test fun imageSpansAndIncrementalParsingReplayTheWholeBlock() {
        val text = "before\n\n![图](/tmp/a.png)\n\nafter"
        val spans = MarkdownParser.parseSpans(text)
        assertEquals(2, spans[1].startLine)
        assertEquals(3, spans[1].endLine)
        val prefix = "before\n\n![图](/tmp/a.png)"
        val previous = MarkdownParser.parseSpans(prefix)
        assertEquals(
            MarkdownParser.parseSpans(text),
            MarkdownParser.parseIncremental(prefix, previous, text),
        )
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class MarkdownImageTest {
    @get:Rule val compose = createComposeRule()
    private var server: LoopbackHttpServer? = null

    @After fun stopServer() {
        server?.stop(0)
    }

    private fun fixture(markdown: String) {
        compose.setContent {
            PiDashTheme { Surface { MarkdownBody(markdown) } }
        }
        compose.waitForIdle()
    }

    private fun pngFile(): File {
        val file = File.createTempFile("markdown-image", ".png")
        file.deleteOnExit()
        val bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    @Test fun localImageLoadsAndOpensTheViewer() {
        val file = pngFile()
        fixture("![本地截图]($file)")
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching { compose.onNodeWithContentDescription("本地截图").assertExists() }.isSuccess
        }
        compose.onNodeWithContentDescription("本地截图").performClick()
        compose.onNodeWithContentDescription("关闭图片").assertExists()
    }

    @Test fun missingLocalFileShowsAltAndUrlWithoutCrashing() {
        val missing = "/tmp/pitsien-no-such-image.png"
        fixture("![离线附件]($missing)")
        compose.onNodeWithText("离线附件 · 图片加载失败，请检查文件或网络").assertExists()
        compose.onNodeWithText(missing).assertExists()
    }

    @Test fun remoteImageDoesNotRequestUntilTheReaderTaps() {
        val requested = CountDownLatch(1)
        // Bind explicitly to the IPv4 loopback: OkHttp's `localhost` route may try IPv6 first,
        // while this fixture deliberately has no dual-stack socket.
        server = LoopbackHttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/image.png") { exchange ->
                requested.countDown()
                exchange.sendResponseHeaders(404, 0)
                exchange.close()
            }
            start()
        }
        val url = "http://127.0.0.1:${server!!.address.port}/image.png"
        fixture("![远程图]($url)")
        compose.onNodeWithText("远程图 · 127.0.0.1").assertExists()
        compose.onNodeWithText("点按加载远程图片").assertExists()
        assertTrue("composition must not fetch", !requested.await(150, TimeUnit.MILLISECONDS))
        // Invoke the chip's own click action: the small caption need not sit at the centre
        // of its padded container, where a coordinate-based test click could miss the target.
        compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)
                .and(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .and(SemanticsMatcher("remote image chip") { node ->
                    node.config[SemanticsProperties.Text]
                        .any { it.text == "点按加载远程图片" }
                }),
        ).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { requested.count == 0L }
        assertTrue("tap must start the IO request", requested.await(5, TimeUnit.SECONDS))
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching { compose.onNodeWithText(url).assertExists() }.isSuccess
        }
        compose.onNodeWithText(url).assertExists()
    }

    @Test fun inlineRemoteImageAlsoWaitsForAReaderTap() {
        fixture("说明 ![行内图](https://example.com/a.png) 结束")
        compose.onNodeWithText("点按加载远程图片", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("行内图 · example.com", useUnmergedTree = true).assertExists()
    }
}
