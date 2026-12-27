package app.fieldtick.qr.label

/**
 * Which details a label shows next to the QR code. The QR code itself is always there (when it fits); the label ID is
 * always printed when it does not. [location] is OFF by default: labels travel with the samples and a coordinate on a
 * label tells everyone who holds the rock where it came from.
 */
data class LabelFields(
    val id: Boolean = true,
    val name: Boolean = true,
    val person: Boolean = false,
    /** Date and time of the find. */
    val time: Boolean = true,
    val location: Boolean = false,
    /** Main radiation chain / likely source from the find's spectrum (indicative), when it has one. */
    val chain: Boolean = false,
    val dose: Boolean = true,
    val note: Boolean = false,
) {
    /** Stable bit mask for storing the choice (one bit per field, in declaration order). */
    fun toMask(): Int = listOf(id, name, person, time, location, chain, dose, note).foldIndexed(0) { i, acc, on -> if (on) acc or (1 shl i) else acc }

    companion object {
        val DEFAULT = LabelFields()

        fun fromMask(mask: Int): LabelFields = LabelFields(
            id = mask and 1 != 0, name = mask and 2 != 0, person = mask and 4 != 0, time = mask and 8 != 0,
            location = mask and 16 != 0, chain = mask and 32 != 0, dose = mask and 64 != 0, note = mask and 128 != 0,
        )
    }
}
