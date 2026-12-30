package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.settings.R
import app.fieldtick.designsystem.FtDialogConfirmButton

/** Asset folder the app build fills with NOTICE, LICENSE and third_party_licenses (see app/build.gradle.kts). */
private const val LICENCE_ASSET_DIR = "licenses"

/** Reads the licence texts shipped in the APK assets, in a stable order; empty when the build did not bundle them. */
internal fun readLicenceTexts(list: () -> Array<String>?, open: (String) -> java.io.InputStream): List<String> {
    val names = list().orEmpty().filter { it.endsWith(".txt") || it == "NOTICE" || it == "LICENSE" }
    val ordered = names.sortedWith(compareBy({ if (it == "NOTICE") 0 else if (it == "LICENSE") 1 else 2 }, { it }))
    return ordered.flatMap { name ->
        val body = runCatching { open("$LICENCE_ASSET_DIR/$name").bufferedReader().use { it.readText() } }.getOrNull().orEmpty()
        listOf("== $name ==") + body.split(Regex("\\n\\s*\\n")).map { it.trimEnd() }.filter { it.isNotBlank() }
    }
}

/** Full NOTICE and licence texts, so the binary distribution itself carries the notices the licences require. */
@Composable
internal fun LicenceTextsDialog(onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val blocks = remember(assets) { readLicenceTexts({ assets.list(LICENCE_ASSET_DIR) }, { assets.open(it) }) }
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.about_texts_title)) },
        text = {
            if (blocks.isEmpty()) {
                Text(stringResource(R.string.about_texts_missing))
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    items(blocks) { block ->
                        val heading = block.startsWith("== ") && block.endsWith(" ==")
                        Text(
                            block,
                            style = if (heading) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodySmall,
                            fontFamily = if (heading) null else FontFamily.Monospace,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
            }
        },
        confirmButton = { FtDialogConfirmButton(onClick = onDismiss) { Text(stringResource(R.string.about_texts_close)) } },
    )
}
