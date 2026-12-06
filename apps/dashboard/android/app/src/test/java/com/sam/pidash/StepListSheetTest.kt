package com.sam.pidash

import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.sam.pidash.domain.model.LiveActivity
import com.sam.pidash.domain.model.LiveTimelineItem
import com.sam.pidash.ui.live.NativeActivityCard
import com.sam.pidash.ui.live.StepListSheet
import com.sam.pidash.ui.live.StepListTag
import com.sam.pidash.ui.common.FailureGlyphTag
import com.sam.pidash.ui.common.SuccessGlyphTag
import com.sam.pidash.ui.theme.PiDashTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Production step list: the middle level between the activity card and one command's detail.
 *
 * Rules this file enforces (docs/session-detail-implementation-plan.md):
 * - rows carry only real fields — `toolName`, `toolArgumentPreview`, `done / running / error /
 *   unknown` — and never a per-step duration, exit code, re-run action or sub-agent message;
 * - one row opens the existing `StepDetailDialog`; closing it returns to the same scrolled list,
 *   dismissing the list leaves the feed alone;
 * - compact sync (omitted arguments/outputs) says so and offers the one existing loader;
 * - a 20+ step run scrolls, keeps its position across a detail round trip, and every row and
 *   action stays at least 48 dp at 200 % font scale with merged button semantics.
 *
 * Screenshots use `captureScreenRoboImage` because a `ModalBottomSheet` lives in its own window;
 * the clock stays on autoAdvance so that window is measured before the capture.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class StepListSheetTest {
    @get:Rule val compose = createComposeRule()

    /* ------------------------------------------------------------- fixtures */

    private fun msg(id: String, text: String = "", role: String = "assistant") =
        LiveTimelineItem(id, role, text)

    private fun step(
        id: String,
        tool: String,
        args: String,
        output: String,
        status: String = "done",
        error: Boolean = false,
        argsOmitted: Boolean = false,
        outputOmitted: Boolean = false,
    ) = LiveTimelineItem(
        id, "tool", output, toolName = tool, toolCallId = "call-$id", toolArgs = args,
        isError = error, status = status,
        toolArgsOmitted = argsOmitted, toolOutputOmitted = outputOmitted,
    )

    /** One turn with all four real states the protocol can report. */
    private fun fourStates() = LiveActivity(
        "turn", "本轮", "running",
        listOf(
            msg("u", "请检查构建", "user"),
            step("s1", "bash", """{"command":"npm ci --prefer-offline"}""", "added 421 packages"),
            step("s2", "bash", """{"command":"npm run build"}""", "执行中…", status = "running"),
            step("s3", "bash", """{"command":"npm test"}""", "1 failed", status = "error", error = true),
            step("s4", "read", """{"path":"/workspace/project/src/sudo.ts"}""", "", status = "pending"),
            msg("a", "构建通过，测试有一处失败。"),
        ),
    )

    private fun manySteps(count: Int = 24) = LiveActivity(
        "many", "本轮", "running",
        listOf(msg("u", "扫一遍仓库", "user")) + (1..count).map { n ->
            step(
                "s$n", if (n % 3 == 0) "read" else "bash",
                if (n % 3 == 0) """{"path":"/repo/src/file$n.kt"}""" else """{"command":"echo step $n"}""",
                "step $n",
                status = when {
                    n == count -> "running"
                    n % 7 == 0 -> "pending"
                    else -> "done"
                },
            )
        },
    )

    private fun compactActivity() = LiveActivity(
        "compact", "本轮", "done",
        listOf(
            msg("u", "继续", "user"),
            step("s1", "bash", "", "执行中…", argsOmitted = true, outputOmitted = true),
            step("s2", "read", "", "", argsOmitted = true, outputOmitted = true),
            msg("a", "已完成。"),
        ),
    )

    private fun fixture(scale: Float = 1f, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = scale),
            ) {
                PiDashTheme {
                    Surface {
                        Column(
                            Modifier.fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                        ) { content() }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Opens the step list the way a reader does: tap the 执行步骤 door on the card. */
    private fun openSheet(
        activity: LiveActivity = fourStates(),
        scale: Float = 1f,
        loading: Boolean = false,
        error: String? = null,
        onLoad: () -> Unit = {},
    ) {
        fixture(scale) {
            NativeActivityCard(
                activity = activity,
                onOpen = {},
                onRequestFullDetail = onLoad,
                fullDetailLoading = loading,
                fullDetailError = error,
            )
        }
        compose.onNodeWithText("执行步骤").performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun row(index: Int) =
        compose.onNodeWithContentDescription("第 $index 步", substring = true)

    /** The merged row description must contain the status wording, not only a colour. */
    private fun assertRowStatus(index: Int, label: String) {
        compose.onNode(
            SemanticsMatcher("第 $index 步 包含 $label") { node ->
                node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                    .orEmpty().any { it.contains("第 $index 步") && it.contains(label) }
            },
        ).assertExists()
    }

    private fun listOffset(): Float {        val node = compose.onNodeWithTag(StepListTag).fetchSemanticsNode()
        return node.config[SemanticsProperties.VerticalScrollAxisRange].value()
    }

    private fun clipboard() = ApplicationProvider.getApplicationContext<Context>()
        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun copied() = clipboard().primaryClip?.getItemAt(0)?.text?.toString()

    /** One html-producing step plus a noisy one, for the file-link door. */
    private fun htmlStepActivity() = LiveActivity(
        "html", "本轮", "done",
        listOf(
            msg("u", "生成一份 HTML 报告", "user"),
            step("s1", "write", """{"path":"docs/foo.html"}""", "wrote docs/foo.html"),
            step("s2", "bash", """{"command":"npm ci"}""", "added 421 packages in 12s"),
        ),
    )

    /* ---------------------------------------------------------------- tests */

    @Test
    fun stepListShowsOnlyRealFieldsAndAllFourStates() {
        openSheet()
        compose.onNodeWithTag(StepListTag).assertExists()

        // Derived counts, not a hardcoded "5 步".
        compose.onNodeWithText("4 步 · 1 失败 · 1 进行中 · 1 状态未确认").assertExists()
        // Tool name + argument preview per row.
        compose.onNodeWithText("npm ci --prefer-offline").assertExists()
        compose.onNodeWithText("/workspace/project/src/sudo.ts").assertExists()
        // Status is written out, so it survives greyscale, screenshots and TalkBack.
        assertRowStatus(1, "完成")
        assertRowStatus(2, "进行中")
        assertRowStatus(3, "失败")
        assertRowStatus(4, "状态未确认")
        // Four real states, four different marks: one failure cross, one breathing running dot,
        // one quiet unknown dot and one settled success check — the check is on `s1` only.
        compose.onAllNodesWithTag(FailureGlyphTag, useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithTag(SuccessGlyphTag, useUnmergedTree = true).assertCountEquals(1)

        // Nothing the protocol cannot source may appear: no per-step duration, exit code,
        // re-run action or sub-agent message body.
        compose.onAllNodesWithText("耗时", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("退出码", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("重新运行", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("子代理", substring = true).assertCountEquals(0)

        capture("step-list-sheet.png")
    }

    @Test
    fun rowSemanticsMergeIndexToolPreviewAndStatus() {
        openSheet()
        // One utterance per row instead of four loose labels.
        compose.onNode(
            SemanticsMatcher("第 3 步合并了工具名、命令与状态") { node ->
                node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                    .orEmpty().any { it.contains("第 3 步") && it.contains("bash") && it.contains("失败") }
            },
        ).assertExists()
        compose.onNodeWithContentDescription("第 3 步", substring = true)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun rowOpensExistingDetailDialogCopiesAndReturnsToTheList() {
        openSheet()
        row(3).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("步骤详情").assertExists()
        compose.onNodeWithText("执行状态：失败").assertExists()
        compose.onNodeWithText("1 failed").assertExists()
        capture("step-list-detail.png")

        compose.onNodeWithText("复制命令").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("npm test", copied()) }
        compose.onNodeWithText("复制输出").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("1 failed", copied()) }

        compose.onNodeWithText("关闭").performClick()
        compose.waitForIdle()
        // Back on the list: the detail is gone, the sheet is not.
        compose.onNodeWithText("步骤详情").assertDoesNotExist()
        compose.onNodeWithTag(StepListTag).assertExists()
        row(3).assertIsDisplayed()
    }

    @Test
    fun stepDetailOpensHtmlLinksThroughTheSheetAndTheCard() {
        // Both ways into the sheet must reach the detail dialog with the screen's openers:
        // the activity card (older entry) and the conversation timeline (default view).
        val opened = mutableListOf<String>()
        val urls = mutableListOf<String>()
        fixture {
            NativeActivityCard(
                activity = htmlStepActivity(),
                onOpen = {},
                onOpenPath = { opened += it },
                onOpenUrl = { urls += it },
            )
        }
        compose.onNodeWithText("执行步骤").performScrollTo().performClick()
        compose.waitForIdle()
        row(1).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("步骤详情").assertExists()
        // The relative path the step was pointed at is offered under its own label, so a
        // `docs/foo.html` write/read result is one tap away from the HTML preview.
        compose.onNodeWithText("打开文件预览：docs/foo.html").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("docs/foo.html"), opened) }
        // The dialog stays open (and the sheet with it): opening a preview is not a dismiss.
        compose.onNodeWithText("步骤详情").assertExists()
        assertTrue("没有发出任何链接", urls.isEmpty())
    }

    @Test
    fun noisyLogStaysTextAndOffersNoFakeLink() {
        openSheet(activity = htmlStepActivity())
        row(2).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("added 421 packages in 12s").assertExists()
        // A package-manager log has no target, so no link button may appear for it.
        compose.onAllNodesWithText("打开文件预览", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("打开链接", substring = true).assertCountEquals(0)
        // Copying still works, unchanged.
        compose.onNodeWithText("复制输出").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("added 421 packages in 12s", copied()) }
    }

    @Test
    fun absolutePathAndWebLinkInOutputAreOneTap() {
        val activity = LiveActivity(
            "abs", "本轮", "done",
            listOf(
                msg("u", "预览", "user"),
                step("s1", "bash", """{"command":"curl -s localhost"}""",
                    "已生成 /tmp/mock/index.html\n详见 https://example.test/mock"),
            ),
        )
        val opened = mutableListOf<String>()
        val urls = mutableListOf<String>()
        fixture {
            NativeActivityCard(
                activity = activity,
                onOpen = {},
                onOpenPath = { opened += it },
                onOpenUrl = { urls += it },
            )
        }
        compose.onNodeWithText("执行步骤").performScrollTo().performClick()
        compose.waitForIdle()
        row(1).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("打开文件预览：/tmp/mock/index.html").performScrollTo().performClick()
        compose.onNodeWithText("打开链接：https://example.test/mock").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("/tmp/mock/index.html"), opened)
            assertEquals(listOf("https://example.test/mock"), urls)
        }
    }

    @Test
    fun fileDoorsStayAt48dpAndSurviveLargeFont() {
        openSheet(activity = htmlStepActivity(), scale = 2f)
        row(1).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("打开文件预览：docs/foo.html")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun dismissingTheListClosesOnlyTheSheet() {
        openSheet()
        compose.onNodeWithContentDescription("关闭步骤列表").assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()

        compose.onAllNodesWithTag(StepListTag).assertCountEquals(0)
        compose.onNodeWithText("步骤详情").assertDoesNotExist()
        // The feed is untouched: the card and its reply are still there.
        compose.onNodeWithText("执行步骤").assertExists()
        compose.onNodeWithText("构建通过，测试有一处失败。").assertExists()
    }

    @Test
    fun compactOmittedSaysSoAndOffersTheOneLoader() {
        var loads = 0
        openSheet(activity = compactActivity(), onLoad = { loads++ })

        compose.onNodeWithText("精简同步：命令参数与输出按需加载").assertExists()
        // The row is honest about its own missing body instead of pretending to be empty.
        assertRowStatus(1, "参数按需加载")
        capture("step-list-compact.png")

        // Opening the list on a compact turn already asked for the full record (one loader, the
        // same call as the session chrome); the banner button reuses that one action instead of
        // inventing a second loader.
        compose.runOnIdle { assertEquals(1, loads) }
        compose.onNodeWithText("加载完整记录").assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(2, loads) }
        assertRowStatus(1, "参数按需加载")
    }

    @Test
    fun openingACompactTurnShowsTheLoadItJustStarted() {
        // The banner is driven by the screen's flag, so the first screen after opening must
        // already be in flight — never a stale "nothing is happening" view.
        var loads = 0
        val loading = mutableStateOf(false)
        fixture {
            NativeActivityCard(
                activity = compactActivity(),
                onOpen = {},
                onRequestFullDetail = { loads++; loading.value = true },
                fullDetailLoading = loading.value,
            )
        }
        compose.onNodeWithText("执行步骤").performScrollTo().performClick()
        compose.waitForIdle()

        compose.runOnIdle { assertEquals(1, loads) }
        compose.onNodeWithText("正在加载完整记录…").assertExists()
        compose.onAllNodesWithText("加载完整记录").assertCountEquals(0)
    }

    @Test
    fun repeatedStepIdsOpenTheRowThatWasTapped() {
        // A merged tool call/result pair can project the same id twice; the list must not crash
        // (duplicate LazyColumn keys) and a tap must open that row, not the first id match.
        val duplicated = LiveActivity(
            "dupe", "本轮", "done",
            listOf(
                msg("u", "继续", "user"),
                step("same", "bash", """{"command":"npm run lint"}""", "lint ok"),
                step("same", "bash", """{"command":"npm test"}""", "1 failed", status = "error", error = true),
            ),
        )
        openSheet(activity = duplicated)
        compose.onNodeWithText("2 步 · 1 失败").assertExists()

        row(2).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("步骤详情").assertExists()
        // The dialog shows the tapped row, not the first row sharing its id: the failing step.
        compose.onNodeWithText("执行状态：失败").assertExists()
        // Its command appears twice on purpose — once in the row behind, once in the dialog.
        compose.onAllNodesWithText("npm test").assertCountEquals(2)
        // The other row sharing the id is still only its own row: the dialog did not follow id.
        compose.onAllNodesWithText("npm run lint").assertCountEquals(1)
    }

    @Test
    fun loadingAndErrorStatesComeFromTheScreen() {
        fixture {
            StepListSheet(
                steps = compactActivity().items.filter { it.role == "tool" },
                onDismiss = {},
                loading = true,
                error = null,
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("正在加载完整记录…").assertExists()
        compose.onAllNodesWithText("加载完整记录").assertCountEquals(0)
        capture("step-list-loading.png")
    }

    @Test
    fun loadFailureIsShownVerbatimWithARetry() {
        var loads = 0
        fixture {
            StepListSheet(
                steps = compactActivity().items.filter { it.role == "tool" },
                onDismiss = {},
                error = "完整记录加载失败",
                onLoadFullDetail = { loads++ },
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("完整记录加载失败").assertExists()
        compose.onNodeWithText("重试加载").performClick()
        compose.runOnIdle { assertEquals(1, loads) }
    }

    @Test
    fun twentyFourStepsScrollToTheLastRowAndKeepPositionAcrossDetail() {
        val activity = manySteps()
        openSheet(activity = activity)

        val start = listOffset()
        compose.onNodeWithTag(StepListTag)
            .performScrollToNode(hasContentDescription("第 24 步", substring = true))
        compose.waitForIdle()
        row(24).assertIsDisplayed()
        val scrolled = listOffset()
        assertTrue("列表没有滚动（$start → $scrolled）", scrolled > start + 100f)
        capture("step-list-long.png")

        row(24).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("步骤详情").assertExists()
        compose.onNodeWithText("执行状态：进行中").assertExists()

        compose.onNodeWithText("关闭").performClick()
        compose.waitForIdle()
        // Same list, same offset: the row the reader was looking at is displayed again.
        row(24).assertIsDisplayed()
        val restored = listOffset()
        assertTrue("返回列表后滚动位置丢失（$restored，滚动后 $scrolled，初始 $start）", restored >= scrolled - 1f)
    }

    @Test
    fun largeFontKeepsRowsAndActionsAt48dp() {
        openSheet(scale = 2f)
        compose.onNodeWithContentDescription("关闭步骤列表").assertHeightIsAtLeast(48.dp)
        row(1).assertHeightIsAtLeast(48.dp)
        // Every row still opens: the minimum height grows with the text instead of clipping it.
        row(3).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("步骤详情").assertExists()
        capture("step-list-large-font.png")
    }

    /* ----------------------------------------------------------- screenshots */

    /**
     * A sheet lives in its own window, so only a screen capture shows both the feed and the
     * sheet. The checks stay relative (decodable, viewport-sized, not blank) — no absolute
     * pixel offsets that would turn a viewport change into a fake failure.
     */
    private fun capture(name: String) {
        val file = File("src/test/screenshots/$name")
        captureScreenRoboImage(file)
        assertTrue("截图未生成：${file.path}", file.isFile)
        assertTrue("截图过小：${file.path} ${file.length()} B", file.length() > 8_000)
        val bitmap = BitmapFactory.decodeFile(file.path)
        assertTrue("截图无法解码：${file.path}", bitmap != null)
        val metrics = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
        assertEquals("截图宽度应为视口宽度", metrics.widthPixels, bitmap!!.width)
        assertEquals("截图高度应为视口高度", metrics.heightPixels, bitmap.height)
        val colours = buildSet {
            for (x in 0 until bitmap.width step 12) {
                for (y in 0 until bitmap.height step 12) add(bitmap.getPixel(x, y))
            }
        }
        assertTrue("截图近似空白（仅 ${colours.size} 种颜色）：${file.path}", colours.size > 20)
    }
}