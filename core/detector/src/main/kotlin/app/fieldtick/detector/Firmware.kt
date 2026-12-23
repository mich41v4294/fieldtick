package app.fieldtick.detector

import kotlinx.coroutines.flow.Flow

/**
 * Read-only firmware facts every driver can report ([Capability.FIRMWARE_INFO]).
 * Serials are in [DetectorIdentity] and never part of share images.
 */
data class FirmwareInfo(
    val components: List<FirmwareComponent>,
    /** Model/hardware facts (product name, hardware revision …), stable key → value. */
    val details: List<DiagnosticEntry> = emptyList(),
    /** How this detector's firmware is updated. */
    val updatePath: FirmwareUpdatePath = FirmwareUpdatePath.Unknown,
    /** Comparison with the bundled latest-known table; null if the model isn't in it. */
    val status: FirmwareStatus? = null,
)

/** How firmware gets onto the device. */
sealed interface FirmwareUpdatePath {
    /** Only the vendor's own app can update (RadiaCode). [bluetoothPossible] null = unknown. */
    data class VendorApp(
        val androidPackage: String,
        val fallbackUrls: List<String>,
        val bluetoothPossible: Boolean?,
        /** Shown before the hand-off. Stable ids, localised by the UI. */
        val precautions: List<String>,
    ) : FirmwareUpdatePath
    /** In-app via [DetectorConnection.firmwareManager] (none yet). */
    data object InApp : FirmwareUpdatePath
    data object NotUpdatable : FirmwareUpdatePath
    data object Unknown : FirmwareUpdatePath
}

/** Informational comparison with the bundled table. Never phrase as certain ("may be available"). */
data class FirmwareStatus(
    val installed: String,
    val latestKnown: String?,
    val newerMayBeAvailable: Boolean,
    /** Known problems of the installed version (stable ids, e.g. "dose_calculation_bug"). */
    val advisories: List<String> = emptyList(),
    /** Below the driver's minimum: the app can't talk to it properly. */
    val unsupported: Boolean = false,
    /** Where users can read release notes (a link, never scraped). */
    val changelogUrl: String? = null,
)

// ---------------------------------------------------------------------------------------------
// In-app firmware update: API only. No driver implements it. RadiaCode and Raysid never will
// (undocumented protocols, vendor-only images; see docs/firmware/RADIACODE_FIRMWARE.md). A future
// driver whose spec documents an update protocol (e.g. Nordic DFU, mcumgr/SMP) may, behind
// [FirmwareUpdateGuard].
// ---------------------------------------------------------------------------------------------

/** Where an image came from. FieldTick never bundles or downloads vendor images. */
enum class FirmwareImageSource { USER_FILE, VENDOR_DOCUMENTED_URL }

enum class SignatureStatus { VERIFIED, NOT_SIGNED, INVALID, UNKNOWN }

/** A firmware image the user picked, with what could be checked about it. */
class FirmwareImage(
    val vendor: String,
    val model: String,
    val hardwareRevisions: Set<String>,
    val version: String,
    val buildDate: String?,
    val sizeBytes: Long,
    /** Hex digest of the image file. */
    val sha256: String,
    val signature: SignatureStatus,
    val source: FirmwareImageSource,
    /** Reads the image bytes (lazily; images may be large). */
    val bytes: suspend () -> ByteArray,
)

/** Stages in order. Cancelling is allowed only while [cancellable] (before the point of no return). */
enum class FirmwareUpdateStage(val cancellable: Boolean) {
    VALIDATE(true),
    ENTER_BOOTLOADER(true),
    /** Point of no return: from here on the old firmware is gone. */
    ERASE(false),
    WRITE(false),
    VERIFY(false),
    REBOOT(false),
    CONFIRM_VERSION(false),
}

data class FirmwareUpdateProgress(
    val stage: FirmwareUpdateStage,
    /** 0..1 within the stage, null = indeterminate. */
    val fraction: Double?,
    val message: String = "",
)

data class CompatibilityReport(
    val compatible: Boolean,
    val isDowngrade: Boolean,
    val problems: List<String>,
)

