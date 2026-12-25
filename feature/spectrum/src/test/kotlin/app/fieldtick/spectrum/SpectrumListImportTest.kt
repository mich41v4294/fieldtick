package app.fieldtick.spectrum

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The Saved-spectra screen offers spectrum import from both the top bar and the empty state. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpectrumListImportTest {
    @get:Rule val rule = createComposeRule()

    private val item = SnapshotItem(
        id = "1", name = "Garden", wallMs = 1_766_400_000_000L, durationS = 60.0, totalCounts = 123.0,
    )

    @Test
    fun topBarImportButtonInvokesAction() {
        var imports = 0
        rule.setContent {
            MaterialTheme {
                SpectrumListScreen(
                    SpectrumListUiState(items = listOf(item)),
                    object : SpectrumListActions {
                        override fun onImport() { imports++ }
                    },
                )
            }
        }
        rule.onNodeWithContentDescription(R.string.sp_import_cd.asString()).assertIsDisplayed().performClick()
        assertThat(imports).isEqualTo(1)
    }

    @Test
    fun emptyListOffersImportButton() {
        var imports = 0
        rule.setContent {
            MaterialTheme {
                SpectrumListScreen(
                    SpectrumListUiState(),
                    object : SpectrumListActions {
                        override fun onImport() { imports++ }
                    },
                )
            }
        }
        rule.onNodeWithText(R.string.sp_import.asString()).performClick()
        assertThat(imports).isEqualTo(1)
    }

    @Test
    fun importActionHasNoOpDefault() {
        // Previews and existing callers keep compiling/working without overriding onImport.
        SpectrumListActions.None.onImport()
    }

    private fun Int.asString(): String =
        org.robolectric.RuntimeEnvironment.getApplication().getString(this)
}