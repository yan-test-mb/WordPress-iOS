package org.wordpress.android.port

import org.junit.Assert.assertEquals
import org.junit.Test

class RankingBarFractionTest {
    @Test
    fun computesEachWidthRelativeToTheLargestCount() {
        assertEquals(1f, rankingBarFraction(80, 80), 0f)
        assertEquals(0.5f, rankingBarFraction(40, 80), 0f)
        assertEquals(0.125f, rankingBarFraction(10, 80), 0f)
    }

    @Test
    fun handlesEmptyOrInvalidCountsAndClampsTheWidth() {
        assertEquals(0f, rankingBarFraction(0, 0), 0f)
        assertEquals(0f, rankingBarFraction(5, 0), 0f)
        assertEquals(0f, rankingBarFraction(-5, 80), 0f)
        assertEquals(1f, rankingBarFraction(Long.MAX_VALUE, 80), 0f)
    }
}
