package com.sam.pidash

import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.sam.pidash.ui.mock.MockComposerIdleNote
import com.sam.pidash.ui.mock.MockOutputDisplayLimit
import com.sam.pidash.ui.mock.MockRunState
import com.sam.pidash.ui.mock.MockSession
import com.sam.pidash.ui.mock.MockSessionDetailContent
import com.sam.pidash.ui.mock.MockSessionLongOutput
import com.sam.pidash.ui.mock.MockSessionManySteps
import com.sam.pidash.ui.mock.MockStepListTag
import com.sam.pidash.ui.mock.MockSurface
import com.sam.pidash.ui.mock.SessionDetailMock
import com.sam.pidash.ui.mock.mockDisplayOutput
import com.sam.pidash.ui.theme.PiDashTheme
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshot + behaviour test for the offline session-detail mock.
 *
 * It covers the flow the mock exists to prove: read the conclusion, open the command summary,
 * scroll the step list, drop into one command, copy it, come back — plus the subagent message
 * sheet, a 24-step list, a >64 K output and a 200 % font scale.
 *
 * Record with `./gradlew :app:recordRoborazziDebug --tests com.sam.pidash.SessionDetailMockScreenshotTest`;
 * every image lands in `app/src/test/screenshots/session-detail-mock-*.png`.
 *
 * Two pitfalls this file guards against, both learned the hard way:
 * - `ModalBottomSheet` renders into its own window. `captureScreenRoboImage` composites every
 *   window root, but only once the sheet window is attached *and* laid out. Driving the clock
 *   by hand leaves that window at 0x0, so the capture silently returns the body alone. The
 *   clock therefore stays on autoAdvance and each step ends in `waitForIdle()`.
 * - Sheet text repeats body text ("3 分 02 秒" is in the summary card and in the step list), so
 *   sheet assertions are scoped to the dialog window instead of matching the whole tree.
 *
 * Assertions are relative (this row is above/below that row, the list scrolled, the sheet is
 * taller than the body) rather than absolute pixel offsets, so a viewport change does not turn
 * a real regression into a passing test or vice versa.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class SessionDetailMockScreenshotTest {

    private companion object {
        const val TRUNCATION_NOTE = "\n（展示已截断；复制会保留完整原文）"
    }

    @get:Rule
    val compose = createComposeRule()

    private val shots = File("src/test/screenshots")
    private val scratch = File("build/roborazzi-scratch")

    /**
     * The sheet window only gets measured once the enter animation has actually run, so the
     * clock is left on autoAdvance; `waitForIdle` is what settles both windows here.
     */
    private fun showMock(
        session: MockSessionDetailContent = MockSession,
        fontScale: Float = 1f,
    ) {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(
                    LocalDensity.current.density,
                    fontScale = fontScale,
                ),
            ) {
                PiDashTheme { SessionDetailMock(session = session) }
            }
        }
        compose.waitForIdle()
    }

    private fun settle() = compose.waitForIdle()

    /** Matcher limited to nodes living inside the sheet/dialog window. */
    private fun inSheet(matcher: SemanticsMatcher): SemanticsMatcher =
        matcher and hasAnyAncestor(isDialog())

    private fun md5(file: File): String =
        MessageDigest.getInstance("MD5").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    /**
     * Roborazzi only writes the target file in record mode; verify/compare mode reads it back and
     * diffs against the capture. The gradle plugin drives that through this system property, so
     * the two helpers below need to know which mode they run in: record may create images, verify
     * must never delete them.
     */
    private val recording: Boolean get() = System.getProperty("roborazzi.test.record") == "true"

    /**
     * Snapshot of the screen right now, kept out of the committed screenshot folder. Used as a
     * baseline so a sheet capture can be proven to differ from the page underneath it. Only
     * meaningful while recording; in verify mode the committed goldens do the comparison.
     */
    private fun screenFingerprint(): String? {
        if (!recording) return null
        scratch.mkdirs()
        val file = File(scratch, "fingerprint.png")
        captureScreenRoboImage(file)
        assertTrue("基线截图未生成：${file.path}", file.isFile)
        return md5(file)
    }

    /** Fails loudly if a capture produced a blank (or nearly blank) image, or repeated a baseline. */
    private fun capture(name: String, distinctFrom: String? = null): String {
        // Never delete here: in verify mode this file *is* the golden the capture is compared to.
        val file = File(shots, name)
        captureScreenRoboImage(file)
        assertTrue("截图未生成：${file.path}（record 模式下应为 $recording）", file.isFile)
        assertTrue("截图过小：${file.path} ${file.length()} B", file.length() > 8_000)
        val bitmap = BitmapFactory.decodeFile(file.path)
        assertTrue("截图无法解码：${file.path}", bitmap != null)
        val decoded = bitmap!!
        val metrics = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
        assertEquals("截图宽度应为视口宽度", metrics.widthPixels, decoded.width)
        assertEquals("截图高度应为视口高度", metrics.heightPixels, decoded.height)
        val samples = buildSet {
            for (x in 0 until decoded.width step 12) {
                for (y in 0 until decoded.height step 12) add(decoded.getPixel(x, y))
            }
        }
        assertTrue("截图近似空白（仅 ${samples.size} 种颜色）：${file.path}", samples.size > 20)
        val hash = md5(file)
        if (distinctFrom != null) {
            assertNotEquals(
                "截图与打开弹层前完全相同，说明弹层没有被合成进画面：${file.path}",
                distinctFrom,
                hash,
            )
        }
        return hash
    }

    /** Fails loudly if the sheet window never got measured content to capture. */
    private fun assertSheetIsLaidOut() {
        val content = compose.onAllNodes(hasAnyAncestor(isDialog())).fetchSemanticsNodes()
        assertTrue("弹层窗口里没有可截图的已测量内容（${content.size} 个节点）", content.size >= 5)
        // Relative check: the sheet content must reach the lower part of the viewport.
        val bottom = content.maxOf { it.boundsInRoot.bottom }
        val screenHeight = InstrumentationRegistry.getInstrumentation()
            .targetContext.resources.displayMetrics.heightPixels.toFloat()
        assertTrue("弹层内容没有铺到底部（最大 bottom=$bottom，视口高 $screenHeight）", bottom >= screenHeight * 0.85f)
    }

    /**
     * Vertical position (root pixels) of a label inside the sheet. The dialog root itself is the
     * full-screen scrim, so its bounds say nothing about where the sheet surface starts.
     */
    private fun sheetContentTop(text: String): Float {
        val node = compose.onNode(inSheet(hasText(text))).fetchSemanticsNode()
        return node.boundsInRoot.top
    }

    /** Scroll offset (px) of the step list, read from semantics rather than pixels. */
    private fun listOffset(): Float {
        val node = compose.onNodeWithTag(MockStepListTag).fetchSemanticsNode()
        return node.config[SemanticsProperties.VerticalScrollAxisRange].value()
    }

    /** Asserts a label exists inside the sheet; body duplicates stay out of the way. */
    private fun assertInSheet(text: String, substring: Boolean = false) {
        compose.onNode(inSheet(hasText(text, substring = substring))).assertExists()
    }

    private fun clipboard(): ClipboardManager =
        ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun copied(): String? = clipboard().primaryClip?.getItemAt(0)?.text?.toString()

    /* ------------------------------------------------------------- body */

    @Test
    fun bodyShowsHeaderConclusionSummariesAndComposer() {
        showMock()
        compose.onNodeWithText(MockSession.project).assertExists()
        compose.onNodeWithText(MockSession.repo).assertExists()
        // One state, one wording: the pill says 已完成 and nothing on the page says 运行中.
        assertEquals(MockRunState.Done.label, MockSession.runState.label)
        compose.onNodeWithText(MockRunState.Done.label).assertExists()
        compose.onNodeWithText(MockRunState.Running.label).assertDoesNotExist()
        compose.onNodeWithText(MockSession.title).assertExists()
        compose.onNodeWithText(MockSession.subagentTitle).assertExists()
        compose.onNodeWithText(MockSession.subagentUnavailableNote).assertExists()
        compose.onNodeWithText("命令").assertExists()
        compose.onNodeWithText(MockSession.summaryLabel).assertExists()
        // The five commands are summarised in the body, not expanded into full steps.
        compose.onNodeWithText("npm ci --prefer-offline").assertExists()
        // Status is written out in the summary rows, not implied by colour alone.
        compose.onNodeWithText("失败 · 3 分 02 秒").assertExists()
        compose.onNodeWithText(MockComposerIdleNote).assertExists()
        // The long user prompt is collapsible instead of being silently cut at two lines.
        compose.onNodeWithText("展开提问").assertExists()
        // No sheet is open, so the body capture stands on its own.
        assertTrue("正文截图前不该有弹层窗口", compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
        capture("session-detail-mock-body.png")
    }

    @Test
    fun userPromptExpandsInsteadOfBeingCut() {
        showMock()
        val collapsed = compose.onNodeWithText(MockSession.userPrompt).fetchSemanticsNode().size.height
        compose.onNodeWithText("展开提问").performScrollTo().performClick()
        settle()
        val expanded = compose.onNodeWithText(MockSession.userPrompt).fetchSemanticsNode().size.height
        assertTrue("展开后提问应不矮于收起（收起 ${collapsed}px，展开 ${expanded}px）", expanded >= collapsed)
        compose.onNodeWithText("收起提问").assertExists()
    }

    /* -------------------------------------------------------- step flow */

    @Test
    fun commandSummaryOpensStepListThenDetailAndCopies() {
        showMock()
        val bodyOnly = screenFingerprint()

        compose.onNodeWithContentDescription(MockSession.commandSummaryDescription).performScrollTo().performClick()
        settle()
        assertSheetIsLaidOut()

        compose.onNode(inSheet(hasText("命令步骤"))).assertExists()
        assertInSheet(MockSession.steps[0].title)
        // Only the first rows are measured on entry; the list itself must be scrollable.
        compose.onNodeWithTag(MockStepListTag).assertExists()
        compose.onNode(inSheet(hasText(MockSession.steps[2].durationLabel))).assertExists()
        assertInSheet("失败")
        capture("session-detail-mock-steps.png", distinctFrom = bodyOnly)

        val failed = MockSession.steps[2]
        val stepsOnly = screenFingerprint()
        compose.onNode(inSheet(hasText(failed.title))).performClick()
        settle()
        assertSheetIsLaidOut()

        compose.onNodeWithText("步骤 3 / 5").assertExists()
        // Duration and exit code stay, but are labelled as prototype numbers, not promises.
        assertInSheet("耗时 ${failed.durationLabel} · 退出码 ${failed.exitCode}")
        assertInSheet(failed.note)
        assertInSheet(MockSession.prototypeNote, substring = true)
        // Opening one step expands the sheet above where the list header sat.
        val detailTop = sheetContentTop("步骤 3 / 5")
        assertTrue("步骤详情没有展开到顶部（标题 top=$detailTop）", detailTop < 300f)
        assertInSheet(failed.command)
        assertInSheet("ETIMEDOUT", substring = true)
        // The failure glyph is now a labelled pill, and there is no ✕ that reads as "close".
        assertInSheet("失败")
        capture("session-detail-mock-detail.png", distinctFrom = stepsOnly)

        compose.onNodeWithText("复制命令").performClick()
        compose.runOnIdle { assertEquals(failed.command, copied()) }
        assertInSheet("已复制命令")

        // Copying the output is a separate action with its own confirmation.
        compose.onNodeWithText("复制输出").performClick()
        compose.runOnIdle { assertEquals(failed.output, copied()) }
        assertInSheet("已复制输出")

        // "重新运行" has no protocol support and must not exist at all.
        compose.onNodeWithText("重新运行").assertDoesNotExist()

        compose.onNodeWithContentDescription("返回步骤列表").performClick()
        settle()
        assertSheetIsLaidOut()
        compose.onNode(inSheet(hasText("命令步骤"))).assertExists()
        compose.onNode(inSheet(hasText(failed.title))).assertExists()

        // Dismissing from the list closes the sheet and leaves the page intact.
        compose.onNode(inSheet(hasText("关闭"))).performClick()
        settle()
        assertTrue("关闭弹层后仍存在弹层窗口", compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(MockSession.title).assertExists()
        compose.onNodeWithText(MockSession.summaryLabel).assertExists()
        // Copy feedback belongs to the sheet, not to the composer underneath it.
        compose.onNodeWithText(MockComposerIdleNote).assertExists()
    }

    /**
     * Detail → back must land on the list, at the same scroll offset, and the same persistent
     * `LazyListState` must be reused. System back / drag-down go through the same `back()`, so
     * dismissing a detail never closes the whole sheet.
     */
    @Test
    fun stepListScrollsToTheEndAndKeepsPositionAcrossDetail() {
        showMock(session = MockSessionManySteps)
        val last = MockSessionManySteps.steps.last()

        compose.onNodeWithContentDescription(MockSessionManySteps.commandSummaryDescription).performScrollTo().performClick()
        settle()
        assertSheetIsLaidOut()

        val startOffset = listOffset()
        // A 24-step list must scroll far enough to expose the final row.
        compose.onNodeWithTag(MockStepListTag).performScrollToNode(hasText(last.title))
        settle()
        compose.onNode(inSheet(hasText(last.title))).assertIsDisplayed()
        val scrolledOffset = listOffset()
        assertTrue("列表没有滚动（偏移 $startOffset → $scrolledOffset）", scrolledOffset > startOffset + 100f)
        capture("session-detail-mock-steps-long.png")

        // Open a row that is visible at the bottom of the scrolled list.
        compose.onNode(inSheet(hasText(last.title))).performClick()
        settle()
        compose.onNodeWithText("步骤 ${MockSessionManySteps.steps.size} / ${MockSessionManySteps.steps.size}")
            .assertExists()
        capture("session-detail-mock-detail-last.png")

        compose.onNodeWithContentDescription("返回步骤列表").performClick()
        settle()
        assertSheetIsLaidOut()
        // Back to the list, still scrolled: the last row is on screen again. This is the check
        // that caught the list sheet re-opening at the half stop (offset kept, row laid out
        // below the viewport), so it must stay an assertIsDisplayed, not an assertExists.
        compose.onNode(inSheet(hasText(last.title))).assertIsDisplayed()
        val restoredOffset = listOffset()
        assertTrue(
            "返回列表后滚动位置丢失（偏移 $restoredOffset，滚动后为 $scrolledOffset，初始为 $startOffset）",
            restoredOffset >= scrolledOffset - 1f,
        )
        compose.onNode(inSheet(hasText("命令步骤"))).assertExists()
    }

    /* -------------------------------------------------------- long text */

    @Test
    fun longOutputIsTruncatedForDisplayButCopiedInFull() {
        val step = MockSessionLongOutput.steps.first { it.id == "mock-step-3" }
        assertTrue("夹具输出应超过展示上限", step.output.length > MockOutputDisplayLimit)
        showMock(session = MockSessionLongOutput)

        compose.onNodeWithContentDescription(MockSessionLongOutput.commandSummaryDescription).performScrollTo().performClick()
        settle()
        compose.onNode(inSheet(hasText(step.title))).performClick()
        settle()
        assertSheetIsLaidOut()

        // Display is capped and says so; the copied clip is still the whole thing.
        assertInSheet("（展示已截断；复制会保留完整原文）", substring = true)
        // Display is capped; the copy path is handed the whole string (Robolectric's clipboard
        // may refuse ~66 KB, in which case the UI reports the retry message instead of lying).
        assertEquals(MockOutputDisplayLimit, mockDisplayOutput(step.output).length - TRUNCATION_NOTE.length)
        // The capped block above is documented by the capture itself.
        capture("session-detail-mock-detail-long-output.png")

        // The copy row sits below the whole ~64 K display block, so it is outside the detail
        // viewport: it must be scrolled to first, otherwise the click lands on a 0x0 node and
        // nothing reaches the clipboard at all.
        val copyButton = compose.onNodeWithText("复制输出")
        copyButton.performScrollTo().assertIsDisplayed()
        copyButton.performClick()
        settle()

        // The feedback must agree with what the clipboard actually holds: claim success only when
        // the full text is really there, and say "复制失败" when the platform refused the clip.
        // It also has to be on screen — a message nobody can see is not feedback.
        val text = copied()
        val feedback = if (text == null) {
            compose.onNode(inSheet(hasText("复制失败", substring = true)))
        } else {
            assertEquals("复制应保留完整原文长度", step.output.length, text.length)
            assertEquals(step.output, text)
            compose.onNode(inSheet(hasText("已复制输出")))
        }
        feedback.performScrollTo().assertIsDisplayed()
        if (text == null) {
            compose.onNode(inSheet(hasText("已复制输出"))).assertDoesNotExist()
        } else {
            compose.onNode(inSheet(hasText("复制失败", substring = true))).assertDoesNotExist()
        }
    }

    /* ------------------------------------------------------------ font */

    @Test
    fun largeFontKeepsSheetsReadable() {
        showMock(fontScale = 2f)

        compose.onNodeWithText(MockSession.title).assertExists()
        // Main actions stay at least 48 dp at 200 % font scale.
        compose.onNodeWithContentDescription("返回会话列表").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("发送（Mock 不执行命令）").assertHeightIsAtLeast(48.dp)
        capture("session-detail-mock-body-large-font.png")

        compose.onNodeWithContentDescription(MockSession.commandSummaryDescription).performScrollTo().performClick()
        settle()
        assertSheetIsLaidOut()
        assertInSheet("命令步骤")
        capture("session-detail-mock-steps-large-font.png")

        compose.onNode(inSheet(hasText(MockSession.steps[2].title))).performClick()
        settle()
        assertSheetIsLaidOut()
        compose.onNodeWithContentDescription("返回步骤列表").assertHeightIsAtLeast(48.dp)
        compose.onNode(inSheet(hasText("复制命令"))).assertHeightIsAtLeast(48.dp)
        capture("session-detail-mock-detail-large-font.png")
    }

    /* --------------------------------------------------------- messages */

    @Test
    fun subagentSummaryOpensTheFullMessage() {
        showMock()
        val bodyOnly = screenFingerprint()

        compose.onNodeWithContentDescription(MockSession.subagentSummaryDescription).performScrollTo().performClick()
        settle()
        assertSheetIsLaidOut()

        compose.onNode(inSheet(hasText("子代理消息"))).assertExists()
        // The sheet states that the transcript has no protocol source yet.
        assertInSheet(MockSession.subagentUnavailableNote)
        MockSession.subagentMessages.forEach { message ->
            compose.onNode(inSheet(hasText(message.author))).assertExists()
            compose.onNode(inSheet(hasText(message.meta))).assertExists()
        }
        capture("session-detail-mock-message.png", distinctFrom = bodyOnly)

        compose.onNodeWithText("关闭").performClick()
        settle()
        assertTrue("关闭弹层后仍存在弹层窗口", compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(MockSession.title).assertExists()
    }

    /* ------------------------------------------------------------ semantics */

    @Test
    fun summaryAndStepRowsCarryMergedButtonSemantics() {
        showMock(session = MockSessionManySteps)
        // One merged node per card: the description includes the derived counts and the
        // "接口未提供" caveat, so TalkBack cannot report a stale step count.
        compose.onNodeWithContentDescription(MockSessionManySteps.commandSummaryDescription)
            .assertExists()
        compose.onNodeWithContentDescription(MockSessionManySteps.subagentSummaryDescription)
            .assertExists()

        compose.onNodeWithContentDescription(MockSessionManySteps.commandSummaryDescription).performScrollTo().performClick()
        settle()
        val row = MockSessionManySteps.steps[2]
        // Row semantics describe index, title and status in one utterance.
        compose.onNode(inSheet(
            SemanticsMatcher("第 3 步有合并语义") { node ->
                val descriptions = node.config
                    .getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                    .orEmpty()
                descriptions.any {
                    it.contains("第 3 步") && it.contains(row.title) && it.contains(row.status.label)
                }
            },
        )).assertExists()
        assertFalse(
            "失败行的状态不应只靠颜色表达",
            row.status.label.isBlank(),
        )
    }
}