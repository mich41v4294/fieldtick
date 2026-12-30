package app.fieldtick.ui.records

import app.fieldtick.designsystem.FtSnackbarHost
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.data.storage.FileStore
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.sessions.photo.DecodingPhotoLoader
import app.fieldtick.sessions.photo.LocalPhotoLoader
import app.fieldtick.sessions.photo.PhotoLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What the records routes need. Production: [RecordsServices.get]; tests provide fakes through [LocalRecordsDeps]. */
class RecordsDeps(
    val store: RecordsStore,
    val files: FileStore,
    val device: SpectrumDevice,
    val prefs: RecordsPrefs,
    val photoLoader: PhotoLoader,
    val appScope: CoroutineScope,
    val contentResolver: ContentResolver?,
    val dispatchers: RecordsDispatchers = RecordsDispatchers(),
    /** Voice notes on finds; null in previews and tests that do not offer them. */
    val voice: app.fieldtick.voice.VoiceControls? = null,
    /** Other members' data of a group outing for exports and consent lines; [NoGroupShare] in previews and tests. */
    val groupShare: GroupShareSource = NoGroupShare,
    /** People, tracks and finds of group outings for Records (chips, the Group section, Keep, trip files). */
    val groupRecords: GroupRecordsSource = NoGroupRecords,
    /** Brother label printing and the label sheet's remembered choices; null in previews and tests (PDF / print dialog only). */
    val labelPrint: app.fieldtick.sessions.model.LabelPrintPort? = null,
)

/** Overrides the production [RecordsDeps] (tests, previews). */
val LocalRecordsDeps = staticCompositionLocalOf<RecordsDeps?> { null }

/** Process-wide production wiring over `AppGraph` (one photo cache, one prefs file). */
object RecordsServices {
    @Volatile private var instance: RecordsDeps? = null

    fun get(context: Context): RecordsDeps = instance ?: synchronized(this) {
        instance ?: run {
            val app = context.applicationContext as FieldTickApp
            val g = app.graph
            RecordsDeps(
                store = FieldTickRecordsStore(g.data, g.groupFindSync),
                files = g.data.files,
                device = object : SpectrumDevice {
                    // Lazy: the engine is only built when the spectrum screen actually needs it.
                    override val state get() = g.state
                    override suspend fun read(accumulated: Boolean) = g.commands.readSpectrum(accumulated)
                    override suspend fun reset() = g.commands.resetSpectrum()
                    override suspend fun saveSnapshot(name: String, isBackground: Boolean, accumulated: Boolean) =
                        g.commands.saveSpectrumSnapshot(name, isBackground, accumulated)
                },
                prefs = SharedRecordsPrefs(app),
                photoLoader = DecodingPhotoLoader(app.contentResolver),
                appScope = g.appScope,
                contentResolver = app.contentResolver,
                voice = g.voiceNotes,
                groupShare = g.groupShare,
                groupRecords = CoreGroupRecords(core = { g.groupCore }),
                labelPrint = g.labelPrint,
            ).also { instance = it }
        }
    }
}

@Composable
internal fun rememberRecordsDeps(): RecordsDeps {
    LocalRecordsDeps.current?.let { return it }
    val ctx = LocalContext.current.applicationContext
    return remember(ctx) { RecordsServices.get(ctx) }
}

/**
 * Hosts a records screen: provides the photo loader the feature screens read (the sunlight flag comes from
 * `FieldTickTheme`), and overlays a snackbar host (the feature screens keep theirs private).
 */
@Composable
internal fun RecordsHost(
    deps: RecordsDeps,
    snackbar: SnackbarHostState,
    content: @Composable BoxScope.() -> Unit,
) {
    CompositionLocalProvider(
        LocalPhotoLoader provides deps.photoLoader,
        app.fieldtick.sessions.ui.LocalLabelPrint provides deps.labelPrint,
    ) {
        Box(Modifier.fillMaxSize()) {
            content()
            FtSnackbarHost(
                snackbar,
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 8.dp, vertical = 16.dp),
            )
        }
    }
}

/** SAF "create document" with the MIME type chosen per call: input = (suggested name, mime). */
class CreateDocumentFor : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.second)
            .putExtra(Intent.EXTRA_TITLE, input.first)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = if (resultCode == Activity.RESULT_OK) intent?.data else null
}

/**
 * Executes a ViewModel's [RecordsEffect]s with the Activity: share sheets, SAF save, browser, clipboard,
 * snackbars. Every launch is guarded (no app for the intent → snackbar, never a crash).
 */
