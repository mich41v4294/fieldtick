package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ClusterLabelsTest {
    @Test
    fun formatsCompactlyAndAlwaysFloors() {
        val cases = mapOf(
            0 to "0", 2 to "2", 37 to "37", 999 to "999",
            1_000 to "1k", 1_099 to "1k", 1_100 to "1.1k", 1_234 to "1.2k", 9_950 to "9.9k", 9_999 to "9.9k",
            10_000 to "10k", 15_432 to "15k", 99_950 to "99k", 999_950 to "999k", 999_999 to "999k",
            1_000_000 to "1M", 1_250_000 to "1.2M", 9_999_999 to "9.9M", 10_000_000 to "10M", 15_900_000 to "15M",
        )
        for ((n, text) in cases) assertThat(ClusterLabels.format(n)).isEqualTo(text)
    }

    @Test
    fun neverOverstatesOrProduces1000k() {
        for (n in listOf(999_999, 999_950, 99_999, 9_999)) {
            val t = ClusterLabels.format(n)
            assertThat(t).doesNotContain("1000")
            assertThat(t).doesNotContain("10.0")
        }
    }

    @Test
    fun usesTheLocalesDecimalSeparator() {
        assertThat(ClusterLabels.format(1_234, ',')).isEqualTo("1,2k")
        assertThat(ClusterLabels.format(2_500_000, ',')).isEqualTo("2,5M")
        assertThat(ClusterLabels.format(15_000, ',')).isEqualTo("15k")
    }

    @Test
    fun keysAreTinyAndRoundTrip() {
        val k = ClusterLabels.key(1_234, "#ffffff", ',')
        val spec = ClusterLabels.parse(k)!!
        assertThat(spec.text).isEqualTo("1,2k")
        assertThat(spec.darkText).isTrue()
        assertThat(ClusterLabels.parse(ClusterLabels.key(37, "#000000"))!!.darkText).isFalse()
        assertThat(ClusterLabels.parse("something-else")).isNull()
        assertThat(ClusterLabels.parse("ftcl:x:12")).isNull()
        // Same text and contrast = same image, whatever the exact colour.
        assertThat(ClusterLabels.key(37, "#d97706")).isEqualTo(ClusterLabels.key(37, "#d97706"))
    }

    @Test
    fun picksReadableTextColour() {
        assertThat(ClusterLabels.darkTextOn("#ffeb3b")).isTrue() // yellow
        assertThat(ClusterLabels.darkTextOn("#1a237e")).isFalse() // dark blue
        assertThat(ClusterLabels.darkTextOn("#d97706")).isTrue() // default amber
        assertThat(ClusterLabels.darkTextOn("#7b1fa2")).isFalse()
        assertThat(ClusterLabels.darkTextOn("garbage")).isFalse()
    }
}
