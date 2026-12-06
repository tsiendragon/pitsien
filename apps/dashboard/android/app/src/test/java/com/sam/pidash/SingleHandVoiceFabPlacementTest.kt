package com.sam.pidash

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.data.local.VoiceHand
import com.sam.pidash.domain.model.VoiceInputPhase
import com.sam.pidash.ui.live.VoiceHoldFab
import com.sam.pidash.ui.theme.PiDashTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Verifies that Scaffold owns the bottom-bar inset and the one-handed FAB adds only 16 dp. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class SingleHandVoiceFabPlacementTest {
    @get:Rule val compose = createComposeRule()

    private var bottomBarHeight by mutableStateOf(80.dp)
    private var contentPaddingBottom = 0.dp
    private var density = 1f

    private fun renderFixture() {
        compose.setContent {
            density = LocalDensity.current.density
            PiDashTheme {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    bottomBar = {
                        Box(
                            Modifier.fillMaxWidth()
                                .height(bottomBarHeight)
                                .testTag(BottomBarTag),
                        )
                    },
                ) { padding ->
                    contentPaddingBottom = padding.calculateBottomPadding()
                    Box(Modifier.fillMaxSize().padding(padding).testTag(ContentTag)) {
                        VoiceHoldFab(
                            phase = VoiceInputPhase.Idle,
                            side = VoiceHand.RIGHT,
                            onStart = {},
                            onStop = {},
                            onCancel = {},
                            onClick = {},
                            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertPlacement(expectedBottomBarHeight: Dp) {
        compose.runOnIdle {
            assertEquals(expectedBottomBarHeight.value, contentPaddingBottom.value, 0.01f)
        }
        val fab = compose.onNodeWithTag(FabTag).getUnclippedBoundsInRoot()
        val bottomBar = compose.onNodeWithTag(BottomBarTag).getUnclippedBoundsInRoot()
        val content = compose.onNodeWithTag(ContentTag).getUnclippedBoundsInRoot()
        val gap = bottomBar.top - fab.bottom

        assertTrue("FAB bottom ${fab.bottom} overlaps bottom bar top ${bottomBar.top}", fab.bottom < bottomBar.top)
        assertEquals("FAB-to-bottom-bar gap", 16f, gap.value, 2f)
        assertEquals("content must end at the bottom bar exactly once", bottomBar.top.value, content.bottom.value, 0.01f)
    }

    @Test
    fun scaffoldSuppliesBottomBarHeightAndFabStays16DpAboveIt() {
        renderFixture()
        assertPlacement(80.dp)
    }

    @Test
    fun bottomBarGrowthForImeKeepsGapAndContentInsetConsistent() {
        renderFixture()
        assertPlacement(80.dp)

        // Equivalent to imePadding growing the real bottom bar: no actual IME injection is needed.
        bottomBarHeight = 160.dp
        compose.waitForIdle()

        assertPlacement(160.dp)
    }

    @Test
    fun globalPositionBeforeInsetPaddingMeasuresTheInsetContribution() {
        val imeHeightPx = 80
        var observedHeightPx = 0
        compose.setContent {
            density = LocalDensity.current.density
            Box(
                Modifier.fillMaxWidth()
                    .onGloballyPositioned { observedHeightPx = it.size.height }
                    .windowInsetsPadding(WindowInsets(bottom = imeHeightPx))
                    .height(20.dp),
            )
        }

        compose.runOnIdle {
            val contentHeightPx = (20.dp.value * density).toInt()
            assertEquals(contentHeightPx + imeHeightPx, observedHeightPx)
        }
    }

    private companion object {
        const val FabTag = "voice-hold-fab"
        const val BottomBarTag = "test-bottom-bar"
        const val ContentTag = "test-scaffold-content"
    }
}
