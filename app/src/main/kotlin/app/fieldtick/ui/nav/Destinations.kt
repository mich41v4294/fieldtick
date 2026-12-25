package app.fieldtick.ui.nav

import androidx.navigation3.runtime.NavKey
import app.fieldtick.settings.SettingsDestination
import kotlinx.serialization.Serializable

/** The five top-level destinations of the navigation suite (bottom bar / rail), in display order. */
enum class Tab { LIVE, MAP, RECORDS, SPECTRUM, SETTINGS }

/**
 * Every screen of the phone app. Serializable so the back stacks survive configuration changes and
 * process death (`rememberNavBackStack`). Ids are database ids.
 */
sealed interface Route : NavKey {
    // ---- tab roots -----------------------------------------------------------------------------
    @Serializable data object Live : Route
    @Serializable data object Map : Route
    /** The Records destination: Sessions / Rocks / Finds peer tabs on one stack (see `RecordsTab`). */
    @Serializable data object Records : Route
    @Serializable data object Spectrum : Route
    @Serializable data object Settings : Route

    // ---- records detail (pushed on the Records stack) ------------------------------------------
    @Serializable data class SessionDetail(val sessionId: Long) : Route
    @Serializable data class FindDetail(val findId: Long) : Route
    /** Guided standard rock measurement (FieldTick Rock Protocol). */
    @Serializable data object RockWizard : Route
    /** Guided standard rock measurement linked to an existing find. */
    @Serializable data class FindRockMeasurement(val findId: Long) : Route
    /** "How to measure a rock"; [canStart] shows the start button (not when opened from the wizard). */
    @Serializable data class RockHelp(val canStart: Boolean = true) : Route
    @Serializable data class SpectrumSnapshot(val snapshotId: Long) : Route
    @Serializable data object SpectrumList : Route

    // ---- map -------------------------------------------------------------------------------------
    @Serializable data object OfflineMaps : Route

    // ---- settings area ---------------------------------------------------------------------------
    /** A settings section other than ROOT/DEVICE/DIAGNOSTICS/PERMISSIONS/ABOUT (those have own routes). */
    @Serializable data class SettingsSection(val destination: SettingsDestination) : Route
    @Serializable data object Device : Route
    @Serializable data object Integrations : Route
    /** WP-G audio-input pulse counter / sound-card MCA setup screen. */
    @Serializable data object AudioInputSetup : Route
    /** Detector details: identity, firmware (vendor-app hand-off), diagnostics, registers. */
    @Serializable data object DetectorDetails : Route
    @Serializable data object Diagnostics : Route
    @Serializable data object Permissions : Route
    @Serializable data object About : Route
    @Serializable data object Safety : Route
    /** Developer: raw engine state and the Phase-0 controls. */
    @Serializable data object Debug : Route
    /** Universal guided detector addition and developer report. */
    @Serializable data object DetectorGuide : Route
    /** Share / Open-With Import Hub. */
    @Serializable data object ImportHub : Route
}

val Tab.root: Route
    get() = when (this) {
        Tab.LIVE -> Route.Live
        Tab.MAP -> Route.Map
        Tab.RECORDS -> Route.Records
        Tab.SPECTRUM -> Route.Spectrum
        Tab.SETTINGS -> Route.Settings
    }

/** Maps a settings-area destination to its route (ROOT = the Settings tab root). */
fun SettingsDestination.toRoute(): Route = when (this) {
    SettingsDestination.ROOT -> Route.Settings
    SettingsDestination.DEVICE -> Route.Device
    SettingsDestination.INTEGRATIONS -> Route.Integrations
    SettingsDestination.DIAGNOSTICS -> Route.Diagnostics
    SettingsDestination.PERMISSIONS -> Route.Permissions
    SettingsDestination.ABOUT -> Route.About
    else -> Route.SettingsSection(this)
}
