package app.fieldtick.widget

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WidgetTextsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun anIdleWidgetIsSpokenAsJustNotConnected() {
        val p = WidgetPresentation.of(WidgetSnapshot.IDLE.copy(updatedAtWallMs = 1_000L), 2_000L)
        val t = WidgetTexts.of(context, p)
        // No "Not connected, Normal, Not connected": there is no survey, so there is no level to announce.
        assertThat(t.summary).isEqualTo(t.status)
        assertThat(t.summary).doesNotContain(t.level)
    }
}
