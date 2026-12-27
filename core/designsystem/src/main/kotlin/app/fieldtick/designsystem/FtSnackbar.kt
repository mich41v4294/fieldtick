package app.fieldtick.designsystem

import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity

/** Font scale above which a snackbar puts its action below the message instead of beside it. */
internal const val SNACKBAR_STACK_FONT_SCALE = 1.15f

/** True when the snackbar action must sit on its own line (large text would otherwise squeeze the message into a narrow column). */
@Composable
fun snackbarActionOnNewLine(): Boolean = LocalDensity.current.fontScale > SNACKBAR_STACK_FONT_SCALE

/** The app's snackbar: wraps at word boundaries and stacks the action under the text at large font scales. */
@Composable
fun FtSnackbar(data: SnackbarData, modifier: Modifier = Modifier) {
    Snackbar(data, modifier, actionOnNewLine = snackbarActionOnNewLine())
}

/** Shared snackbar host; use instead of the bare Material host so every screen lays out well at large text. */
@Composable
fun FtSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    snackbar: @Composable (SnackbarData) -> Unit = { FtSnackbar(it) },
) {
    SnackbarHost(hostState, modifier, snackbar)
}
