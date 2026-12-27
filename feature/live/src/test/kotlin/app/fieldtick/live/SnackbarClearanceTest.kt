package app.fieldtick.live

import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SnackbarClearanceTest {
    @Test fun noSnackbarKeepsToolbarClearance() {
        assertThat(liveContentClearance(104.dp, 0.dp)).isEqualTo(104.dp)
    }

    @Test fun snackbarAddsRoomAboveItsOwnAnchor() {
        // Snackbar floats LiveSnackbarBottomOffset above the bottom: content must clear its top edge so Record can be scrolled above it.
        assertThat(liveContentClearance(104.dp, 64.dp)).isEqualTo(104.dp + 64.dp + 8.dp)
        // Without a toolbar the anchor offset still applies.
        assertThat(liveContentClearance(0.dp, 64.dp)).isEqualTo(LiveSnackbarBottomOffset + 64.dp + 8.dp)
    }

    @Test fun snackbarAnchorFollowsTheMeasuredToolbar() {
        // Toolbar 80 dp tall + 16 dp edge inset + 8 dp gap; glove mode / big fonts make the toolbar taller and the anchor follows.
        assertThat(liveSnackbarInset(80.dp)).isEqualTo(104.dp)
        assertThat(liveSnackbarInset(112.dp)).isEqualTo(136.dp)
        // No toolbar at the bottom: just the gap.
        assertThat(liveSnackbarInset(0.dp)).isEqualTo(8.dp)
        // The content clears the snackbar's top edge for any toolbar height.
        assertThat(liveContentClearance(136.dp, 64.dp, liveSnackbarInset(112.dp))).isEqualTo(136.dp + 64.dp + 8.dp)
    }
}
