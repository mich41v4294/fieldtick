package app.fieldtick.sessions.model

import androidx.compose.runtime.Immutable

/** What the user chose in the "Share trip" sheet. */
@Immutable
data class TripShareOptions(
    val title: String,
    /** Optional display name shown to the people the trip is shared with; blank = anonymous. */
    val author: String = "",
    /** Off by default: photos make the file much larger (they are downscaled and their camera data removed). */
    val includePhotos: Boolean = false,
    val includeSpectra: Boolean = true,
    /** Off by default: a spoken note can say more than the written one. Ignored with rounded positions. */
    val includeVoiceNotes: Boolean = false,
    /** 0 = exact positions (default, for friends); [TripShareOptions.ROUNDED_METERS] = rounded grid for wider sharing. */
    val roundMeters: Int = 0,
    /** Add the other members' tracks and finds of the group outing the session belongs to (friends only, by display name). */
    val includeGroup: Boolean = false,
    /** Add the saved survey areas the walks were made in (positions follow [roundMeters]); the file says how many. */
    val includeAreas: Boolean = true,
    /** Off by default: finds set to Private (only me) stay out of the file; Group and Shareable finds are included. */
    val includePrivateFinds: Boolean = false,
    val target: ExportTarget = ExportTarget.SHARE,
    /** The user typed a name of their own: the file name carries it. Otherwise the file is `FieldTick-trip-<date>-<time>`. */
    val customTitle: Boolean = false,
    /** "Trim start and end": the part of each walk the user cut off with the slider stays out of the file (and its finds). */
    val trim: app.fieldtick.export.ShareTrim = app.fieldtick.export.ShareTrim.OFF,
) {
    companion object {
        const val ROUNDED_METERS = 100

        /** The levels of Settings > Sharing (`0` = exact). */
        val BLUR_CHOICES: List<Int> = app.fieldtick.model.SharingConfig.BLUR_CHOICES

        /** The sheet's level for a Settings value (a stored value outside the list snaps to the closest). */
        fun nearestBlur(meters: Int): Int = BLUR_CHOICES.minBy { kotlin.math.abs(it - meters.coerceAtLeast(0)) }
    }
}

