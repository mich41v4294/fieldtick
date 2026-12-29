package app.fieldtick.ui.permissions

import android.os.Build

/**
 * Just-in-time runtime permissions. Every permission is asked at the moment its feature is first used, after a
 * short in-context explanation. This file is the pure logic (no Android types) so every state is unit tested;
 * [PermissionGate] drives one request and `rememberPermissionGate` wires it to the system dialog and a sheet.
 */
enum class JitFeature {
    /** Find and connect to the detector (Android "Nearby devices"). */
    BLUETOOTH,

    /** Position of the survey track, finds and the map. */
    LOCATION,

    /** The running-survey notification and alarms (Android 13+). */
    NOTIFICATIONS,

    /** Finding friends' phones in a group outing (Bluetooth + nearby Wi-Fi). */
    NEARBY,

    /** Audio-input detectors and voice notes. */
    MICROPHONE,

    /** Scanning sample labels and taking find photos. */
    CAMERA,
}

/** What the system and the app know about one feature's permissions. */
enum class PermissionStatus {
    GRANTED,

    /** Never asked in this installation (or the answer is not known). */
    NOT_ASKED,

    /** Denied, but the system dialog can still be shown. */
    DENIED,

    /** Denied with "don't ask again": only the system settings can grant it. */
    PERMANENTLY_DENIED,
}

/** Reads the permission state; implemented over Android by the gate host and by fakes in tests. */
interface PermissionProbe {
    fun granted(permission: String): Boolean

    /** The app has asked for [permission] before (remembered across restarts). */
    fun asked(permission: String): Boolean

    /** `shouldShowRequestPermissionRationale`: true after a plain denial, false before asking and after "don't ask again". */
    fun rationaleAllowed(permission: String): Boolean
}

object PermissionLogic {
    private const val LOCATION_FINE = "android.permission.ACCESS_FINE_LOCATION"
    private const val LOCATION_COARSE = "android.permission.ACCESS_COARSE_LOCATION"

    /** The runtime permissions behind [feature] on [sdk]; empty when the platform has no such permission. */
    fun permissions(feature: JitFeature, sdk: Int, nearby: (Int) -> List<String> = ::defaultNearby): List<String> = when (feature) {
        JitFeature.BLUETOOTH -> listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT")
        JitFeature.LOCATION -> listOf(LOCATION_FINE, LOCATION_COARSE)
        JitFeature.NOTIFICATIONS -> if (sdk >= Build.VERSION_CODES.TIRAMISU) listOf("android.permission.POST_NOTIFICATIONS") else emptyList()
        JitFeature.NEARBY -> nearby(sdk)
        JitFeature.MICROPHONE -> listOf("android.permission.RECORD_AUDIO")
        JitFeature.CAMERA -> listOf("android.permission.CAMERA")
    }

    /** Android 17: local network protection (apps targeting API 37); in the "Nearby devices" group but never granted implicitly. */
    const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    /**
     * What group mode asks for as "Nearby devices": Nearby's own permissions ([nearby]) plus, on API 37+, [ACCESS_LOCAL_NETWORK] for the
     * LAN transport (same Wi-Fi or a phone hotspot). Holding the rest of the group does not grant it; it must be requested, and the
     * shared group means the user sees one dialog (or none). Without it no LAN traffic passes and a hotspot finds nobody (design 13.3).
     * Revocation tracking keeps Nearby's own list, so an update does not report "Nearby devices was turned off" for a permission that
     * was simply never asked yet.
     */
    fun groupNearby(sdk: Int, nearby: (Int) -> List<String> = ::defaultNearby): List<String> =
        nearby(sdk) + if (sdk >= Build.VERSION_CODES.CINNAMON_BUN) listOf(ACCESS_LOCAL_NETWORK) else emptyList()

    private fun defaultNearby(sdk: Int): List<String> =
        listOf("android.permission.BLUETOOTH_ADVERTISE", "android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN") +
            if (sdk >= Build.VERSION_CODES.TIRAMISU) listOf("android.permission.NEARBY_WIFI_DEVICES") else listOf(LOCATION_FINE, LOCATION_COARSE)

    /** Location is satisfied by either precision; every other feature needs all of its permissions. */
    private fun satisfied(feature: JitFeature, perms: List<String>, probe: PermissionProbe): Boolean =
        if (feature == JitFeature.LOCATION) perms.any(probe::granted) else perms.all(probe::granted)

    fun status(feature: JitFeature, sdk: Int, probe: PermissionProbe, nearby: (Int) -> List<String> = ::defaultNearby): PermissionStatus {
        val perms = permissions(feature, sdk, nearby)
        if (perms.isEmpty() || satisfied(feature, perms, probe)) return PermissionStatus.GRANTED
        val missing = perms.filterNot(probe::granted)
        if (missing.none(probe::asked)) return PermissionStatus.NOT_ASKED
        // Asked before and the system would not explain it again: the dialog no longer appears.
        return if (missing.none(probe::rationaleAllowed)) PermissionStatus.PERMANENTLY_DENIED else PermissionStatus.DENIED
    }

