package app.fieldtick.designsystem

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FtThumbTileGridTest {
    @Test fun `five tiles with room for four go three and two`() = assertThat(balancedPerRow(5, 4)).isEqualTo(3)

    @Test fun `four tiles fit one row and two rows stay even`() {
        assertThat(balancedPerRow(4, 4)).isEqualTo(4)
        assertThat(balancedPerRow(4, 2)).isEqualTo(2)
        assertThat(balancedPerRow(6, 4)).isEqualTo(3)
        assertThat(balancedPerRow(5, 1)).isEqualTo(1)
        assertThat(balancedPerRow(0, 4)).isEqualTo(4)
    }
}