@Composable
internal fun RecordsEffects(
    effects: Flow<RecordsEffect>,
    snackbar: SnackbarHostState,
    files: FileStore,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val currentOnBack by rememberUpdatedState(onBack)
    // Survives the SAF activity killing our process: the export stays in cacheDir/exports.
    var pendingSave by rememberSaveable { mutableStateOf<String?>(null) }

    fun toast(res: Int, vararg args: String) {
        scope.launch { snackbar.showSnackbar(resources.getString(res, *args)) }
    }

    val saveLauncher = rememberLauncherForActivityResult(CreateDocumentFor()) { uri ->
        val path = pendingSave
        pendingSave = null
        if (uri == null || path == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    // "wt" truncates; some providers only accept "w" (fine for a freshly created document).
                    val out = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                        ?: context.contentResolver.openOutputStream(uri, "w")
                        ?: throw java.io.IOException("No output stream for $uri")
                    out.use { o -> File(path).inputStream().use { it.copyTo(o) } }
                }.onFailure { Log.w("Records", "save failed", it) }.isSuccess
            }
            if (ok) toast(R.string.rec_saved) else toast(R.string.rec_error_save)
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Only while started: an activity started from the background is blocked; the channel keeps the effect.
    LaunchedEffect(effects, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        effects.collect { e ->
            when (e) {
                is RecordsEffect.Message -> toast(e.res, *e.args.toTypedArray())
                is RecordsEffect.ShareFile -> {
                    // FileProvider resolves canonical paths (disk reads): not on the main thread.
                    // runCatching would swallow the collector's cancellation (screen left mid-share): rethrow it.
                    val uri = runCatchingCancellable { withContext(Dispatchers.IO) { files.uriFor(e.file) } }
                        .onFailure { if (it is CancellationException) throw it }
                    val ok = runCatching {
                        val uri = uri.getOrThrow()
                        val send = Intent(Intent.ACTION_SEND)
                            .setType(e.mime)
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        send.clipData = ClipData.newRawUri(e.file.name, uri)
                        e.subject?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
                        e.text?.let { send.putExtra(Intent.EXTRA_TEXT, it.replace("\u2060", "")) }
                        context.startActivity(app.fieldtick.ui.share.ShareChooser.create(context, send))
                    }.onFailure { if (it is CancellationException) throw it; Log.w("Records", "share failed", it) }.isSuccess
                    if (!ok) toast(R.string.rec_error_no_app)
                }
                is RecordsEffect.ShareFiles -> {
                    val ok = runCatchingCancellable {
                        val uris = withContext(Dispatchers.IO) { ArrayList(e.files.map { files.uriFor(it) }) }
                        val send = Intent(Intent.ACTION_SEND_MULTIPLE)
                            .setType(e.mime)
                            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        send.clipData = ClipData.newRawUri(e.files.first().name, uris.first()).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
                        context.startActivity(app.fieldtick.ui.share.ShareChooser.create(context, send))
                    }.onFailure { if (it is CancellationException) throw it; Log.w("Records", "share failed", it) }.isSuccess
                    if (!ok) toast(R.string.rec_error_no_app)
                }
                is RecordsEffect.PrintFile -> {
                    val ok = runCatching {
                        val pm = context.getSystemService(android.print.PrintManager::class.java) ?: error("no print service")
                        val job = e.jobName ?: resources.getString(R.string.lbl_print_job)
                        pm.print(job, app.fieldtick.qr.label.LabelOutput.printAdapter(e.file, job, e.pages), app.fieldtick.qr.label.LabelOutput.printAttributes(e.format))
                    }.onFailure { if (it is CancellationException) throw it; Log.w("Records", "print failed", it) }.isSuccess
                    if (!ok) toast(R.string.rec_error_no_app)
                }
                is RecordsEffect.SaveFile -> {
                    pendingSave = e.file.absolutePath
                    try {
                        saveLauncher.launch(e.suggestedName to e.mime)
                    } catch (x: ActivityNotFoundException) {
                        pendingSave = null
                        toast(R.string.rec_error_no_app)
                    }
                }
                is RecordsEffect.OpenUrl -> {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.url)).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (x: ActivityNotFoundException) {
                        toast(R.string.rec_error_no_browser)
                    }
                }
                is RecordsEffect.CopyText -> {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(e.label, e.text.replace("\u2060", "")))
                    toast(R.string.rec_copied)
                }
                RecordsEffect.Back -> currentOnBack()
            }
        }
        }
    }
}
