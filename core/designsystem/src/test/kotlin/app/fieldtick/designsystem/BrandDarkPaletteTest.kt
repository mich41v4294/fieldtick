package app.fieldtick.designsystem

import androidx.compose.ui.graphics.toArgb
import app.fieldtick.model.BrandDarkPalette
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** The watch reads [BrandDarkPalette]; the phone's dark scheme must not drift away from it. */
class BrandDarkPaletteTest {
    @Test
    fun `phone dark scheme equals the shared brand table`() {
        val d = FieldTickPalettes.dark
        val phone = mapOf(
            "PRIMARY" to d.primary, "ON_PRIMARY" to d.onPrimary,
            "PRIMARY_CONTAINER" to d.primaryContainer, "ON_PRIMARY_CONTAINER" to d.onPrimaryContainer,
            "SECONDARY" to d.secondary, "ON_SECONDARY" to d.onSecondary,
            "SECONDARY_CONTAINER" to d.secondaryContainer, "ON_SECONDARY_CONTAINER" to d.onSecondaryContainer,
            "TERTIARY" to d.tertiary, "ON_TERTIARY" to d.onTertiary,
            "TERTIARY_CONTAINER" to d.tertiaryContainer, "ON_TERTIARY_CONTAINER" to d.onTertiaryContainer,
            "SURFACE_CONTAINER" to d.surfaceContainer, "SURFACE_CONTAINER_HIGH" to d.surfaceContainerHigh,
            "ON_SURFACE" to d.onSurface, "ON_SURFACE_VARIANT" to d.onSurfaceVariant,
            "OUTLINE" to d.outline, "OUTLINE_VARIANT" to d.outlineVariant,
            "ERROR" to d.error, "ERROR_CONTAINER" to d.errorContainer, "ON_ERROR_CONTAINER" to d.onErrorContainer,
        ).mapValues { it.value.toArgb() }
        val shared = BrandDarkPalette::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
            .associate { it.name to it.getInt(null) }
        assertWithMessage("every role of the shared table is checked").that(phone.keys).containsExactlyElementsIn(shared.keys)
        for ((role, argb) in phone) assertWithMessage(role).that(shared.getValue(role)).isEqualTo(argb)
    }
}
