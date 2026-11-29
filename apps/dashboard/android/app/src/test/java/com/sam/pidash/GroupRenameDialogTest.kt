package com.sam.pidash

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.domain.model.LiveGroup
import com.sam.pidash.ui.live.LiveGroupsContent
import com.sam.pidash.ui.live.canRenameGroup
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Validation and real Compose UI tests for inline group renaming.
 *
 * LiveGroupsContent is rendered directly, without the AlertDialog/Popup that
 * prevents Compose 1.7.5 + Material3 1.3.1 from becoming idle on Robolectric.
 * The OutlinedTextField, buttons and callbacks below are the production ones.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class GroupRenameDialogTest {
    @get:Rule val compose = createComposeRule()

    private var renamedGroupId: String? = null
    private var renamedName: String? = null

    private fun showGroups() {
        compose.setContent {
            PiDashTheme {
                Surface {
                    LiveGroupsContent(
                        groups = listOf(
                            LiveGroup("work", "工作", listOf("one", "two")),
                            LiveGroup("personal", "个人", listOf("three")),
                        ),
                        groupName = "",
                        busy = false,
                        error = null,
                        onGroupNameChange = {},
                        onBusyChange = {},
                        onErrorChange = {},
                        onCreate = {},
                        onRename = { groupId, name ->
                            renamedGroupId = groupId
                            renamedName = name
                            Result.success(Unit)
                        },
                        onDelete = { Result.success(Unit) },
                    )
                }
            }
        }
    }

    private fun startRenamingWork() {
        compose.onNodeWithContentDescription("重命名工作").performClick()
    }

    @Test fun initialContentShowsBothGroupsAndSessionCounts() {
        showGroups()

        compose.onNodeWithText("工作 · 2 个会话").assertIsDisplayed()
        compose.onNodeWithText("个人 · 1 个会话").assertIsDisplayed()
        compose.onNodeWithContentDescription("重命名工作").assertIsDisplayed()
        compose.onNodeWithContentDescription("重命名个人").assertIsDisplayed()
    }

    @Test fun editButtonShowsTextFieldPrefilledWithCurrentName() {
        showGroups()
        startRenamingWork()

        // The EditableText semantics make onNodeWithText match the field value.
        compose.onNodeWithText("分组名").assertIsDisplayed()
        compose.onNodeWithText("工作").assertIsDisplayed()
        compose.onNodeWithText("工作 · 2 个会话").assertDoesNotExist()
        compose.onNodeWithText("保存").assertIsNotEnabled()
        compose.runOnIdle {
            assertNull(renamedGroupId)
            assertNull(renamedName)
        }
    }

    @Test fun changedNameEnablesSaveAndSubmitsTrimmedNameToOnRename() {
        showGroups()
        startRenamingWork()
        compose.onNodeWithText("工作").performTextReplacement("  新的工作  ")

        compose.onNodeWithText("保存").assertIsEnabled().performClick()

        compose.runOnIdle {
            assertEquals("work", renamedGroupId)
            assertEquals("新的工作", renamedName)
        }
    }

    @Test fun clearingRenameDraftDisablesRealSaveButton() {
        showGroups()
        startRenamingWork()
        compose.onNodeWithText("工作").performTextReplacement("")
        compose.onNodeWithText("保存").assertIsNotEnabled()

        compose.onNodeWithText("分组名").performTextReplacement("   \t\n")
        compose.onNodeWithText("保存").assertIsNotEnabled()
    }

    @Test fun unchangedNameIncludingSurroundingWhitespaceDisablesRealSaveButton() {
        showGroups()
        startRenamingWork()
        compose.onNodeWithText("保存").assertIsNotEnabled()

        compose.onNodeWithText("工作").performTextReplacement("  工作  ")
        compose.onNodeWithText("保存").assertIsNotEnabled()
    }

    @Test fun cancelRestoresGroupRowWithoutCallingOnRename() {
        showGroups()
        startRenamingWork()
        compose.onNodeWithText("取消").performClick()

        compose.onNodeWithText("分组名").assertDoesNotExist()
        compose.onNodeWithText("保存").assertDoesNotExist()
        compose.onNodeWithText("取消").assertDoesNotExist()
        compose.onNodeWithText("工作 · 2 个会话").assertIsDisplayed()
        compose.runOnIdle {
            assertNull(renamedGroupId)
            assertNull(renamedName)
        }
    }

    @Test fun nonBlankChangedNameEnablesSave() {
        assertTrue(canRenameGroup("新的工作", "工作", busy = false))
        assertTrue(canRenameGroup("  新的工作  ", "工作", busy = false))
    }

    @Test fun blankNameDisablesSave() {
        assertFalse(canRenameGroup("", "工作", busy = false))
        assertFalse(canRenameGroup("   \t\n", "工作", busy = false))
    }

    @Test fun unchangedNameDisablesSaveIncludingSurroundingWhitespace() {
        assertFalse(canRenameGroup("工作", "工作", busy = false))
        assertFalse(canRenameGroup("  工作  ", "工作", busy = false))
    }

    @Test fun busyDisablesSaveEvenForValidChangedName() {
        assertFalse(canRenameGroup("新的工作", "工作", busy = true))
    }

    @Test fun differentGroupCanReuseTheSameName() {
        assertTrue(canRenameGroup("工作", "个人", busy = false))
    }
}
