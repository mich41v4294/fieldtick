package app.fieldtick.map.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BaseMapRecoveryTest {
    @Test fun styleLoadedAndTilesDrawnRecovers() {
        assertThat(baseMapRecovered(styleLoaded = true, tilesDrawn = true)).isTrue()
    }

    @Test fun aLoadedStyleWithoutTilesIsStillAProblem() {
        assertThat(baseMapRecovered(styleLoaded = true, tilesDrawn = false)).isFalse()
    }

    @Test fun drawnTilesWithoutAFullyLoadedStyleDoNotCount() {
        assertThat(baseMapRecovered(styleLoaded = false, tilesDrawn = true)).isFalse()
    }

    // The blank probe is a main-thread query that waits for the render thread: a healthy map must not be probed
    // (polling every 1.5 s froze the app with the history heat map on, zoomed out, on a slow renderer).
    @Test fun aHealthyMapIsNotProbed() {
        assertThat(BlankMapProbe.problem(styleFailed = false, renderedFully = true)).isFalse()
    }

    @Test fun aStyleFailureOrAPartialRenderIsAProblem() {
        assertThat(BlankMapProbe.problem(styleFailed = true, renderedFully = true)).isTrue()
        assertThat(BlankMapProbe.problem(styleFailed = false, renderedFully = false)).isTrue()
    }

    @Test fun offlineWithoutACompleteFrameIsAProblemWithoutAnyQuery() {
        assertThat(BlankMapProbe.problem(styleFailed = false, renderedFully = true, offlineUnrendered = true)).isTrue()
    }

    @Test fun theProbeWindowIsBoundedAndSlow() {
        assertThat(BlankMapProbe.MAX_PROBES).isAtMost(5)
        assertThat(BlankMapProbe.RECOVERY_POLL_MS).isAtLeast(BlankMapProbe.SETTLE_MS)
    }

    @Test fun theProbeQueriesOnlyTheMiddleNinth() {
        val b = BlankMapProbe.centreBox(1344f, 2992f)
        assertThat((b[2] - b[0]) * (b[3] - b[1])).isAtMost(1344f * 2992f / 9f + 1f)
        assertThat(b[0]).isGreaterThan(0f)
        assertThat(b[2]).isLessThan(1344f)
    }

    @Test fun anotherStylesFrameDoesNotClearTheOfflineBanner() {
        assertThat(BlankMapProbe.offlineUnrendered(online = false, renderedStyleKey = "topo", currentStyleKey = "satellite")).isTrue()
        assertThat(BlankMapProbe.offlineUnrendered(online = false, renderedStyleKey = "satellite", currentStyleKey = "satellite")).isFalse()
        assertThat(BlankMapProbe.offlineUnrendered(online = false, renderedStyleKey = null, currentStyleKey = "topo")).isTrue()
        assertThat(BlankMapProbe.offlineUnrendered(online = true, renderedStyleKey = null, currentStyleKey = "topo")).isFalse()
    }
}
