package app.fieldtick.ui.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LayerAreasStateTest {
    private fun row(
        importAreas: Boolean = true, showAreas: Boolean = true, loaded: LoadedAreas? = null,
        progress: Float? = null, failed: Boolean = false, requested: Boolean = false,
    ) = areasRow(importAreas, showAreas, loaded, progress, failed, requested)

    @Test
    fun layerWithAreasGetsASwitchThatFollowsTheStoredChoice() {
        assertThat(row(loaded = LoadedAreas(12, true))).isEqualTo(AreasRow.Switch(true, 12))
        assertThat(row(showAreas = false, loaded = LoadedAreas(12, true))).isEqualTo(AreasRow.Switch(false, 12))
    }

    @Test
    fun layerWithoutAreasOrNotLoadedShowsNothing() {
        assertThat(row(loaded = LoadedAreas(0, true))).isEqualTo(AreasRow.None)
        assertThat(row(loaded = null)).isEqualTo(AreasRow.None)
    }

    @Test
    fun layerImportedWithoutAreasOffersTheImport() {
        assertThat(row(importAreas = false, loaded = LoadedAreas(0, false))).isEqualTo(AreasRow.OfferImport)
        assertThat(row(importAreas = false)).isEqualTo(AreasRow.OfferImport)
    }

    @Test
    fun requestedImportReportsProgressThenTheOutcome() {
        // The option is already on but the loader still reports the old (areas off) load: not an answer yet.
        assertThat(row(loaded = LoadedAreas(0, false), requested = true)).isEqualTo(AreasRow.Importing(null))
        assertThat(row(loaded = null, progress = 0.4f, requested = true)).isEqualTo(AreasRow.Importing(0.4f))
        assertThat(row(loaded = LoadedAreas(5, true), progress = 0.9f, requested = true)).isEqualTo(AreasRow.Importing(0.9f))
        assertThat(row(loaded = LoadedAreas(5, true), requested = true)).isEqualTo(AreasRow.Switch(true, 5))
        assertThat(row(loaded = LoadedAreas(0, true), requested = true)).isEqualTo(AreasRow.NoAreas)
        assertThat(row(requested = true, failed = true)).isEqualTo(AreasRow.Failed)
    }

    @Test
    fun staleLoadIsNeverTrusted() {
        // Loaded with areas off, option now on: no switch from the stale count.
        assertThat(row(loaded = LoadedAreas(7, false))).isEqualTo(AreasRow.None)
    }
}
