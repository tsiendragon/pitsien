package com.sam.pidash.ui.common

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sam.pidash.ui.theme.PiDashTheme
import com.sam.pidash.ui.theme.PiType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class TailPathTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun candidatesPreserveFullPathThenDropLeadingSegments() {
        assertEquals(
            listOf("/a/b/c/repo", "…/b/c/repo", "…/c/repo", "…/repo", "repo"),
            tailPathCandidates("/a/b/c/repo"),
        )
        assertEquals(listOf("/"), tailPathCandidates("/"))
        assertEquals(listOf("/a/b/repo", "…/b/repo", "…/repo", "repo"), tailPathCandidates("/a/b/repo/"))
        assertEquals(listOf("repo"), tailPathCandidates("repo"))
        assertEquals(listOf(""), tailPathCandidates(""))
        assertEquals(listOf("~/repos/pitsien", "…/repos/pitsien", "…/pitsien", "pitsien"), tailPathCandidates("~/repos/pitsien"))
    }

    @Test
    fun narrowWidthsSelectRepoAndWideWidthsSelectFullPath() {
        val path = "/srv/work/example/repos/pitsien"
        val measure = { text: String -> text.length * 10f }
        assertEquals(path, selectTailPath(path, 1_000f, measure))
        assertEquals("…/pitsien", selectTailPath(path, 90f, measure))
        assertEquals("pitsien", selectTailPath(path, 40f, measure))
        // A pathological sub-repository width still returns the real final segment, not an
        // empty string or a shared prefix; TextOverflow is the final visual fallback.
        assertEquals("pitsien", selectTailPath(path, 0f, measure))
    }

    @Test
    fun remoteUrlUsesTheSameTailRulesAndKeepsGitSuffix() {
        val url = "https://github.com/org/repo.git"
        val measure = { text: String -> text.length.toFloat() }
        assertEquals(url, selectTailPath(url, url.length.toFloat(), measure))
        assertEquals("…/org/repo.git", selectTailPath(url, 14f, measure))
        assertEquals("…/repo.git", selectTailPath(url, 10f, measure))
        assertEquals("repo.git", selectTailPath(url, 7f, measure))
    }

    @Test
    fun narrowestComposableShowsRepoAndExposesCompletePathToAccessibility() {
        val path = "/srv/work/example/repos/pitsien"
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
            ) {
                PiDashTheme {
                    TailPathText(
                        path = path,
                        modifier = Modifier.width(1.dp),
                        style = PiType.monoMicro,
                        color = androidx.compose.ui.graphics.Color.Black,
                    )
                }
            }
        }

        val node = compose.onNodeWithContentDescription(path, useUnmergedTree = true)
        node.assertIsDisplayed()
        val visibleText = node.fetchSemanticsNode().config[SemanticsProperties.Text]
            .joinToString("") { it.text }
        assertEquals("pitsien", visibleText)
        assertTrue(!visibleText.startsWith("/home"))
    }
}