sealed interface RecoveryResult {
    data object Recovered : RecoveryResult
    /** Human steps (stable ids or text) when the app can't recover by itself. */
    data class ManualStepsRequired(val steps: List<String>) : RecoveryResult
}

/**
 * In-app firmware management for drivers whose protocol documents updating
 * ([Capability.FIRMWARE_UPDATE]). Implementations must:
 * - accept only user-supplied images that pass [checkCompatibility] (model, hardware revision,
 *   size, checksum/signature);
 * - honour [FirmwareUpdateStage.cancellable]: cancelling [update]'s flow after the point of no return
 *   must *not* abort the transfer mid-erase/-write (the caller runs it in a foreground service);
 * - re-read and confirm the version at the end ([FirmwareUpdateStage.CONFIRM_VERSION]);
 * - offer [recover] for a device left in its boot loader.
 * Callers must pass every [FirmwareUpdateGuard] check before calling [update].
 */
interface FirmwareManager {
    suspend fun currentVersions(): List<FirmwareComponent>
    suspend fun checkCompatibility(image: FirmwareImage): CompatibilityReport
    /** Cold flow; collecting starts the update. Completes after CONFIRM_VERSION, or fails. */
    fun update(image: FirmwareImage): Flow<FirmwareUpdateProgress>
    suspend fun recover(): RecoveryResult
}

/**
 * Pre-flight checklist for any in-app firmware update. Every item must pass (downgrades need an
 * extra confirmation); the UI shows the failed items verbatim. Pure logic, unit-tested.
 */
object FirmwareUpdateGuard {
    enum class Check {
        IMAGE_FROM_USER,
        MODEL_MATCHES,
        HARDWARE_REVISION_MATCHES,
        SIZE_PLAUSIBLE,
        CHECKSUM_OK,
        SIGNATURE_OK,
        /** The driver's own [FirmwareManager.checkCompatibility] passed. */
        DRIVER_COMPATIBILITY_OK,
        NOT_KNOWN_BAD,
        TESTED_VERSION,
        DOWNGRADE_CONFIRMED,
        DEVICE_BATTERY_OK,
        PHONE_BATTERY_OK,
        NO_OTHER_CLIENT,
        FOREGROUND_SERVICE_AND_WAKELOCK,
        POINT_OF_NO_RETURN_CONFIRMED,
    }

    enum class VersionVerdict { TESTED, UNTESTED, KNOWN_BAD }

    data class Inputs(
        val image: FirmwareImage,
        val identity: DetectorIdentity,
        val compatibility: CompatibilityReport,
        val expectedSha256: String?,
        val maxImageBytes: Long,
        val versionVerdict: VersionVerdict,
        val untestedConfirmed: Boolean,
        val downgradeConfirmed: Boolean,
        val deviceBatteryPct: Int?,
        val phoneBatteryPct: Int?,
        val phoneCharging: Boolean,
        val otherClientConnected: Boolean?,
        val inForegroundServiceWithWakeLock: Boolean,
        val pointOfNoReturnConfirmed: Boolean,
        val minDeviceBatteryPct: Int = 50,
        val minPhoneBatteryPct: Int = 30,
    )

