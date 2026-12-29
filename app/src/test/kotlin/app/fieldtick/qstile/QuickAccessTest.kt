package app.fieldtick.qstile

import app.fieldtick.R
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class QuickAccessTest {
    @Test fun `declining the system tile dialog shows nothing`() {
        assertThat(QuickAccess.resultMessage(0)).isNull()
    }

    @Test fun `already added and added are told apart`() {
        assertThat(QuickAccess.resultMessage(1)).isEqualTo(R.string.widget_tile_already)
        assertThat(QuickAccess.resultMessage(2)).isEqualTo(R.string.widget_tile_added)
    }

    @Test fun `error and unknown codes are failures`() {
        assertThat(QuickAccess.resultMessage(-1)).isEqualTo(R.string.widget_tile_failed)
        assertThat(QuickAccess.resultMessage(3)).isEqualTo(R.string.widget_tile_failed)
    }
}
