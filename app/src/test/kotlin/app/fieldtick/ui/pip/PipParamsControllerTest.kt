package app.fieldtick.ui.pip

import app.fieldtick.model.DisplayConfig
import app.fieldtick.ui.shell.ShellState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * How MainActivity keeps its picture-in-picture parameters in step ([PipParamsController]): the decision follows the
 * survey, the user's setting, the system's switch and the shell; the system is told only when the decision changes, and a
 * failure is logged without ending the wiring.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PipParamsControllerTest {
    private val ready = ShellState(loaded = true, onboardingDone = true, display = DisplayConfig(pictureInPicture = true))
    private val shell = MutableStateFlow(ready)
    private val running = MutableStateFlow(false)
    private val allows = MutableStateFlow(true)
    private val muted = MutableStateFlow(false)
    /** Every (autoEnter, muted) pair handed to the system, in order. */
    private val appliedPairs = mutableListOf<Pair<Boolean, Boolean>>()
    private val applied = mutableListOf<Boolean>()
    private val logged = mutableListOf<String>()
    private var failNext: Throwable? = null

    private fun controller(deviceSupports: Boolean = true) = PipParamsController(
        shell = shell,
        surveyRunning = running,
        systemAllows = allows,
        deviceSupports = deviceSupports,
        apply = { autoEnter, isMuted ->
            failNext?.let { failNext = null; throw it }
            applied += autoEnter
            appliedPairs += autoEnter to isMuted
        },
        log = { logged += it },
        muted = muted,
    )

    private fun TestScope.started(deviceSupports: Boolean = true): PipParamsController =
        controller(deviceSupports).also { c ->
            backgroundScope.launch { c.run() }
            runCurrent()
        }

    @Test fun `the first decision is applied once, off while no survey runs`() = runTest {
        val c = started()
        assertThat(applied).containsExactly(false)
        assertThat(c.armed).isFalse()
    }

    @Test fun `muting re-applies the parameters so the window's button reads Unmute, and back`() = runTest {
        val c = started()
        running.value = true
        runCurrent()
        muted.value = true
        runCurrent()
        muted.value = false
        runCurrent()
        assertThat(appliedPairs).containsExactly(false to false, true to false, true to true, true to false).inOrder()
        // Muting never changes whether Home shrinks the app.
        assertThat(c.armed).isTrue()
    }

    @Test fun `an unchanged mute state is not applied again`() = runTest {
        started()
        muted.value = false
        runCurrent()
        assertThat(appliedPairs).containsExactly(false to false)
    }

    @Test fun `auto-enter follows the survey starting and stopping`() = runTest {
        val c = started()
        running.value = true
        runCurrent()
        assertThat(applied).containsExactly(false, true).inOrder()
        assertThat(c.armed).isTrue()
        running.value = false
        runCurrent()
        assertThat(applied).containsExactly(false, true, false).inOrder()
        assertThat(c.armed).isFalse()
    }

    @Test fun `the user's setting turns it off and on while a survey runs`() = runTest {
        running.value = true
        val c = started()
        shell.value = ready.copy(display = ready.display.copy(pictureInPicture = false))
        runCurrent()
        assertThat(c.armed).isFalse()
        shell.value = ready
        runCurrent()
        assertThat(applied).containsExactly(true, false, true).inOrder()
        assertThat(c.armed).isTrue()
    }

    @Test fun `the system's per-app switch turns it off and on`() = runTest {
        running.value = true
        started()
        allows.value = false
        runCurrent()
        allows.value = true
        runCurrent()
        assertThat(applied).containsExactly(true, false, true).inOrder()
    }

    @Test fun `not before the settings are read nor during the first-run flow`() = runTest {
        running.value = true
        shell.value = ready.copy(loaded = false)
        val c = started()
        assertThat(c.armed).isFalse()
        shell.value = ready.copy(onboardingDone = false)
        runCurrent()
        assertThat(c.armed).isFalse()
        shell.value = ready
        runCurrent()
        assertThat(applied).containsExactly(false, true).inOrder()
        assertThat(c.armed).isTrue()
    }

    @Test fun `changes that do not change the decision are not passed to the system`() = runTest {
        running.value = true
        started()
        // Other shell fields (alarm level, theme), the same survey state again and the same switch value again.
        shell.value = ready.copy(alarm = app.fieldtick.model.AlarmLevel.DANGER)
        runCurrent()
        shell.value = ready.copy(display = ready.display.copy(dynamicColor = false))
        runCurrent()
        running.value = true
        allows.value = true
        runCurrent()
        // Off by two inputs at once, then back by one of them only: still off, so nothing new.
        allows.value = false
        runCurrent()
        shell.value = ready.copy(display = ready.display.copy(pictureInPicture = false))
        runCurrent()
        allows.value = true
        runCurrent()
        assertThat(applied).containsExactly(true, false).inOrder()
    }

    @Test fun `a running survey whose state keeps changing is applied once`() = runTest {
        val survey = MutableStateFlow(app.fieldtick.engine.SurveyState())
        val c = PipParamsController(
            shell = shell,
            surveyRunning = kotlinx.coroutines.flow.flow { survey.collect { emit(it.isRunning) } },
            systemAllows = allows,
            deviceSupports = true,
            apply = { a, _ -> applied += a },
            log = { logged += it },
        )
        backgroundScope.launch { c.run() }
        runCurrent()
        val running = app.fieldtick.ui.live.LiveFixtures.simulatorSurvey(now = 1_000_000)
        survey.value = running
        runCurrent()
        // New readings every second: the same "running" each time.
        repeat(5) { i ->
            survey.value = app.fieldtick.ui.live.LiveFixtures.simulatorSurvey(cps = 20.0 + i, now = 1_000_000L + i * 1_000)
            runCurrent()
        }
        assertThat(applied).containsExactly(false, true).inOrder()
    }

    @Test fun `a device without picture-in-picture is never told anything`() = runTest {
        running.value = true
        val c = started(deviceSupports = false)
        allows.value = false
        runCurrent()
        allows.value = true
        runCurrent()
        assertThat(applied).isEmpty()
        assertThat(c.armed).isFalse()
    }

    @Test fun `a failing setPictureInPictureParams is logged and the wiring goes on`() = runTest {
        failNext = IllegalStateException("activity does not support picture-in-picture")
        val c = started()
        assertThat(logged).hasSize(1)
        assertThat(logged.single()).contains("activity does not support picture-in-picture")
        assertThat(applied).isEmpty()
        // Later changes still reach the system.
        running.value = true
        runCurrent()
        assertThat(applied).containsExactly(true)
        assertThat(c.armed).isTrue()
    }

    @Test fun `after a failure it errs on armed`() = runTest {
        running.value = true
        val c = started()
        assertThat(c.armed).isTrue()
        // Turning it off fails: the system may still have auto-enter on, so launches stay marked.
        failNext = RuntimeException("binder died")
        running.value = false
        runCurrent()
        assertThat(c.armed).isTrue()
        assertThat(logged).hasSize(1)
        // A failure to turn it on also counts as armed (harmless: the mark only drops a hint).
        val fresh = MutableStateFlow(false)
        val other = PipParamsController(shell, fresh, allows, true, apply = { _, _ -> throw IllegalStateException("x") }, log = { logged += it })
        backgroundScope.launch { other.run() }
        runCurrent()
        assertThat(other.armed).isFalse()
        fresh.value = true
        runCurrent()
        assertThat(other.armed).isTrue()
    }
}
