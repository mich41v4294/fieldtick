package app.fieldtick.model

/**
 * The roles of FieldTick's dark moss-green scheme that the phone (`FieldTickPalettes.dark`) and the watch (`WatchPalette`)
 * share, as plain ARGB ints so the watch app, which cannot use the phone's Compose Material 3 components, reads the very same
 * values. `BrandDarkPaletteTest` (designsystem) asserts the phone scheme still equals this table. Roles that exist only on
 * one platform (the watch's "dim" accents, its darker low surface) stay in that platform's own palette.
 */
object BrandDarkPalette {
    const val PRIMARY: Int = 0xFFA1D39A.toInt()
    const val ON_PRIMARY: Int = 0xFF0A390F.toInt()
    const val PRIMARY_CONTAINER: Int = 0xFF235024.toInt()
    const val ON_PRIMARY_CONTAINER: Int = 0xFFBCF0B4.toInt()
    const val SECONDARY: Int = 0xFFB9CCB4.toInt()
    const val ON_SECONDARY: Int = 0xFF253423.toInt()
    const val SECONDARY_CONTAINER: Int = 0xFF3A4B39.toInt()
    const val ON_SECONDARY_CONTAINER: Int = 0xFFD5E8CF.toInt()
    const val TERTIARY: Int = 0xFFA0CFD4.toInt()
    const val ON_TERTIARY: Int = 0xFF00363B.toInt()
    const val TERTIARY_CONTAINER: Int = 0xFF1F4D52.toInt()
    const val ON_TERTIARY_CONTAINER: Int = 0xFFBCEBF0.toInt()
    const val SURFACE_CONTAINER: Int = 0xFF1D211B.toInt()
    const val SURFACE_CONTAINER_HIGH: Int = 0xFF272B25.toInt()
    const val ON_SURFACE: Int = 0xFFE0E4DB.toInt()
    const val ON_SURFACE_VARIANT: Int = 0xFFC2C9BD.toInt()
    const val OUTLINE: Int = 0xFF8C9388.toInt()
    const val OUTLINE_VARIANT: Int = 0xFF424940.toInt()
    const val ERROR: Int = 0xFFFFB4AB.toInt()
    const val ERROR_CONTAINER: Int = 0xFF93000A.toInt()
    const val ON_ERROR_CONTAINER: Int = 0xFFFFDAD6.toInt()
}
