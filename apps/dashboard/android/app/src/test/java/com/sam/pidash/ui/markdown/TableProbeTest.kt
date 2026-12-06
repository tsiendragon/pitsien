package com.sam.pidash.ui.markdown

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.centerRight
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Scratch probe (not a product test): how does Compose lay out and hit-test the table grid
 * under Robolectric? Prints measured bounds so the real assertions can be written against
 * observed pixels instead of assumptions.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class TableProbeTest {
    @get:Rule val compose = createComposeRule()

    private fun dump(markdown: String, tag: String) {
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxWidth().padding(12.dp).testTag(tag)) {
                        MarkdownBody(markdown, style = PiType.body)
                    }
                }
            }
        }
        compose.waitForIdle()
        val root = compose.onRoot().fetchSemanticsNode()
        println("PROBE[$tag] root=${root.boundsInRoot}")
        fun walk(node: androidx.compose.ui.semantics.SemanticsNode, depth: Int) {
            val cfg = node.config
            val text = cfg.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString("|")
            val tagv = cfg.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }
            println("PROBE[$tag] ${"  ".repeat(depth)}#${node.id} tag=$tagv bounds=${node.boundsInRoot} size=${node.size} text=$text")
            node.children.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
    }

    @Test fun probeSimpleTable() {
        dump("| 名称 | 说明 |\n| :--- | ---: |\n| 1 | 短 |\n| 一个较长的一列内容 | 也不算短的一段说明 |", "simple")
    }

    @Test fun probeAlign() {
        dump("| 左 | 中 | 右 |\n| :--- | :-: | ---: |\n| L | C | R |", "align")
    }

    @Test fun probeWide() {
        val header = (1..6).joinToString(" | ") { "列$it" }
        val body = (1..6).joinToString(" | ") { "内容$it" }
        dump("| $header |\n| --- | --- | --- | --- | --- | --- |\n| $body |", "wide")
    }

    @Test fun probeSpans() {
        val doc = """
            | a | b |
            | --- | --- |
            | 1 | 2 |

            ```
            val x = 1
            ```

            收尾段落
        """.trimIndent()
        println("PROBE[spans] doc=" + doc.replace("\n", "\\n"))
        MarkdownParser.parseSpans(doc).forEach { println("PROBE[spans] $it -> " + it.block) }
    }

    @Test fun probeClamped() {
        val wide = "x".repeat(80)
        dump("| $wide | b |\n| --- | --- |\n| $wide | c |", "clamped")
    }

    @Test fun probeSwipe() {
        val header = (1..6).joinToString(" | ") { "列$it" }
        val body = (1..6).joinToString(" | ") { "内容$it" }
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        MarkdownBody("| $header |\n| --- | --- | --- | --- | --- | --- |\n| $body |", style = PiType.body)
                    }
                }
            }
        }
        compose.waitForIdle()
        println("PROBE[swipe] before=" + compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag(MarkdownTableScrollTag).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        println("PROBE[swipe] afterSwipeLeft=" + compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode().boundsInRoot)
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        println("PROBE[swipe] afterClock=" + compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag(MarkdownTableScrollTag).performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(-200f, 0f))
            moveBy(androidx.compose.ui.geometry.Offset(-200f, 0f))
            up()
        }
        compose.waitForIdle()
        println("PROBE[swipe] afterManualDrag=" + compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode().boundsInRoot)
    }

    @Test fun probeScrollActions() {
        val header = (1..6).joinToString(" | ") { "列$it" }
        val body = (1..6).joinToString(" | ") { "内容$it" }
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        MarkdownBody("| $header |\n| --- | --- | --- | --- | --- | --- |\n| $body |", style = PiType.body)
                    }
                }
            }
        }
        compose.waitForIdle()
        val scroll = compose.onNodeWithTag(MarkdownTableScrollTag)
        val sn = scroll.fetchSemanticsNode()
        println("PROBE[act] config=${sn.config}")
        val action = sn.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { null }
        println("PROBE[act] hasScrollBy=${action != null}")
        action?.action?.invoke(200f, 0f)
        compose.waitForIdle()
        println("PROBE[act] afterScrollBy=" + compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode().boundsInRoot)
        // long slow drag
        scroll.performTouchInput {
            down(centerRight)
            repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(-30f, 0f)) }
            up()
        }
        compose.waitForIdle()
        println("PROBE[act] afterSlowDrag=" + compose.onNodeWithTag(MarkdownTableGridTag).fetchSemanticsNode().boundsInRoot)
    }

    @Test fun probeAlignFix() {
        compose.setContent {
            PiDashTheme {
                Surface(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        androidx.compose.material3.Text("x")
                        MarkdownBody("| 左 | 中 | 右 |\n| :--- | :-: | ---: |\n| L | C | R |", style = PiType.body)
                    }
                }
            }
        }
        compose.waitForIdle()
        listOf("L","C","R","左","中","右").forEach { t ->
            val n = compose.onNodeWithText(t, substring = false)
            println("PROBE[fix] node $t = " + n.fetchSemanticsNode().boundsInRoot)
            val l = n.textLayoutResult()
            println("PROBE[fix] layout $t width=${l.size.width} lineLeft=${l.getLineLeft(0)} lineRight=${l.getLineRight(0)}")
        }
    }

    @Test fun probeCodeBlocks() {
        val code = (1..24).joinToString("\n") { "line$it = compute($it)" }
        dump("```kotlin\n$code\n```", "code")
    }
}