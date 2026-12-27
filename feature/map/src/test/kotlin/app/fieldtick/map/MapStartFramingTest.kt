package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapStartFramingTest {
    private val here = LatLon(50.37, 12.85)
    private val track = listOf(LatLon(50.370, 12.850), LatLon(50.372, 12.853), LatLon(50.375, 12.858))

    @Test
    fun `a fix alone zooms to walking scale not the world view`() {
        val f = MapStartFraming.decide(null, here, emptyList())
        assertThat(f).isEqualTo(StartFraming.ZoomToFix(here, MapStartFraming.FIX_ZOOM))
        assertThat(MapStartFraming.FIX_ZOOM).isAtLeast(14.0)
        assertThat(MapStartFraming.FIX_ZOOM).isAtMost(16.0)
    }

    @Test
    fun `a session track is fitted even when a fix exists`() {
        val f = MapStartFraming.decide(null, here, track) as StartFraming.FitTrack
        assertThat(f.bounds.south).isWithin(1e-9).of(50.370)
        assertThat(f.bounds.north).isWithin(1e-9).of(50.375)
        assertThat(f.bounds.west).isWithin(1e-9).of(12.850)
        assertThat(f.bounds.east).isWithin(1e-9).of(12.858)
    }

    @Test
    fun `a remembered camera wins over a fix and a track`() {
        val saved = SavedCamera(49.9, 13.1, 12.0, 30.0, follow = true)
        assertThat(MapStartFraming.decide(saved, here, track)).isEqualTo(StartFraming.Restore(saved))
    }

    @Test
    fun `a remembered world view is not restored when something better is known`() {
        val world = SavedCamera(49.3, 17.0, 6.5)
        assertThat(MapStartFraming.decide(world, here, emptyList())).isInstanceOf(StartFraming.ZoomToFix::class.java)
        assertThat(MapStartFraming.decide(world, null, track)).isInstanceOf(StartFraming.FitTrack::class.java)
        assertThat(MapStartFraming.decide(world, null, emptyList())).isEqualTo(StartFraming.Wait)
    }

    @Test
    fun `nothing known waits and a single point is not a track`() {
        assertThat(MapStartFraming.decide(null, null, emptyList())).isEqualTo(StartFraming.Wait)
        assertThat(MapStartFraming.trackBounds(listOf(here))).isNull()
        assertThat(MapStartFraming.decide(null, null, listOf(here))).isEqualTo(StartFraming.Wait)
    }

    @Test
    fun `invalid saved cameras are ignored`() {
        assertThat(SavedCamera(95.0, 13.0, 12.0).isValid).isFalse()
        assertThat(SavedCamera(49.0, 13.0, Double.NaN).isValid).isFalse()
        assertThat(MapStartFraming.decide(SavedCamera(95.0, 13.0, 12.0), null, emptyList())).isEqualTo(StartFraming.Wait)
    }

    @Test
    fun `store keeps the last camera in memory and refuses garbage`() {
        val store = MapCameraStore(null)
        assertThat(store.last).isNull()
        val cam = SavedCamera(50.0, 13.0, 15.0, 10.0, follow = true)
        store.save(cam)
        assertThat(store.last).isEqualTo(cam)
        store.save(SavedCamera(Double.NaN, 13.0, 15.0))
        assertThat(store.last).isEqualTo(cam)
        store.clear()
        assertThat(store.last).isNull()
    }
}
