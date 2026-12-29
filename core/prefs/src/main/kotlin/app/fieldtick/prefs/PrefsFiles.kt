package app.fieldtick.prefs

/** The name of one `SharedPreferences` file. The names are the on-disk file names: never rename one (existing installs keep their data). */
@JvmInline
value class PrefsFile(val name: String)

/**
 * Every `SharedPreferences` file FieldTick uses, in one place. Keys stay next to the class that owns them
 * (a file shared by two classes, such as `watch_prefs`, shares the key constants of the owner). All of these live in app-private storage and are excluded from
 * Android backup and device transfer (`backup_rules.xml` / `data_extraction_rules.xml` exclude the whole `sharedpref`
 * domain), so a name here needs no backup rule. DataStore settings files are not listed (see `PrefsDataStores`).
 */
object PrefsFiles {
    // --- core and feature modules ---
    val DRIVE = PrefsFile("fieldtick_drive")
    val MAP_CAMERA = PrefsFile("map_camera")

    /** One file per community source: `<sourceId>_layer` (`zhava_layer` is the file the Žhavá layer has always used). */
    fun communityLayer(sourceId: String) = PrefsFile("${sourceId}_layer")

    // --- watch app ---
    /** Watch settings and, in sideload builds, the pending watch-APK install status. */
    val WATCH_PREFS = PrefsFile("watch_prefs")
    val WATCH_SURFACES = PrefsFile("surfaces")
    val WATCH_TILE_CLICKS = PrefsFile("tile_clicks")

    // --- phone app (migrated in a later change; listed so the names live in one place) ---
    val DEVICE = PrefsFile("device")
    val DEVICE_DISPLAY = PrefsFile("device_display")
    val HANDOFF = PrefsFile("handoff")
    val KNOWN_DETECTORS = PrefsFile("known_detectors")
    val RECORDS_UI = PrefsFile("records_ui")
    val TRIP_SHARE = PrefsFile("trip_share")
    val GROUP_PAST = PrefsFile("group_past")
    val GROUP_FIND_NOTIFIED = PrefsFile("group_find_notified")
    val GROUP_OUTING_OFFERS = PrefsFile("group_outing_offers")
    val GROUP_MAP = PrefsFile("group_map")
    val LOCATION_SHARE = PrefsFile("location_share")
    val JIT_PERMISSIONS = PrefsFile("jit_permissions")
    val PERMISSIONS_ASKED = PrefsFile("permissions_asked")
    val SWEEP_PROPOSALS = PrefsFile("sweep_proposals")
    val SWEEP_PASSED_LANES = PrefsFile("sweep_passed_lanes")
    val MAP_SEARCH = PrefsFile("map_search")
    val DOSE_LOG_NOTIFIED = PrefsFile("dose_log_notified")
    val WIDGET_STATE = PrefsFile("widget_state")
    val BROTHER_PRINTERS = PrefsFile("fieldtick_brother_printers")
    val WEAR_BRIDGE = PrefsFile("fieldtick_wear_bridge")
    val WATCH_ADB_IDENTITY = PrefsFile("watch_adb_identity")

    /** Fixed-name files (everything except the per-source community layers). */
    val ALL: List<PrefsFile> = listOf(
        DRIVE, MAP_CAMERA, WATCH_PREFS, WATCH_SURFACES, WATCH_TILE_CLICKS, DEVICE, DEVICE_DISPLAY, HANDOFF, KNOWN_DETECTORS,
        RECORDS_UI, TRIP_SHARE, GROUP_PAST, GROUP_FIND_NOTIFIED, GROUP_OUTING_OFFERS, GROUP_MAP, LOCATION_SHARE, JIT_PERMISSIONS,
        PERMISSIONS_ASKED, SWEEP_PROPOSALS, SWEEP_PASSED_LANES, MAP_SEARCH, DOSE_LOG_NOTIFIED, WIDGET_STATE, BROTHER_PRINTERS,
        WEAR_BRIDGE, WATCH_ADB_IDENTITY,
    )
}
