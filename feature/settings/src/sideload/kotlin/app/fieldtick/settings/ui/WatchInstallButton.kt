package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.settings.R

/** Settings › Watch "Install on watch" (sideload builds: installs/updates the watch app from the phone). */
@Composable
internal fun WatchInstallButton(onClick: () -> Unit) {
    FtSecondaryButton(onClick = onClick) {
        Icon(Icons.Rounded.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text(stringResource(R.string.watch_install))
    }
}
