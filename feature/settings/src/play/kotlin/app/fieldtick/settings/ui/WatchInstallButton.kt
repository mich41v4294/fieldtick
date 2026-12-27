package app.fieldtick.settings.ui

import androidx.compose.runtime.Composable

/**
 * Google Play builds: no "Install on watch" button — Play keeps installs and updates with Play.
 * Twin of the sideload source set's composable of the same name.
 */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun WatchInstallButton(onClick: () -> Unit) = Unit
