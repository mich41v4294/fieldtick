package app.fieldtick.designsystem

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.ColorDrawable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView

/**
 * Paints the activity window with the theme surface. The window theme follows the *system* night mode, but the app
 * can differ (appearance "Dark" on a light system, the car screen's "Always dark", sunlight mode on a dark system): the
 * window behind Compose would then flash white at start and on rotation, and show through under the keyboard.
 */
@Composable
fun SyncWindowBackground() {
    val view = LocalView.current
    val color = MaterialTheme.colorScheme.surface.toArgb()
    if (view.isInEditMode) return
    SideEffect { view.context.findActivity()?.window?.setBackgroundDrawable(ColorDrawable(color)) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
