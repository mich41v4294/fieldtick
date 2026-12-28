package app.fieldtick.voice

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The microphone permission flow of the record button: ask on first use, explain a denial, point to settings after "don't ask again". */
class MicrophoneGateTest {
    private class Env(var granted: Boolean = false, var permanent: Boolean = false) {
        var asked = 0
        var launches = 0
        var ran = 0
        val messages = mutableListOf<MicrophoneMessage>()
        val gate = MicrophoneGate(
            isGranted = { granted },
            isPermanentlyDenied = { permanent },
            markAsked = { asked++ },
            launchRequest = { launches++ },
            notify = { messages += it },
        )
    }

    @Test fun grantedRunsAtOnceWithoutAsking() {
        val e = Env(granted = true)
        e.gate.run { e.ran++ }
        assertThat(e.ran).isEqualTo(1)
        assertThat(e.launches).isEqualTo(0)
        assertThat(e.messages).isEmpty()
    }

    @Test fun firstUseAsksAndANewGrantDoesNotStartTheAction() {
        val e = Env()
        e.gate.run { e.ran++ }
        assertThat(e.launches).isEqualTo(1)
        assertThat(e.asked).isEqualTo(1)
        assertThat(e.ran).isEqualTo(0)
        e.granted = true
        e.gate.onResult(true)
        // The recorder never appears unprompted: the user is told and taps record again, which now runs at once.
        assertThat(e.ran).isEqualTo(0)
        assertThat(e.messages).containsExactly(MicrophoneMessage.ALLOWED)
        e.gate.run { e.ran++ }
        assertThat(e.ran).isEqualTo(1)
        assertThat(e.launches).isEqualTo(1)
    }

    @Test fun aFirstDenialIsExplainedAndTheActionNeverRuns() {
        val e = Env()
        e.gate.run { e.ran++ }
        e.gate.onResult(false)
        assertThat(e.ran).isEqualTo(0)
        assertThat(e.messages).containsExactly(MicrophoneMessage.NEEDED)
        // The next tap asks again.
        e.gate.run { e.ran++ }
        assertThat(e.launches).isEqualTo(2)
    }

    @Test fun denyingForeverPointsToSettingsAndStopsAsking() {
        val e = Env()
        e.gate.run { e.ran++ }
        e.permanent = true
        e.gate.onResult(false)
        assertThat(e.messages).containsExactly(MicrophoneMessage.BLOCKED)
        e.gate.run { e.ran++ }
        assertThat(e.launches).isEqualTo(1)
        assertThat(e.messages).containsExactly(MicrophoneMessage.BLOCKED, MicrophoneMessage.BLOCKED)
        assertThat(e.ran).isEqualTo(0)
    }

    @Test fun aLateResultWithNothingPendingIsIgnored() {
        val e = Env(granted = true)
        e.gate.onResult(true)
        assertThat(e.ran).isEqualTo(0)
        assertThat(e.messages).isEmpty()
    }
}