    /** What to do to get [features] (see [Plan]). */
    fun plan(features: List<JitFeature>, sdk: Int, probe: PermissionProbe, nearby: (Int) -> List<String> = ::defaultNearby): Plan {
        val statuses = features.distinct().associateWith { status(it, sdk, probe, nearby) }
        val missing = statuses.filterValues { it != PermissionStatus.GRANTED }
        if (missing.isEmpty()) return Plan.Proceed
        val blocked = missing.filterValues { it == PermissionStatus.PERMANENTLY_DENIED }.keys.toList()
        val askable = missing.keys.filterNot { it in blocked }
        return if (askable.isEmpty()) Plan.OpenSettings(blocked) else Plan.Ask(askable, blocked)
    }

    /**
     * Which features to ask for before an action. Bluetooth is required whenever [needsBluetooth]. When it
     * [startsSurvey], notifications are offered once (never after a plain "no") and, with real hardware
     * (not [simulator]), location likewise. The simulator and non-Bluetooth detectors need no Bluetooth permission.
     */
    fun surveyFeatures(
        needsBluetooth: Boolean,
        simulator: Boolean,
        startsSurvey: Boolean,
        status: (JitFeature) -> PermissionStatus,
    ): List<JitFeature> = buildList {
        if (needsBluetooth) add(JitFeature.BLUETOOTH)
        if (startsSurvey) {
            if (status(JitFeature.NOTIFICATIONS) == PermissionStatus.NOT_ASKED) add(JitFeature.NOTIFICATIONS)
            if (!simulator && status(JitFeature.LOCATION) == PermissionStatus.NOT_ASKED) add(JitFeature.LOCATION)
        }
    }

    sealed interface Plan {
        /** Everything is already granted. */
        data object Proceed : Plan

        /** Explain [features], then show the system dialog; [blocked] ones can only be fixed in the settings. */
        data class Ask(val features: List<JitFeature>, val blocked: List<JitFeature>) : Plan

        /** Every missing feature was denied for good: explain and offer the settings page. */
        data class OpenSettings(val features: List<JitFeature>) : Plan
    }
}

/** How one request ended. A feature is in exactly one of the sets. */
data class PermissionOutcome(
    val granted: Set<JitFeature>,
    val denied: Set<JitFeature>,
    val blocked: Set<JitFeature>,
) {
    fun allGranted(): Boolean = denied.isEmpty() && blocked.isEmpty()
    fun has(feature: JitFeature): Boolean = feature in granted
}

/** Side effects of a request; the Compose host shows the sheet, launches the system dialog and opens the settings. */
interface PermissionUi {
    /** Shows the in-context explanation for [features] (and the [blocked] ones that need the settings). */
    fun explain(features: List<JitFeature>, blocked: List<JitFeature>, onContinue: () -> Unit, onNotNow: () -> Unit)

    /** Explains that [features] are off for good and offers the settings page. */
    fun explainBlocked(features: List<JitFeature>, onOpenSettings: () -> Unit, onNotNow: () -> Unit)

    fun launch(permissions: List<String>)
    fun openSettings()
    fun markAsked(permissions: Collection<String>)
}

/**
 * One just-in-time permission request at a time: [ask] checks the state, explains, asks, and reports the
 * [PermissionOutcome] exactly once. No system dialog is ever shown without [PermissionUi.explain] before it.
 */
class PermissionGate(
    private val sdk: Int,
    private val probe: PermissionProbe,
    private val ui: PermissionUi,
    private val nearby: (Int) -> List<String> = { PermissionLogic.permissions(JitFeature.NEARBY, it) },
) {
    private var pending: ((PermissionOutcome) -> Unit)? = null
    private var pendingFeatures: List<JitFeature> = emptyList()

    val busy: Boolean get() = pending != null

    fun ask(features: List<JitFeature>, onResult: (PermissionOutcome) -> Unit) {
        val wanted = features.distinct()
        when (val plan = PermissionLogic.plan(wanted, sdk, probe, nearby)) {
            PermissionLogic.Plan.Proceed -> onResult(PermissionOutcome(wanted.toSet(), emptySet(), emptySet()))
            is PermissionLogic.Plan.Ask -> {
                if (pending != null) return
                pending = onResult
                pendingFeatures = wanted
                ui.explain(
                    plan.features, plan.blocked,
                    onContinue = {
                        val perms = plan.features.flatMap { PermissionLogic.permissions(it, sdk, nearby) }.distinct()
                            .filterNot(probe::granted)
                        ui.markAsked(perms)
                        ui.launch(perms)
                    },
                    onNotNow = { finish() },
                )
            }
            is PermissionLogic.Plan.OpenSettings -> {
                if (pending != null) return
                pending = onResult
                pendingFeatures = wanted
                ui.explainBlocked(
                    plan.features,
                    onOpenSettings = { ui.openSettings(); finish() },
                    onNotNow = { finish() },
                )
            }
        }
    }

    /** The system dialog was answered (or could not be shown): re-read the state and report. */
    fun onSystemResult() {
        if (pending != null) finish()
    }

    private fun finish() {
        val done = pending ?: return
        val features = pendingFeatures
        pending = null
        pendingFeatures = emptyList()
        val granted = features.filter { PermissionLogic.status(it, sdk, probe, nearby) == PermissionStatus.GRANTED }.toSet()
        val blocked = features.filter { PermissionLogic.status(it, sdk, probe, nearby) == PermissionStatus.PERMANENTLY_DENIED }.toSet()
        done(PermissionOutcome(granted, features.toSet() - granted - blocked, blocked))
    }
}
