package app.fieldtick.prefs

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PrefsFilesTest {
    @Test fun `file names are unique and plain`() {
        val names = PrefsFiles.ALL.map { it.name }
        assertThat(names).containsNoDuplicates()
        assertThat(names).containsNoneIn(listOf(""))
        names.forEach { assertThat(it).matches("[a-z0-9_]+") }
    }

    @Test fun `on-disk names that existing installs use do not change`() {
        // Renaming one silently drops the user's data: change this list only together with a migration.
        assertThat(PrefsFiles.ALL.map { it.name }).containsAtLeast(
            "fieldtick_drive", "map_camera", "watch_prefs", "surfaces", "tile_clicks", "device", "device_display", "handoff",
            "known_detectors", "records_ui", "trip_share", "group_past", "group_find_notified", "group_outing_offers", "group_map",
            "location_share", "jit_permissions", "permissions_asked", "sweep_proposals", "sweep_passed_lanes", "map_search",
            "dose_log_notified", "widget_state", "fieldtick_brother_printers", "fieldtick_wear_bridge", "watch_adb_identity",
        )
        assertThat(PrefsFiles.communityLayer("zhava").name).isEqualTo("zhava_layer")
    }
}
