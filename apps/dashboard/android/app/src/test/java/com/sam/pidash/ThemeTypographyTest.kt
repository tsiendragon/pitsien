package com.sam.pidash

import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.sam.pidash.ui.theme.PiType
import com.sam.pidash.ui.theme.PiTypography
import com.sam.pidash.ui.theme.piTextSelectionColors
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeTypographyTest {
    @Test fun pageAndDialogTitlesFollowLiveHeader() {
        listOf(PiTypography.titleLarge, PiTypography.titleMedium, PiTypography.headlineSmall).forEach {
            assertEquals(PiType.pageTitle, it)
            assertEquals(15.sp, it.fontSize)
            assertEquals(PiType.pageTitle.lineHeight, it.lineHeight)
        }
    }
    @Test fun bodyAndSecondaryTextUseReadingScale() {
        assertEquals(PiType.body, PiTypography.bodyLarge)
        assertEquals(PiType.body, PiTypography.bodyMedium)
        assertEquals(PiType.footnote, PiTypography.bodySmall)
        assertEquals(PiType.footnote, PiTypography.labelLarge)
        assertEquals(PiType.caption, PiTypography.labelSmall)
    }
    @Test fun everyMaterialRoleHasTheSameProseFamily() {
        listOf(PiTypography.displayLarge, PiTypography.displayMedium, PiTypography.displaySmall,
            PiTypography.headlineLarge, PiTypography.headlineMedium, PiTypography.headlineSmall,
            PiTypography.titleLarge, PiTypography.titleMedium, PiTypography.titleSmall,
            PiTypography.bodyLarge, PiTypography.bodyMedium, PiTypography.bodySmall,
            PiTypography.labelLarge, PiTypography.labelMedium, PiTypography.labelSmall).forEach {
            assertEquals(FontFamily.SansSerif, it.fontFamily)
        }
    }
    @Test fun selectionUsesTheAccentWithAVisibleWash() {
        val accent = Color(0xFF007AFF)
        val colors = piTextSelectionColors(lightColorScheme(primary = accent))
        assertEquals(accent, colors.handleColor)
        assertEquals(accent, colors.backgroundColor.copy(alpha = 1f))
        assertEquals(0.45f, colors.backgroundColor.alpha, 0.01f)
    }

    @Test fun codeKeepsItsOwnMonospacedFamily() {
        assertEquals(PiType.codeFamily, PiType.mono.fontFamily)
        assertEquals(PiType.codeFamily, PiType.monoMicro.fontFamily)
        assertEquals("'liga' 0, 'clig' 0, 'calt' 0", PiType.mono.fontFeatureSettings)
        assertEquals(14.sp, PiType.userMessage.fontSize)
        assertEquals(15.sp, PiType.body.fontSize)
    }
}
