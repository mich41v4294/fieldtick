package app.fieldtick.ui.location

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import app.fieldtick.export.CoordinateBlur
import app.fieldtick.geo.Coordinates
import app.fieldtick.geosearch.CoordinateStyle
import app.fieldtick.geosearch.LocationLinks
import app.fieldtick.model.SharingConfig

/** How sensitive the place being shared is. */
enum class LocationPrivacy {
    /** A map point, waypoint, search result, session start/end, received location: the user's own choice, shared as it is. */
    OPEN,

    /** A find marked Public: the sharing blur of Settings applies by default. */
    FIND_PUBLIC,

    /** A find that is Private or Group: exact by default, and the user is asked, because the place may be a secret. */
    FIND_PRIVATE,
}

/** "Share location" for one place. [label] is a name for the place (find name, waypoint name) or null. */
data class ShareLocationRequest(
    val lat: Double,
    val lon: Double,
    val label: String? = null,
    val privacy: LocationPrivacy = LocationPrivacy.OPEN,
)

/** The coordinates that actually leave the app; [radiusM] is 0 for exact ones. */
data class SharedPoint(val lat: Double, val lon: Double, val radiusM: Int, val decimals: Int)

/** Which coordinates a share may carry. Pure, so the privacy rules are unit tested. */
object LocationSharePolicy {
    /** Finds ask exact-or-approximate; every other place is shared as it is. */
    fun asksPrecision(privacy: LocationPrivacy): Boolean = privacy != LocationPrivacy.OPEN

    /** Preselected choice: Public finds follow the blur setting, Private/Group finds start exact. */
    fun defaultExact(privacy: LocationPrivacy): Boolean = privacy != LocationPrivacy.FIND_PUBLIC

    /**
     * The blur an approximate share uses: the Settings blur, never finer than [SharingConfig.MIN_PUBLISH_BLUR_M]
     * (same rule as every publish path, see [SharingConfig.publishBlur]).
     */
    fun approximateMeters(settingBlurM: Int): Int = SharingConfig.publishBlur(settingBlurM, exactConfirmed = false)

    /** [exact] is only honoured for a request that asks (an OPEN place is always exact). */
    fun resolve(request: ShareLocationRequest, exact: Boolean, settingBlurM: Int): SharedPoint {
        // No real position (NaN, out of range, the 0,0 "no fix" value): nothing to blur, and CoordinateBlur rejects it.
        if (!asksPrecision(request.privacy) || exact || !Coordinates.isUsable(request.lat, request.lon)) return SharedPoint(request.lat, request.lon, 0, 6)
        val b = CoordinateBlur.blur(request.lat, request.lon, approximateMeters(settingBlurM))
        return SharedPoint(b.lat, b.lon, b.radiusM, b.decimals)
    }
}

/** The intents behind the rows of the share sheet. Every function returns false when no app could take the intent. */
class LocationShareActions(private val context: Context) {
    private val pm: PackageManager get() = context.packageManager

    fun isInstalled(pkg: String): Boolean = try {
        pm.getPackageInfo(pkg, 0); true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** Whether anything on the phone answers `google.navigation:` (Google Maps, Mapy.cz, ...). */
    fun canNavigate(): Boolean = pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(LocationLinks.googleNavigationUri(0.0, 0.0))), 0).isNotEmpty()

    fun openGoogleMaps(p: SharedPoint): Boolean {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(LocationLinks.googleMapsUrl(p.lat, p.lon)))
        if (isInstalled(GOOGLE_MAPS)) i.setPackage(GOOGLE_MAPS)
        return start(i)
    }

    fun navigate(p: SharedPoint): Boolean = start(Intent(Intent.ACTION_VIEW, Uri.parse(LocationLinks.googleNavigationUri(p.lat, p.lon))))

    /** The Mapy.cz app by its documented `geo:` intent; without the app, the documented mapy.com URL (browser). */
    fun openMapy(p: SharedPoint, label: String?): Boolean {
        if (isInstalled(MAPY_CZ)) {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(LocationLinks.geoUri(p.lat, p.lon, label))).setPackage(MAPY_CZ)
            if (start(i)) return true
        }
        return start(Intent(Intent.ACTION_VIEW, Uri.parse(LocationLinks.mapyUrl(p.lat, p.lon))))
    }

    /** The `geo:` chooser: every map app, GeoShare, OsmAnd, Organic Maps. FieldTick itself is left out of the list. */
    fun openAnyMap(p: SharedPoint, label: String?): Boolean {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(LocationLinks.geoUri(p.lat, p.lon, label)))
        return start(chooser(view, null))
    }

    fun shareText(p: SharedPoint, label: String?, style: CoordinateStyle): Boolean {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, LocationLinks.shareText(p.lat, p.lon, label, style, p.decimals.coerceIn(2, 6)))
        label?.takeIf { it.isNotBlank() }?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
        return start(chooser(send, null))
    }

    fun copy(p: SharedPoint, style: CoordinateStyle): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("coordinates", LocationLinks.coordinates(p.lat, p.lon, style, p.decimals.coerceIn(2, 6))))
        return true
    }

    private fun chooser(intent: Intent, title: CharSequence?): Intent = app.fieldtick.ui.share.ShareChooser.create(context, intent, title)

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** The format used last time (a remembered choice of the sheet, not a setting). */
    fun lastStyle(): CoordinateStyle = prefs().getString(KEY_STYLE)?.let { runCatching { CoordinateStyle.valueOf(it) }.getOrNull() } ?: CoordinateStyle.DECIMAL

    fun rememberStyle(style: CoordinateStyle) {
        prefs().edit { putString(KEY_STYLE, style.name) }
    }

    private fun prefs() = SharedPreferencesKeyValueStore.open(context, PrefsFiles.LOCATION_SHARE)

    companion object {
        const val GOOGLE_MAPS = "com.google.android.apps.maps"
        const val MAPY_CZ = "cz.seznam.mapy"
        private const val KEY_STYLE = "style"
    }
}
