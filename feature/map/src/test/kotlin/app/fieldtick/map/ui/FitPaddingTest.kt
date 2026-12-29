package app.fieldtick.map.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FitPaddingTest {
    @Test fun smallPaddingIsKept() {
        assertEquals(FitPadding(10, 10, 10, 10), FitPadding.clampTo(FitPadding(10, 10, 10, 10), 400, 400))
    }

    @Test fun fullScreenPaddingOnTheTrimPreviewLeavesRoomForTheRoute() {
        // 200 dp at 3x = 600 px tall; the default non-fullscreen padding (88 + 128 dp) is 648 px, more than the map.
        val p = FitPadding.clampTo(FitPadding(144, 264, 144, 384), 1080, 600)
        assertTrue(p.top + p.bottom <= 600 * 0.6f)
        assertTrue(p.left + p.right <= 1080 * 0.6f)
        assertTrue(p.top > 0 && p.bottom > 0)
        // The ratio between the edges is kept.
        assertTrue(p.bottom > p.top)
    }

    @Test fun degenerateSizesAndNegativesGiveZeroPadding() {
        assertEquals(FitPadding(0, 0, 0, 0), FitPadding.clampTo(FitPadding(-5, 50, 50, 50), 0, 0))
    }
}
