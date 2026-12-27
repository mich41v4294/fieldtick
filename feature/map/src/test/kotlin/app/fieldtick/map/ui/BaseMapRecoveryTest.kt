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
}
