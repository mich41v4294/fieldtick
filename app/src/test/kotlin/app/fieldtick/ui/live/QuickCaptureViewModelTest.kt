package app.fieldtick.ui.live

import androidx.lifecycle.SavedStateHandle
import app.fieldtick.data.db.FindVisibility
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The quick-capture panel's logic: every edit saved at once, switching finds, Undo for ten seconds, visibility as stored
 * and changed one find at a time, and the panel coming back for the same find after rotation or process death.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QuickCaptureViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    private class FakePorts : QuickCapturePorts {
        val finds = MutableStateFlow<Map<Long, QuickFind>>(emptyMap())
        val voice = MutableStateFlow<Map<Long, Int>>(emptyMap())
        val renames = mutableListOf<Pair<Long, String>>()
        val visibility = mutableListOf<Pair<Long, FindVisibility>>()
        val photos = mutableListOf<Pair<Long, File>>()
        val undone = mutableListOf<Long>()
        var undoResult = true
        var photoResult = true

        override fun observeFind(id: Long): Flow<QuickFind?> = finds.map { it[id] }
        override fun observeVoiceNotes(id: Long): Flow<Int> = voice.map { it[id] ?: 0 }
        override suspend fun rename(id: Long, name: String) {
            renames += id to name
            finds.value = finds.value.toMutableMap().also { m -> m[id]?.let { m[id] = it.copy(name = name) } }
        }
        override suspend fun setVisibility(id: Long, visibility: FindVisibility) {
            this.visibility += id to visibility
            finds.value = finds.value.toMutableMap().also { m -> m[id]?.let { m[id] = it.copy(visibility = visibility) } }
        }
        override suspend fun addPhoto(id: Long, photo: File): Boolean { photos += id to photo; return photoResult }
        override suspend fun undo(id: Long): Boolean {
            undone += id
            if (undoResult) finds.value = finds.value - id
            return undoResult
        }
        /** Each panelClosed with the renames written before it (the group must get the typed name). */
        val closed = mutableListOf<Pair<Long, Int>>()
        override fun panelClosed(id: Long) { closed += id to renames.size }
    }

    private val ports = FakePorts()
    private var clock = 1_000_000L

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        ports.finds.value = mapOf(
            1L to QuickFind(1, wallMs = 10, name = "", photos = 0, visibility = FindVisibility.PRIVATE, peakDoseRate = 0.31),
            2L to QuickFind(2, wallMs = 20, name = "", photos = 0, visibility = FindVisibility.GROUP, peakDoseRate = 1.5),
        )
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm(state: SavedStateHandle = SavedStateHandle()) = QuickCaptureViewModel(
        savedState = state,
        ports = ports,
        writeScope = scope,
        nowMs = { clock },
        newPhotoFile = { ext -> tmp.newFile("picked.$ext") },
        io = dispatcher,
    )

    /** Keeps [QuickCaptureViewModel.ui] collected the way the screen does. */
    private fun TestScope.observe(vm: QuickCaptureViewModel) { backgroundScope.launch { vm.ui.collect {} } }

    @Test fun closedUntilAFindIsMarked() = scope.runTest {
        val vm = vm(); observe(vm); runCurrent()
        assertThat(vm.ui.value).isNull()
        vm.open(1, 5)
        runCurrent()
        val ui = vm.ui.value!!
        assertThat(ui.find.id).isEqualTo(1)
        assertThat(ui.number).isEqualTo(5)
        assertThat(ui.undoAvailable).isTrue()
    }

    @Test fun showsTheVisibilityTheFindWasSavedWith() = scope.runTest {
        // The engine applies the current rules (Group during an outing); the panel shows what is stored.
        val vm = vm(); observe(vm)
        vm.open(2, 2); runCurrent()
        assertThat(vm.ui.value!!.find.visibility).isEqualTo(FindVisibility.GROUP)
        vm.open(1, 3); runCurrent()
        assertThat(vm.ui.value!!.find.visibility).isEqualTo(FindVisibility.PRIVATE)
    }

    @Test fun nameIsSavedAfterAShortPauseNotPerKeystroke() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        vm.onNameChange("Gr"); advanceTimeBy(200)
        vm.onNameChange("Granite  "); advanceTimeBy(QuickCaptureViewModel.NAME_DEBOUNCE_MS - 1)
        runCurrent()
        assertThat(ports.renames).isEmpty()
        advanceTimeBy(2); runCurrent()
        assertThat(ports.renames).containsExactly(1L to "Granite")
        assertThat(vm.ui.value!!.find.name).isEqualTo("Granite")
    }

    @Test fun doneSavesAtOnceAndCloses() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        vm.onNameChange("Dump hotspot")
        vm.close(); runCurrent()
        assertThat(ports.renames).containsExactly(1L to "Dump hotspot")
        assertThat(vm.ui.value).isNull()
        // Nothing is written twice when the pause ends afterwards.
        advanceUntilIdle()
        assertThat(ports.renames).hasSize(1)
    }

    @Test fun closingOrSwitchingTellsTheGroupAfterTheNameIsSaved() = scope.runTest {
        // G-10: the group's hold on a new find's first send ends when its panel closes, after the typed name is written.
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        vm.onNameChange("Pitchblende vein")
        vm.open(2, 2); runCurrent()
        assertThat(ports.closed).containsExactly(1L to 1)
        vm.close(); runCurrent()
        assertThat(ports.closed).containsExactly(1L to 1, 2L to 1).inOrder()
        // Undo deletes the find: nothing to release.
        vm.open(1, 3); runCurrent(); ports.closed.clear()
        vm.undo(); runCurrent()
        assertThat(ports.closed).isEmpty()
    }

    @Test fun clearingTheNameSavesABlankSoTheDefaultComesBack() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        vm.onNameChange(""); vm.close(); runCurrent()
        assertThat(ports.renames).containsExactly(1L to "")
    }

    @Test fun markingAnotherFindSwitchesAndSavesTheNameTypedForTheFirst() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        vm.onNameChange("First")
        vm.open(2, 2); runCurrent()
        assertThat(ports.renames).containsExactly(1L to "First")
        assertThat(vm.ui.value!!.find.id).isEqualTo(2)
        assertThat(vm.ui.value!!.number).isEqualTo(2)
        // An edit now belongs to the new find.
        vm.onNameChange("Second"); advanceUntilIdle()
        assertThat(ports.renames).containsExactly(1L to "First", 2L to "Second").inOrder()
    }

    @Test fun markingTheSameFindAgainDoesNotLoseTheTypedName() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        vm.onNameChange("Typed")
        vm.open(1, 1); runCurrent()
        assertThat(ports.renames).isEmpty()
        advanceUntilIdle()
        assertThat(ports.renames).containsExactly(1L to "Typed")
    }

    @Test fun undoDeletesTheFindClosesAndReports() = scope.runTest {
        val vm = vm(); observe(vm)
        val events = mutableListOf<QuickCaptureEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }
        vm.open(1, 1); runCurrent()
        vm.onNameChange("never saved")
        vm.undo(); runCurrent()
        assertThat(ports.undone).containsExactly(1L)
        assertThat(ports.renames).isEmpty()
        assertThat(vm.ui.value).isNull()
        assertThat(events).containsExactly(QuickCaptureEvent.Undone)
    }

    @Test fun undoFailureIsReported() = scope.runTest {
        ports.undoResult = false
        val vm = vm(); observe(vm)
        val events = mutableListOf<QuickCaptureEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }
        vm.open(1, 1); runCurrent()
        vm.undo(); runCurrent()
        assertThat(events).containsExactly(QuickCaptureEvent.UndoFailed)
    }

    @Test fun undoIsOfferedForTenSecondsOnly() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        assertThat(vm.ui.value!!.undoAvailable).isTrue()
        clock += 9_000; advanceTimeBy(9_000); runCurrent()
        assertThat(vm.ui.value!!.undoAvailable).isTrue()
        clock += 1_000; advanceTimeBy(1_001); runCurrent()
        assertThat(vm.ui.value!!.undoAvailable).isFalse()
        vm.undo(); runCurrent()
        assertThat(ports.undone).isEmpty()
        assertThat(vm.ui.value).isNotNull()
    }

    @Test fun theUndoWindowCanBeStretchedForAccessibility() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.setUndoWindow(30_000)
        vm.open(1, 1); runCurrent()
        clock += 20_000; advanceTimeBy(20_000); runCurrent()
        assertThat(vm.ui.value!!.undoAvailable).isTrue()
        // Never shorter than ten seconds.
        vm.setUndoWindow(1_000)
        assertThat(vm.openFindId).isEqualTo(1)
    }

    @Test fun aSingleFindVisibilityChoiceIsWrittenWithoutAQuestion() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        vm.onSetVisibility(FindVisibility.GROUP); runCurrent()
        assertThat(ports.visibility).containsExactly(1L to FindVisibility.GROUP)
        assertThat(vm.ui.value!!.find.visibility).isEqualTo(FindVisibility.GROUP)
        vm.onSetVisibility(FindVisibility.PUBLIC); runCurrent()
        vm.onSetVisibility(FindVisibility.PRIVATE); runCurrent()
        assertThat(ports.visibility.map { it.second }).containsExactly(FindVisibility.GROUP, FindVisibility.PUBLIC, FindVisibility.PRIVATE).inOrder()
    }

    @Test fun voiceNotesAreCountedFromTheStore() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        assertThat(vm.ui.value!!.voiceNotes).isEqualTo(0)
        ports.voice.value = mapOf(1L to 2)
        runCurrent()
        assertThat(vm.ui.value!!.voiceNotes).isEqualTo(2)
    }

    @Test fun aPhotoGoesToTheFindItWasTakenFor() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        val file = tmp.newFile("shot.jpg").also { it.writeText("jpeg") }
        // The camera was open when another find was marked.
        vm.open(2, 2)
        vm.onPhotoCaptured(1, file, success = true); runCurrent()
        assertThat(ports.photos).containsExactly(1L to file)
        assertThat(file.exists()).isTrue()
    }

    @Test fun aCancelledOrEmptyCaptureIsCleanedUp() = scope.runTest {
        val vm = vm()
        val cancelled = tmp.newFile("cancelled.jpg").also { it.writeText("x") }
        vm.onPhotoCaptured(1, cancelled, success = false); runCurrent()
        val empty = tmp.newFile("empty.jpg")
        vm.onPhotoCaptured(1, empty, success = true); runCurrent()
        assertThat(ports.photos).isEmpty()
        assertThat(cancelled.exists()).isFalse()
        assertThat(empty.exists()).isFalse()
    }

    @Test fun aPhotoForAFindThatIsGoneIsDeletedAndReported() = scope.runTest {
        ports.photoResult = false
        val vm = vm()
        val events = mutableListOf<QuickCaptureEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }
        val file = tmp.newFile("late.jpg").also { it.writeText("jpeg") }
        vm.onPhotoCaptured(9, file, success = true); runCurrent()
        assertThat(file.exists()).isFalse()
        assertThat(events).containsExactly(QuickCaptureEvent.PhotoFindGone)
    }

    @Test fun aPickedImageIsCopiedThenAttached() = scope.runTest {
        val vm = vm()
        vm.onPhotoPicked(1, "image/png") { "png-bytes".byteInputStream() }; runCurrent()
        val (id, file) = ports.photos.single()
        assertThat(id).isEqualTo(1)
        assertThat(file.name).isEqualTo("picked.png")
        assertThat(file.readText()).isEqualTo("png-bytes")
    }

    @Test fun anUnreadablePickIsReportedNotAttached() = scope.runTest {
        val vm = vm()
        val events = mutableListOf<QuickCaptureEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }
        vm.onPhotoPicked(1, "image/jpeg") { null }; runCurrent()
        assertThat(ports.photos).isEmpty()
        assertThat(events.single()).isInstanceOf(QuickCaptureEvent.PhotoFailed::class.java)
    }

    @Test fun rotationOrProcessDeathBringsThePanelBackForTheSameFind() = scope.runTest {
        val state = SavedStateHandle()
        val first = vm(state); observe(first)
        first.open(2, 7); runCurrent()
        // A new view model over the saved state, as after recreation, a few seconds later.
        clock += 4_000
        val second = vm(state); observe(second); runCurrent()
        val ui = second.ui.value!!
        assertThat(ui.find.id).isEqualTo(2)
        assertThat(ui.number).isEqualTo(7)
        assertThat(ui.undoAvailable).isTrue()
        // The Undo window keeps running from the original mark time.
        clock += 6_001; advanceTimeBy(6_002); runCurrent()
        assertThat(second.ui.value!!.undoAvailable).isFalse()
    }

    @Test fun aRestoredPanelForADeletedFindStaysClosed() = scope.runTest {
        val state = SavedStateHandle()
        val first = vm(state)
        first.open(1, 1)
        ports.finds.value = ports.finds.value - 1L
        val second = vm(state); observe(second); runCurrent()
        assertThat(second.ui.value).isNull()
        assertThat(second.openFindId).isNull()
    }

    @Test fun aFindDeletedElsewhereClosesThePanel() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        vm.onNameChange("typed")
        ports.finds.value = ports.finds.value - 1L
        runCurrent()
        assertThat(vm.ui.value).isNull()
        advanceUntilIdle()
        assertThat(ports.renames).isEmpty()
    }

    @Test fun leavingTheScreenStillSavesTheTypedName() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        vm.onNameChange("Typed just before leaving")
        vm.flush(); runCurrent()
        assertThat(ports.renames).containsExactly(1L to "Typed just before leaving")
        assertThat(ports.finds.first()[1]!!.name).isEqualTo("Typed just before leaving")
    }

    /** Regression (two-phone test): a second Mark find must retarget visibility and Undo to the new find, never the old one. */
    @Test fun rapidDoubleMarkingTargetsTheSecondFindForVisibilityAndUndo() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1)
        clock += 400
        vm.open(2, 2); runCurrent()
        assertThat(vm.openFindId).isEqualTo(2)
        assertThat(vm.ui.value!!.find.id).isEqualTo(2)
        vm.onSetVisibility(FindVisibility.PRIVATE); runCurrent()
        assertThat(ports.visibility).containsExactly(2L to FindVisibility.PRIVATE)
        vm.undo(); runCurrent()
        assertThat(ports.undone).containsExactly(2L)
        assertThat(ports.finds.value.keys).containsExactly(1L)
    }

    @Test fun theUndoWindowRestartsForTheNewFind() = scope.runTest {
        val vm = vm(); observe(vm)
        vm.open(1, 1); runCurrent()
        clock += 9_000; advanceTimeBy(9_000)
        vm.open(2, 2); runCurrent()
        clock += 5_000; advanceTimeBy(5_000); runCurrent()
        assertThat(vm.ui.value!!.undoAvailable).isTrue()
        vm.undo(); runCurrent()
        assertThat(ports.undone).containsExactly(2L)
    }

    @Test fun aFailedPhotoNeverShowsTheInternalReason() {
        val (text, args) = quickCaptureEventMessage(QuickCaptureEvent.PhotoFailed("Photo must live in /data/user/0/app/files/x.jpg"))
        assertThat(text).isEqualTo(app.fieldtick.R.string.ft_live_photo_failed)
        assertThat(args).isEmpty()
    }

    @Test fun aFailedUndoIsSaidInTheUserLanguageNotWithAnEnglishWord() {
        // "Something went wrong: undo" put an English word into the Czech and Slovak snackbar.
        val (text, args) = quickCaptureEventMessage(QuickCaptureEvent.UndoFailed)
        assertThat(text).isEqualTo(app.fieldtick.R.string.ft_live_find_undo_failed)
        assertThat(args).isEmpty()
        assertThat(quickCaptureEventMessage(QuickCaptureEvent.Undone)).isEqualTo(app.fieldtick.R.string.ft_live_find_undone to emptyList<String>())
    }
}
