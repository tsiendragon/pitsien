package com.sam.pidash

import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.ui.markdown.MarkdownBody
import com.sam.pidash.ui.markdown.MarkdownParser
import com.sam.pidash.ui.markdown.MdBlock
import com.sam.pidash.ui.markdown.MdInline
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class MarkdownTaskListParserTest {
    @Test fun uncheckedLowercaseAndUppercaseTasksKeepTheirText() {
        val list = MarkdownParser.parse("- [ ] 待办\n- [x] 小写完成\n- [X] 大写完成").single() as MdBlock.Bullets
        assertEquals(listOf(false, true, true), list.items.map { it.checked })
        assertEquals(listOf("待办", "小写完成", "大写完成"), list.items.map { it.text })
    }

    @Test fun orderedAndNestedTasksAreSupported() {
        val list = MarkdownParser.parse("1. [ ] 第一步\n2. [x] 第二步\n   - [ ] 子任务").single() as MdBlock.Bullets
        assertTrue(list.ordered)
        assertEquals(1, list.start)
        assertEquals(listOf(false, true, false), list.items.map { it.checked })
        assertEquals(1, list.items.last().depth)
    }

    @Test fun ordinaryBulletsAndNonTaskMarkersAreUnchanged() {
        val list = MarkdownParser.parse("- 普通 **加粗**\n- [?] 不是任务\n- 前缀 [x] 仍在正文").single() as MdBlock.Bullets
        assertEquals(listOf(null, null, null), list.items.map { it.checked })
        assertEquals("普通 **加粗**", list.items[0].text)
        assertTrue(MarkdownParser.inline(list.items[0].text).any { it is MdInline.Strong })
        assertNull(MdBlock.Bullets.Item(0, "旧调用保持兼容").checked)
    }

    @Test fun taskContinuationAndInlineFormattingSurvive() {
        val list = MarkdownParser.parse("- [x] 完成 `Parser`\n  并保留 [链接](https://example.com)").single() as MdBlock.Bullets
        val item = list.items.single()
        assertEquals(true, item.checked)
        val inline = MarkdownParser.inline(item.text)
        assertEquals("Parser", inline.filterIsInstance<MdInline.Code>().single().value)
        assertEquals("https://example.com", inline.filterIsInstance<MdInline.Link>().single().href)
    }

    @Test fun markerInsideCodeIsNotATaskCheckbox() {
        val list = MarkdownParser.parse("- `- [x]` 是代码").single() as MdBlock.Bullets
        assertNull(list.items.single().checked)
        assertEquals("`- [x]` 是代码", list.items.single().text)
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class MarkdownTaskListTest {
    @get:Rule val compose = createComposeRule()

    @Test fun taskRowsExposeReadOnlyCheckboxStateAndFormattedText() {
        compose.setContent {
            PiDashTheme {
                Surface { MarkdownBody("- [ ] 待办 **加粗**\n- [X] 已完成 `Parser`\n- 普通项") }
            }
        }
        compose.onNodeWithText("待办 加粗", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "未完成"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        compose.onNodeWithText("已完成  Parser ", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已完成"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose.onNodeWithText("普通项").assert(
            SemanticsMatcher("ordinary bullet has no checkbox role") { node ->
                node.config.getOrNull(SemanticsProperties.Role) == null
            },
        )
    }
}
