package app.fieldtick.voice

import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The recorder state machine over a fake microphone and a virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceNoteRecorderTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeCapture : AudioCapture {
        var current: AudioCapture.Listener? = null
        var failStart = false
        var failStop = false
        var started: File? = null
        var released = 0
        var level = 16_384

        override fun setListener(listener: AudioCapture.Listener?) { current = listener }
        override fun start(file: File) {
            if (failStart) error("microphone busy")
            started = file
            file.writeBytes(ByteArray(2_000) { it.toByte() })
        }
        override fun stop() { if (failStop) error("no valid audio data") }
        override fun release() { released++ }
        override fun amplitude(): Int = level
    }

    private class Harness(scope: CoroutineScope, dir: File, val clock: () -> Long) {
        val capture = FakeCapture()
        val holds = mutableListOf<Boolean>()
        val committed = mutableListOf<Triple<Long, String, Long>>()
        var commitResult: Long? = 77L
        var counter = 0
        val events = mutableListOf<RecorderEvent>()
        val recorder = VoiceNoteRecorder(
            scope = scope,
            newCapture = { capture },
            newFile = { File(dir, "note${counter++}.m4a") },
            commit = { findId, file, ms -> committed += Triple(findId, file.name, ms); commitResult },
            hold = { holds += it },
            clockMs = clock,
        )
        init { scope.launch { recorder.events.collect { events += it } } }
    }

    private fun TestScope.harness(): Pair<Harness, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        return Harness(scope, tmp.newFolder(), { testScheduler.currentTime }) to scope
    }

    private fun withRecorder(block: suspend TestScope.(Harness) -> Unit) = runTest {
        val (h, scope) = harness()
        runCurrent() // the event collector must be subscribed before anything is emitted
        try {
            block(h)
        } finally {
            scope.cancel()
        }
    }

    @Test fun recordsStopsAndAttachesTheNote() = withRecorder { h ->
        runCurrent()
        assertThat(h.recorder.start(5)).isNull()
        assertThat(h.holds).containsExactly(true)
        advanceTimeBy(3_050)
        val rec = h.recorder.state.value as RecorderState.Recording
        assertThat(rec.findId).isEqualTo(5)
        assertThat(rec.elapsedMs).isAtLeast(2_900)
        assertThat(rec.level).isWithin(0.01f).of(0.5f)

        h.recorder.stop()
        runCurrent()
        assertThat(h.recorder.state.value).isEqualTo(RecorderState.Idle)
        assertThat(h.committed.single().first).isEqualTo(5)
        assertThat(h.committed.single().second).isEqualTo("note0.m4a")
        assertThat(h.committed.single().third).isAtLeast(3_000)
        assertThat(h.events.single()).isInstanceOf(RecorderEvent.Saved::class.java)
        // The take was written to .part and renamed: no half file is left behind.
        val dir = h.capture.started!!.parentFile!!
        assertThat(dir.list()!!.toList()).containsExactly("note0.m4a")
        assertThat(h.holds).containsExactly(true, false).inOrder()
        assertThat(h.capture.released).isEqualTo(1)
    }

    @Test fun aSecondStartWhileBusyIsRefusedAndCostsNothing() = withRecorder { h ->
        assertThat(h.recorder.start(1)).isNull()
        assertThat(h.recorder.start(2)).isEqualTo(VoiceStartError.BUSY)
        assertThat((h.recorder.state.value as RecorderState.Recording).findId).isEqualTo(1)
        assertThat(h.holds).containsExactly(true)
        h.recorder.cancel()
    }

    @Test fun aTapTooShortToKeepIsDropped() = withRecorder { h ->
        h.recorder.start(1)
        advanceTimeBy(200)
        h.recorder.stop()
        runCurrent()
        assertThat(h.committed).isEmpty()
        assertThat(h.events.single()).isEqualTo(RecorderEvent.TooShort(1))
        assertThat(h.capture.started!!.exists()).isFalse()
        assertThat(h.holds).containsExactly(true, false).inOrder()
        assertThat(h.recorder.state.value).isEqualTo(RecorderState.Idle)
    }

    @Test fun stopsByItselfAtTheTwoMinuteLimitAndSaysSo() = withRecorder { h ->
        h.recorder.start(3)
        advanceTimeBy(VoiceNoteRecorder.MAX_MS + 500)
        runCurrent()
        assertThat(h.recorder.state.value).isEqualTo(RecorderState.Idle)
        val saved = h.events.single() as RecorderEvent.Saved
        assertThat(saved.limitReached).isTrue()
        assertThat(saved.durationMs).isEqualTo(VoiceNoteRecorder.MAX_MS)
        assertThat(h.holds.last()).isFalse()
    }

    @Test fun anInterruptionKeepsWhatWasRecorded() = withRecorder { h ->
        h.recorder.start(3)
        advanceTimeBy(4_000)
        h.capture.current!!.onInterrupted()
        runCurrent()
        assertThat(h.committed.single().third).isAtLeast(3_900)
        assertThat((h.events.single() as RecorderEvent.Saved).limitReached).isFalse()
        assertThat(h.holds).containsExactly(true, false).inOrder()
    }

    @Test fun anEncoderLimitCallbackEndsTheTake() = withRecorder { h ->
        h.recorder.start(3)
        advanceTimeBy(2_000)
        h.capture.current!!.onLimit()
        runCurrent()
        assertThat((h.events.single() as RecorderEvent.Saved).limitReached).isTrue()
    }

    @Test fun aMicrophoneThatCannotOpenReleasesEverything() = withRecorder { h ->
        h.capture.failStart = true
        assertThat(h.recorder.start(1)).isEqualTo(VoiceStartError.FAILED)
        assertThat(h.holds).containsExactly(true, false).inOrder()
        assertThat(h.capture.released).isEqualTo(1)
        assertThat(h.recorder.state.value).isEqualTo(RecorderState.Idle)
        // And a later attempt works.
        h.capture.failStart = false
        assertThat(h.recorder.start(1)).isNull()
        h.recorder.cancel()
    }

    @Test fun anEncoderThatProducedNothingReportsFailure() = withRecorder { h ->
        h.recorder.start(1)
        advanceTimeBy(2_000)
        h.capture.failStop = true
        h.recorder.stop()
        runCurrent()
        assertThat(h.events.single()).isEqualTo(RecorderEvent.Failed(1))
        assertThat(h.committed).isEmpty()
        assertThat(h.holds.last()).isFalse()
    }

    @Test fun aNoteThatCannotBeAttachedDeletesItsFile() = withRecorder { h ->
        h.commitResult = null
        h.recorder.start(1)
        advanceTimeBy(2_000)
        h.recorder.stop()
        runCurrent()
        assertThat(h.events.single()).isEqualTo(RecorderEvent.Failed(1))
        assertThat(h.capture.started!!.parentFile!!.list()!!.toList()).isEmpty()
    }

    @Test fun cancelThrowsTheTakeAwayAndReleasesTheSpeakers() = withRecorder { h ->
        h.recorder.start(1)
        advanceTimeBy(2_000)
        h.recorder.cancel()
        runCurrent()
        assertThat(h.committed).isEmpty()
        assertThat(h.events).isEmpty()
        assertThat(h.capture.started!!.parentFile!!.list()!!.toList()).isEmpty()
        assertThat(h.holds).containsExactly(true, false).inOrder()
        assertThat(h.recorder.state.value).isEqualTo(RecorderState.Idle)
    }

    @Test fun stoppingWhenIdleDoesNothing() = withRecorder { h ->
        h.recorder.stop()
        h.recorder.cancel()
        runCurrent()
        assertThat(h.holds).isEmpty()
        assertThat(h.events).isEmpty()
    }
}
