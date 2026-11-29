package com.sam.pidash

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.domain.model.LiveGroup
import com.sam.pidash.ui.live.LiveGroupsContent
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Real Compose UI tests for confirmed group deletion.
 *
 * LiveGroupsContent is rendered directly (no AlertDialog/Popup), same as
 * [GroupRenameDialogTest]: Compose 1.7.5 + Material3 1.3.1 never becomes idle on
 * Robolectric when a Popup is involved.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class GroupDeleteDialogTest {
    @get:Rule val compose = createComposeRule()

    private val deletes = mutableListOf<String>()
    private var failNextDelete = false

    private fun showGroups(busy: Boolean = false) {
        compose.setContent {
            PiDashTheme {
                Surface {
                    var groups by remember {
                        mutableStateOf(
                            listOf(
                                LiveGroup("work", "工作", listOf("one")),
                                LiveGroup("personal", "个人", listOf("two")),
                            ),
                        )
                    }
                    var error by remember { mutableStateOf<String?>(null) }
                    var busyState by remember { mutableStateOf(busy) }
                    LiveGroupsContent(
                        groups = groups,
                        groupName = "",
                        busy = busyState,
                        error = error,
                        onGroupNameChange = {},
                        onBusyChange = { busyState = it },
                        onErrorChange = { error = it },
                        onCreate = {},
                        onRename = { _, _ -> Result.success(Unit) },
                        onDelete = { groupId ->
                            deletes += groupId
                            if (failNextDelete) {
                                Result.failure(IllegalStateException("删除失败，请稍后重试"))
                            } else {
                                groups = groups.filterNot { it.id == groupId }
                                Result.success(Unit)
                            }
                        },
                    )
                }
            }
        }
    }

    @Test fun firstTapOnlyArmsTheRowWithoutCallingOnDelete() {
        showGroups()

        compose.onNodeWithContentDescription("删除工作").performClick()

        compose.onNodeWithText("确认删除").assertIsDisplayed()
        // The armed row replaces its icon with the confirm label.
        compose.onNodeWithContentDescription("删除工作").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<String>(), deletes) }
    }

    @Test fun secondTapConfirmsAndTheRowDisappears() {
        showGroups()
        compose.onNodeWithContentDescription("删除工作").performClick()

        compose.onNodeWithText("确认删除").performClick()

        compose.runOnIdle {
            assertEquals(listOf("work"), deletes)
        }
        compose.onNodeWithText("工作 · 1 个会话").assertDoesNotExist()
        compose.onNodeWithText("个人 · 1 个会话").assertIsDisplayed()
        // The untargeted row never entered the armed state.
        compose.onNodeWithText("确认删除").assertDoesNotExist()
        compose.onNodeWithContentDescription("删除个人").assertIsDisplayed()
    }

    @Test fun deleteFailureShowsTheErrorAndRearmsNothing() {
        showGroups()
        failNextDelete = true
        compose.onNodeWithContentDescription("删除工作").performClick()

        compose.onNodeWithText("确认删除").performClick()

        compose.onNodeWithText("删除失败，请稍后重试").assertIsDisplayed()
        compose.onNodeWithText("工作 · 1 个会话").assertIsDisplayed()
        compose.onNodeWithText("确认删除").assertDoesNotExist()
        compose.onNodeWithContentDescription("删除工作").assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, deletes.size) }
    }

    @Test fun armingOneRowThenArmingAnotherOnlyKeepsTheLatestArmed() {
        showGroups()
        compose.onNodeWithContentDescription("删除工作").performClick()
        compose.onNodeWithContentDescription("删除个人").performClick()

        compose.runOnIdle { assertEquals(emptyList<String>(), deletes) }
        compose.onNodeWithText("确认删除").assertIsDisplayed()
        compose.onNodeWithContentDescription("删除工作").assertIsDisplayed()
        compose.onNodeWithContentDescription("删除个人").assertDoesNotExist()
        compose.onNodeWithText("确认删除").performClick()

        compose.runOnIdle { assertEquals(listOf("personal"), deletes) }
        compose.onNodeWithText("工作 · 1 个会话").assertIsDisplayed()
    }

    @Test fun openingRenameResetsTheArmedRow() {
        showGroups()
        compose.onNodeWithContentDescription("删除工作").performClick()
        compose.onNodeWithContentDescription("重命名个人").performClick()

        compose.onNodeWithText("确认删除").assertDoesNotExist()
        compose.onNodeWithText("分组名").assertIsDisplayed()
    }

    @Test fun busyDisablesEveryDeleteControl() {
        showGroups(busy = true)

        compose.onNodeWithContentDescription("删除工作").assertIsNotEnabled()
        compose.onNodeWithContentDescription("删除个人").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(emptyList<String>(), deletes) }
    }
}