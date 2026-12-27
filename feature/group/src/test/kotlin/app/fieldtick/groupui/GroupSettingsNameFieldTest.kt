@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.port.GroupSettingsPort
import app.fieldtick.groupui.ui.GroupSettingsScreen
import app.fieldtick.groupui.vm.GroupSettingsViewModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * e2e round 2 (E2E-5): the name field of Group settings was bound to the stored value, so every keystroke waited for the
 * preferences round trip; letters were lost and the cursor jumped ("Alpha" became "lA"). The store here answers late, like
 * DataStore, and the transports flow keeps re-emitting.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class GroupSettingsNameFieldTest {
    @get:Rule val compose = createComposeRule()

    private class SlowStore(initial: GroupSettingsUi) : GroupSettingsPort {
        val state = MutableStateFlow(initial)
        override val settings: Flow<GroupSettingsUi> get() = state
        override suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi) {
            delay(200) // the write lands after the next keystrokes
            state.value = transform(state.value)
        }
    }

    @Test fun typingIntoTheNameFieldKeepsEveryLetterInOrderAndStoresTheName() {
        val store = SlowStore(GroupSettingsUi(displayName = ""))
        val repo = FakeGroupUiRepository()
        val vm = GroupSettingsViewModel(store, repo)
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                val state by vm.state.collectAsStateWithLifecycle()
                GroupSettingsScreen(state, onBack = {}, onChange = vm::update)
            }
        }
        compose.waitForIdle()
        val field = compose.onNode(hasSetTextAction())
        for (c in "Alpha") {
            field.performTextInput(c.toString())
            // other flows of the screen keep emitting meanwhile
            repo.transportsState.value = repo.transportsState.value.toList()
            compose.waitForIdle()
        }
        assertThat(field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text).isEqualTo("Alpha")
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        compose.waitForIdle()
        assertThat(store.state.value.displayName).isEqualTo("Alpha")
        assertThat(field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text).isEqualTo("Alpha")
        field.performTextReplacement("Bravo")
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        compose.waitForIdle()
        assertThat(store.state.value.displayName).isEqualTo("Bravo")
    }

    @Test fun theSavedNameShowsOnceItIsLoaded() {
        val store = SlowStore(GroupSettingsUi(displayName = "Jana"))
        val vm = GroupSettingsViewModel(store, FakeGroupUiRepository())
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = FieldTickPalettes.light, motionScheme = MotionScheme.expressive()) {
                val state by vm.state.collectAsStateWithLifecycle()
                GroupSettingsScreen(state, onBack = {}, onChange = vm::update)
            }
        }
        compose.waitForIdle()
        assertThat(compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text).isEqualTo("Jana")
    }
}
