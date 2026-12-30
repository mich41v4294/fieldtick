package app.fieldtick.sessions.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrackExtentTest {
    @Test fun `no points, one point and a fixed position are not a track`() {
        assertThat(trackHasExtent(emptyList())).isFalse()
        assertThat(trackHasExtent(listOf(50.0 to 14.0))).isFalse()
        assertThat(trackHasExtent(List(20) { 50.0 to 14.0 })).isFalse()
    }

    @Test fun `a walk of a few tens of metres is a track`() {
        assertThat(trackHasExtent(listOf(50.0 to 14.0, 50.0003 to 14.0))).isTrue()
        assertThat(trackHasExtent(listOf(50.0 to 14.0, 50.0 to 14.0004))).isTrue()
    }
}
