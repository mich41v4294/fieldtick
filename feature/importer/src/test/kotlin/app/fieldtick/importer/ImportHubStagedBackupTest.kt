package app.fieldtick.importer

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A staged backup is not "imported": the hub says so instead of "Done: 1 imported". */
class ImportHubStagedBackupTest {
    private fun done(staged: Boolean) = ImportQueueItem(
        id = if (staged) "b" else "g",
        displayName = "x",
        status = ImportItemStatus.Done(ImportResult.Success(ImportKind.UNKNOWN, "t", "m", requiresRestartConfirm = staged)),
    )

    @Test fun onlyStagedBackupsGetTheRestoreWording() {
        val state = ImportHubUiState(items = listOf(done(staged = true)), finished = true)
        assertThat(state.stagedBackupCount).isEqualTo(1)
        assertThat(state.onlyStagedBackups).isTrue()
    }

    @Test fun aMixedQueueKeepsTheImportedCount() {
        val state = ImportHubUiState(items = listOf(done(staged = true), done(staged = false)), finished = true)
        assertThat(state.onlyStagedBackups).isFalse()
        assertThat(state.doneCount).isEqualTo(2)
    }

    @Test fun notFinishedIsNeverStaged() {
        assertThat(ImportHubUiState(items = listOf(done(staged = true)), finished = false).onlyStagedBackups).isFalse()
    }
}
