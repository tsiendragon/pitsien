package com.sam.pidash

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.sam.pidash.domain.model.LiveGoalAnchor
import com.sam.pidash.domain.model.LiveGoalBlocker
import com.sam.pidash.domain.model.LiveGoalItem
import com.sam.pidash.domain.model.GOAL_STALE_MESSAGE_THRESHOLD
import com.sam.pidash.domain.model.goalSummary
import com.sam.pidash.ui.live.SessionSubtitleRow
import com.sam.pidash.ui.live.LiveGoalDialog
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.Radii
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The session title's compact goal entry: it appears only when a goal exists, carries the real
 * `GoalSummary` state on the project/model subtitle, marks "needs the user" with words as well as
 * a colour, and opens the very same [LiveGoalDialog] the overflow menu opens.
 *
 * The fixture mirrors `LiveSessionScreen`'s top bar (48 dp back/menu targets, emoji, title,
 * subtitle row) because the screen itself needs a repository; the chip and the dialog it opens
 * are the production composables.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class GoalStatusChipTest {
    @get:Rule val compose = createComposeRule()

    private fun goal(
        status: String = "active",
        items: List<String> = listOf("done", "in_progress"),
        blockers: List<LiveGoalBlocker> = emptyList(),
        messagesSinceUpdate: Int = 0,
    ) = LiveGoalAnchor(
        objective = "把缓存层的验收补齐，再统一构建脚本",
        status = status,
        workItems = items.mapIndexed { index, state -> LiveGoalItem("w$index", "工作项 $index", state) },
        blockers = blockers,
        messagesSinceUpdate = messagesSinceUpdate,
    )

    private fun needsUser() = LiveGoalBlocker("b0", disposition = "needs_user", owner = "user")

    @Test fun noGoalLeavesTheSubtitleWithoutAPlaceholder() {
        fixture(goal = null)
        compose.onNodeWithContentDescription("目标", substring = true).assertDoesNotExist()
        compose.onNodeWithText("目标", substring = true).assertDoesNotExist()
        compose.onNodeWithText("pi-dash", substring = true).assertIsDisplayed()
    }

    @Test fun activeGoalShowsItsStateWordOnTheSubtitle() {
        fixture(goal())
        compose.onNodeWithText("目标 · 进行中").assertIsDisplayed()
        val chip = compose.onNodeWithContentDescription("目标，进行中", substring = true)
        chip.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }

    @Test fun pausedGoalShowsPaused() {
        fixture(goal(status = "paused"))
        compose.onNodeWithText("目标 · 已暂停").assertIsDisplayed()
    }

    @Test fun completeGoalShowsComplete() {
        fixture(goal(status = "complete", items = listOf("done", "done")))
        compose.onNodeWithText("目标 · 已完成").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w600dp-h800dp-xhdpi")
    fun aBlockerWaitingOnTheUserIsWrittenOnTheWideHeader() {
        fixture(goal(blockers = listOf(needsUser())))
        compose.onNodeWithText("目标 · 进行中 · 待处理").assertIsDisplayed()
        compose.onNodeWithContentDescription("1 项待你决定", substring = true).assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w600dp-h800dp-xhdpi")
    fun aStaleAnchorIsWrittenOnTheWideHeader() {
        fixture(goal(messagesSinceUpdate = GOAL_STALE_MESSAGE_THRESHOLD))
        compose.onNodeWithText("目标 · 进行中 · 待处理").assertIsDisplayed()
        compose.onNodeWithContentDescription("未更新", substring = true).assertIsDisplayed()
    }

    @Test fun theNarrowHeaderKeepsOnlyTheStateButStillSaysPending() {
        fixture(goal(blockers = listOf(needsUser())))
        // Narrow: the state word only, so a long title and the actions keep their room...
        compose.onNodeWithText("目标 · 进行中").assertIsDisplayed()
        compose.onNodeWithText("待处理", substring = true).assertDoesNotExist()
        // ...and the pending state survives in the warning glyph and for TalkBack.
        compose.onNodeWithContentDescription("1 项待你决定", substring = true).assertIsDisplayed()
    }

    @Test fun clickingTheChipOpensTheSameGoalDialogWithItsActions() {
        var pauses = 0
        var clears = 0
        fixture(goal(), onPause = { pauses++ }, onClear = { clears++ })
        compose.onNodeWithContentDescription("打开目标详情", substring = true).performClick()
        // The existing dialog, untouched: pause and the confirmed clear are still there.
        compose.onNodeWithText("暂停目标").assertIsDisplayed()
        compose.onNodeWithText("清理目标").assertIsDisplayed()
        compose.onNodeWithText("把缓存层的验收补齐，再统一构建脚本").assertIsDisplayed()
        compose.onNodeWithText("清理目标").performClick()
        compose.onNodeWithText("清理目标？").assertIsDisplayed()
        compose.onNodeWithText("清理").performClick()
        compose.runOnIdle { assertEquals(1, clears) }
        assertEquals(0, pauses)
    }

    @Test fun aPausedGoalOpensTheDialogThatCanResume() {
        var resumes = 0
        fixture(goal(status = "paused"), onResume = { resumes++ })
        compose.onNodeWithContentDescription("打开目标详情", substring = true).performClick()
        compose.onNodeWithText("恢复目标").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, resumes) }
    }

    @Test fun compactLight() { fixture(goal()); capture("goal-chip-light") }

    @Test @Config(qualifiers = "w600dp-h800dp-xhdpi")
    fun compactWithPending() {
        fixture(goal(blockers = listOf(needsUser())))
        capture("goal-chip-pending")
    }

    @Test fun compactLargeFont() {
        fixture(goal(blockers = listOf(needsUser())), scale = 2f)
        capture("goal-chip-large-font")
    }

    @Test fun longTitleKeepsBackAndMenuReachable() {
        fixture(goal(blockers = listOf(needsUser())), scale = 1.6f, centerTitle = true)
        listOf("返回", "会话操作").forEach {
            compose.onNodeWithContentDescription(it).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
        compose.onNodeWithContentDescription("打开目标详情", substring = true).assertIsDisplayed()
        capture("goal-chip-long-title")
    }

    private fun capture(name: String) {
        compose.onRoot().captureRoboImage("src/test/screenshots/$name.png")
    }

    private fun fixture(
        goal: LiveGoalAnchor?,
        scale: Float = 1f,
        centerTitle: Boolean = false,
        onPause: (() -> Unit)? = null,
        onResume: (() -> Unit)? = null,
        onClear: (() -> Unit)? = null,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = scale)) {
                PiDashTheme {
                    SessionTitleFixture(goal, centerTitle, onPause, onResume, onClear)
                }
            }
        }
    }
}