    /** Failed checks; empty = go. */
    fun failures(i: Inputs): List<Check> = buildList {
        if (i.image.source != FirmwareImageSource.USER_FILE && i.image.source != FirmwareImageSource.VENDOR_DOCUMENTED_URL) add(Check.IMAGE_FROM_USER)
        if (!i.image.model.equals(i.identity.model, ignoreCase = true)) add(Check.MODEL_MATCHES)
        val hw = i.identity.hardwareRevision
        if (i.image.hardwareRevisions.isNotEmpty() && (hw == null || hw !in i.image.hardwareRevisions)) add(Check.HARDWARE_REVISION_MATCHES)
        if (i.image.sizeBytes <= 0 || i.image.sizeBytes > i.maxImageBytes) add(Check.SIZE_PLAUSIBLE)
        if (i.expectedSha256 != null && !i.expectedSha256.equals(i.image.sha256, ignoreCase = true)) add(Check.CHECKSUM_OK)
        if (i.image.signature == SignatureStatus.INVALID || i.image.signature == SignatureStatus.UNKNOWN) add(Check.SIGNATURE_OK)
        if (!i.compatibility.compatible) add(Check.DRIVER_COMPATIBILITY_OK)
        if (i.versionVerdict == VersionVerdict.KNOWN_BAD) add(Check.NOT_KNOWN_BAD)
        if (i.versionVerdict == VersionVerdict.UNTESTED && !i.untestedConfirmed) add(Check.TESTED_VERSION)
        if (i.compatibility.isDowngrade && !i.downgradeConfirmed) add(Check.DOWNGRADE_CONFIRMED)
        if ((i.deviceBatteryPct ?: -1) < i.minDeviceBatteryPct) add(Check.DEVICE_BATTERY_OK)
        if (!i.phoneCharging && (i.phoneBatteryPct ?: -1) < i.minPhoneBatteryPct) add(Check.PHONE_BATTERY_OK)
        if (i.otherClientConnected != false) add(Check.NO_OTHER_CLIENT)
        if (!i.inForegroundServiceWithWakeLock) add(Check.FOREGROUND_SERVICE_AND_WAKELOCK)
        if (!i.pointOfNoReturnConfirmed) add(Check.POINT_OF_NO_RETURN_CONFIRMED)
    }.distinct()
}

/** Bundled, hand-maintained "latest known firmware" entry (version numbers only; updated per release). */
data class KnownFirmware(val model: String, val version: String, val build: String?)

/**
 * Compares versions like "4.15" / "4.9" numerically (missing parts = 0). Non-numeric parts compare
 * as strings. Returns <0, 0, >0.
 */
fun compareVersions(a: String, b: String): Int {
    val pa = a.trim().split('.', '-', ' ')
    val pb = b.trim().split('.', '-', ' ')
    for (k in 0 until maxOf(pa.size, pb.size)) {
        val x = pa.getOrNull(k) ?: "0"
        val y = pb.getOrNull(k) ?: "0"
        val xi = x.toIntOrNull()
        val yi = y.toIntOrNull()
        val c = if (xi != null && yi != null) xi.compareTo(yi) else x.compareTo(y)
        if (c != 0) return c
    }
    return 0
}

/** Stable ids of hand-off precautions and advisories (localised by the UI). */
object FirmwareTexts {
    const val PRECAUTION_CHARGED = "charged_or_powered"
    const val PRECAUTION_PHONE_NEARBY = "phone_nearby"
    const val PRECAUTION_DO_NOT_INTERRUPT = "do_not_interrupt"
    const val PRECAUTION_USB_OTG = "usb_otg_old_bootloader"
    const val PRECAUTION_NOTE_SETTINGS = "note_settings_first"
    const val ADVISORY_DOSE_FIX = "dose_calculation_fix"
    const val ADVISORY_UNSUPPORTED = "below_minimum"
}

/**
 * Informational firmware status from a bundled table. [advisories]: (versions below X, advisory id).
 * Returns null when the model isn't in the table and no advisory applies.
 */
fun evaluateFirmware(
    model: String,
    installed: String,
    table: List<KnownFirmware>,
    minSupported: String?,
    advisories: List<Pair<String, String>>,
    changelogUrl: String?,
): FirmwareStatus {
    val known = table.filter { model.startsWith(it.model, ignoreCase = true) }.maxByOrNull { it.model.length }
    val unsupported = minSupported != null && compareVersions(installed, minSupported) < 0
    val notes = advisories.filter { (below, _) -> compareVersions(installed, below) < 0 }.map { it.second } +
        listOfNotNull(FirmwareTexts.ADVISORY_UNSUPPORTED.takeIf { unsupported })
    return FirmwareStatus(
        installed = installed,
        latestKnown = known?.version,
        newerMayBeAvailable = known != null && compareVersions(installed, known.version) < 0,
        advisories = notes,
        unsupported = unsupported,
        changelogUrl = changelogUrl,
    )
}
