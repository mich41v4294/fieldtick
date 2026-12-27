package app.fieldtick.ui.records

import android.graphics.Bitmap
import app.fieldtick.R
import app.fieldtick.data.db.VoiceNote
import app.fieldtick.sessions.model.VoiceRecorderUi
import app.fieldtick.voice.FakeVoiceControls
import app.fieldtick.voice.PlaybackState
import app.fieldtick.voice.RecorderEvent
import app.fieldtick.voice.RecorderState
import app.fieldtick.voice.TranscribeException
import app.fieldtick.voice.TranscribeFailure
import app.fieldtick.voice.VoiceStartError
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Test
import java.io.File
import java.time.ZoneOffset

/** Voice notes on the find screen: state mapping, errors as messages, playback, on-device transcription. */
@OptIn(ExperimentalCoroutinesApi::class)
class FindVoiceNotesTest : RecordsTestBase() {
    private val voice = FakeVoiceControls()

    private fun TestScope.detail(id: Long) = FindDetailViewModel(
        id, store, files, app, dispatchers, ZoneOffset.UTC,
        renderCard = { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888) },
        voice = voice,
    ).also { track(it, it.state, it.voiceState) }

    private suspend fun note(findId: Long, seconds: Int = 12): VoiceNote =
        store.addVoiceNote(findId, File(files.voiceNotesDir, "n$seconds.m4a"), seconds * 1000L)!!

    @Test fun stateListsNotesAndFollowsTheRecorderOfThisFindOnly() = test {
        val fid = store.addFind(find(null))
        val other = store.addFind(find(null, "other"))
        val n = note(fid)
        val vm = detail(fid)
        advanceUntilIdle()
        val idle = vm.voiceState.value!!
        assertThat(idle.notes.map { it.id }).containsExactly(n.id)
        assertThat(idle.notes.single().durationMs).isEqualTo(12_000)
        assertThat(idle.recorder).isEqualTo(VoiceRecorderUi.Idle)
        assertThat(idle.recordingElsewhere).isFalse()

        voice.recorder.value = RecorderState.Recording(fid, 4_000, 0.4f)
        advanceUntilIdle()
        assertThat(vm.voiceState.value!!.recorder).isEqualTo(VoiceRecorderUi.Recording(4_000, 0.4f, 120_000))

        // A recording of another find blocks this one's button with an explanation instead of two takes at once.
        voice.recorder.value = RecorderState.Recording(other, 1_000, 0.1f)
        advanceUntilIdle()
        assertThat(vm.voiceState.value!!.recorder).isEqualTo(VoiceRecorderUi.Idle)
        assertThat(vm.voiceState.value!!.recordingElsewhere).isTrue()

        voice.recorder.value = RecorderState.Saving(fid)
        advanceUntilIdle()
        assertThat(vm.voiceState.value!!.recorder).isEqualTo(VoiceRecorderUi.Saving)
    }

    @Test fun withoutVoiceSupportTheBlockIsHidden() = test {
        val fid = store.addFind(find(null))
        val vm = FindDetailViewModel(fid, store, files, app, dispatchers, ZoneOffset.UTC, renderCard = { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888) })
        track(vm, vm.voiceState)
        advanceUntilIdle()
        assertThat(vm.voiceState.value).isNull()
    }

    @Test fun startingStartsTheRecorderForThisFind() = test {
        val fid = store.addFind(find(null))
        val vm = detail(fid)
        vm.onVoiceRecordStart()
        advanceUntilIdle()
        assertThat(voice.started).containsExactly(fid)
        assertThat(effects).isEmpty()
        vm.onVoiceRecordStop()
        assertThat(voice.stops).isEqualTo(1)
    }

    @Test fun aBusyMicrophoneAndAFailedStartAreExplained() = test {
        val fid = store.addFind(find(null))
        val vm = detail(fid)
        voice.startResult = VoiceStartError.MICROPHONE_IN_USE
        vm.onVoiceRecordStart()
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_voice_mic_busy)
        voice.startResult = VoiceStartError.FAILED
        vm.onVoiceRecordStart()
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_voice_error_start)
    }

    @Test fun finishedTakesOfThisFindAreReported() = test {
        val fid = store.addFind(find(null))
        detail(fid)
        advanceUntilIdle()
        voice.events.emit(RecorderEvent.Saved(fid, 1, 5_000, limitReached = false))
        voice.events.emit(RecorderEvent.Saved(fid, 2, 120_000, limitReached = true))
        voice.events.emit(RecorderEvent.TooShort(fid))
        voice.events.emit(RecorderEvent.Failed(fid))
        voice.events.emit(RecorderEvent.Saved(fid + 1, 3, 5_000, limitReached = false)) // another find: not shown here
        advanceUntilIdle()
        assertThat(effects.filterIsInstance<RecordsEffect.Message>().map { it.res }).containsExactly(
            R.string.rec_voice_saved, R.string.rec_voice_saved_limit, R.string.rec_voice_too_short, R.string.rec_voice_error_save,
        ).inOrder()
    }

    @Test fun playbackPlaysPausesSeeksAndStopsWithTheNote() = test {
        val fid = store.addFind(find(null))
        val n = note(fid)
        val vm = detail(fid)
        advanceUntilIdle()
        vm.onVoicePlay(n.id)
        advanceUntilIdle()
        assertThat(voice.played).containsExactly(n.id)
        assertThat(vm.voiceState.value!!.playback.playing).isTrue()
        vm.onVoiceSeek(3_000)
        vm.onVoicePause()
        assertThat(voice.seeks).containsExactly(3_000L)
        assertThat(voice.pauses).isEqualTo(1)

        voice.playback.value = PlaybackState(n.id, true, 0, 12_000)
        vm.onVoiceDelete(n.id)
        advanceUntilIdle()
        assertThat(voice.playbackStops).isEqualTo(1)
        assertThat(store.voiceNotes.value).isEmpty()
    }

    @Test fun anUnplayableNoteIsReported() = test {
        val fid = store.addFind(find(null))
        val n = note(fid)
        val vm = detail(fid)
        voice.playResult = false
        vm.onVoicePlay(n.id)
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_voice_error_play)
    }

    @Test fun renamingKeepsTheTitle() = test {
        val fid = store.addFind(find(null))
        val n = note(fid)
        val vm = detail(fid)
        vm.onVoiceRename(n.id, "Yellow stain")
        advanceUntilIdle()
        assertThat(store.voiceNotes.value.getValue(n.id).label).isEqualTo("Yellow stain")
    }

    @Test fun transcriptionIsAppendedBelowTheExistingNote() = test {
        val fid = store.addFind(find(null)) // note "on the dump"
        val n = note(fid)
        val vm = detail(fid)
        advanceUntilIdle()
        vm.onVoiceTranscribe(n.id)
        advanceUntilIdle()
        assertThat(store.finds.value.getValue(fid).note).isEqualTo("on the dump\nyellow stain")
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_voice_transcribed)
        assertThat(vm.voiceState.value!!.transcribingId).isNull()
    }

    @Test fun transcriptionFailuresExplainThemselvesAndLeaveTheNoteAlone() = test {
        val fid = store.addFind(find(null))
        val n = note(fid)
        val vm = detail(fid)
        advanceUntilIdle()
        voice.transcript = Result.failure(TranscribeException(TranscribeFailure.NO_SPEECH))
        vm.onVoiceTranscribe(n.id)
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_voice_no_speech)
        voice.transcript = Result.failure(TranscribeException(TranscribeFailure.LANGUAGE_UNAVAILABLE))
        vm.onVoiceTranscribe(n.id)
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_voice_language)
        assertThat(store.finds.value.getValue(fid).note).isEqualTo("on the dump")
    }

    @Test fun deletingTheFindTakesItsNotesAlong() = test {
        val fid = store.addFind(find(null))
        note(fid)
        store.deleteFind(fid)
        assertThat(store.voiceNotes.value).isEmpty()
    }
}
