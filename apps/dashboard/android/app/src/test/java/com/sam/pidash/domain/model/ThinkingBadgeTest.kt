package com.sam.pidash.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ThinkingBadgeTest {
    @Test fun zeroAndNegativeCountsRenderNothing() {
        assertEquals("", thinkingBadge(0))
        assertEquals("", thinkingBadge(-1))
    }

    @Test fun eachThinkingBlockRendersOneAdjacentGlyph() {
        assertEquals("🤔", thinkingBadge(1))
        assertEquals("🤔🤔🤔", thinkingBadge(3))
    }
}
