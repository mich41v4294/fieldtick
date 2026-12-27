package app.fieldtick.integration.schema

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

/** The integration JSON must not depend on the phone's language: digits, decimal separators, control-character escapes. */
class JsonLocaleTest {
    @Test fun numbersAndEscapesAreAsciiUnderAnyLocale() {
        val saved = Locale.getDefault()
        try {
            val results = listOf("ar-EG", "ar-SA-u-nu-arab", "hi-IN-u-nu-deva", "th-TH-u-nu-thai", "cs-CZ", "fa-IR").map {
                Locale.setDefault(Locale.forLanguageTag(it))
                listOf(
                    IntegrationJson.formatNumber(1234.56789, 3),
                    IntegrationJson.formatNumber(-0.0000004, 6),
                    IntegrationJson.formatNumber(50.123456789, 6),
                    IntegrationJson.formatNumber(Double.NaN, 3),
                    IntegrationJson.escapeString("a\u0001\u001f\"\\é🧪"),
                    IntegrationSchema.formatIsoUtc(1_700_000_000_123),
                ).joinToString("|")
            }
            assertThat(results.toSet()).hasSize(1)
            assertThat(results.first()).isEqualTo("1234.568|0|50.123457|null|\"a\\u0001\\u001f\\\"\\\\é🧪\"|2023-11-14T22:13:20.123Z")
        } finally {
            Locale.setDefault(saved)
        }
    }
}
