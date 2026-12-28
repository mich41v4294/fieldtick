package app.fieldtick.ui.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AreaListStatusTest {
    private fun row(id: Long, sweeping: Boolean = false, percent: Double? = null, swept: Long? = null) =
        AreaRow(id, "Area $id", "", 1000.0, sweeping, percent, lastSweptMs = swept)

    private val mixed = listOf(
        row(1, sweeping = true, percent = 40.0),
        row(2, percent = 15.0),
        row(3, percent = 0.2, swept = 1_000L),
        row(4),
    )

    @Test
    fun headerCountIsEveryAreaTheListDraws() {
        assertThat(savedAreaCount(mixed)).isEqualTo(4)
        assertThat(savedAreaCount(emptyList())).isEqualTo(0)
    }

    @Test
    fun everyRowStatusFollowsItsState() {
        assertThat(mixed.map(::areaSweepStatus)).containsExactly(
            AreaSweepStatus.SWEEPING, AreaSweepStatus.COVERED_NOT_SWEPT, AreaSweepStatus.SWEPT, AreaSweepStatus.NEVER,
        ).inOrder()
    }

    @Test
    fun aVisiblePercentIsNeverNotSweptYet() {
        assertThat(areaSweepStatus(row(5, percent = 15.0))).isEqualTo(AreaSweepStatus.COVERED_NOT_SWEPT)
        assertThat(areaSweepStatus(row(6, percent = 0.3))).isEqualTo(AreaSweepStatus.NEVER)
    }
}
