package app.fieldtick.ui.map

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import app.fieldtick.groupui.port.GroupActionResult
import kotlinx.coroutines.CancellationException

/**
 * "Keep" on a friend's find in the map callout: on success the callout's button turns into "Kept" from the group state; a failure
 * is said in a snackbar with "Try again", which runs the keep once more (until it works or the snackbar is dismissed).
 */
internal suspend fun keepFindWithRetry(snackbar: SnackbarHostState, message: String, retryLabel: String, keep: suspend () -> GroupActionResult) {
    while (true) {
        val r = try { keep() } catch (e: CancellationException) { throw e } catch (_: Exception) { GroupActionResult.Failed }
        if (r is GroupActionResult.Done) return
        val answer = snackbar.showSnackbar(message, actionLabel = retryLabel, withDismissAction = true)
        if (answer != SnackbarResult.ActionPerformed) return
    }
}