/** The published top bar of `LiveSessionScreen`, reduced to what the goal entry touches. */
@Composable
private fun SessionTitleFixture(
    goal: LiveGoalAnchor?,
    longTitle: Boolean,
    onPause: (() -> Unit)?,
    onResume: (() -> Unit)?,
    onClear: (() -> Unit)?,
) {
    var showGoal by remember { mutableStateOf(false) }
    val summary = remember(goal) { goalSummary(goal) }
    val accent = MaterialTheme.colorScheme.primary
    BoxWithConstraints(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        val compactGoalChip = maxWidth < 480.dp || LocalDensity.current.fontScale > 1.2f
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            IconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
            }
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.size(30.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .border(1.5.dp, accent, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) { Text("💬", style = PiType.callout) }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            if (longTitle) "重构 Live 会话缓存与验收清单并补齐回归" else "Live Pi",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = PiType.pageTitle,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            Icons.Filled.ArrowDropDown, contentDescription = null,
                            modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // The production subtitle row: the goal door plus project/model facts.
                    SessionSubtitleRow(
                        goal = summary,
                        subtitle = "pi-dash · provider/model-with-a-long-name",
                        compactGoal = compactGoalChip,
                        onOpenGoal = { showGoal = true },
                    )
                }
            }
            IconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.MoreVert, "会话操作")
            }
        }
    }
    if (showGoal) {
        val current = goal
        if (current == null) {
            AlertDialog(
                shape = Radii.sheet,
                onDismissRequest = { showGoal = false },
                title = { Text("目标", style = PiType.pageTitle) },
                text = { Text("这个会话还没有目标记录。设置或修改目标仍由 Agent 用 /goal 命令完成。") },
                confirmButton = { TextButton(onClick = { showGoal = false }) { Text("用 /goal 设置") } },
                dismissButton = { TextButton(onClick = { showGoal = false }) { Text("关闭") } },
            )
        } else {
            LiveGoalDialog(
                goal = current,
                onDismiss = { showGoal = false },
                onEditWithCommand = { showGoal = false },
                onPause = onPause,
                onResume = onResume,
                onClear = onClear,
            )
        }
    }
}