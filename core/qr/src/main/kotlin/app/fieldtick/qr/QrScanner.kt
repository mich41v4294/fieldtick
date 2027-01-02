package app.fieldtick.qr

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.fieldtick.android.isGranted
import kotlinx.coroutines.delay
import java.util.concurrent.Executors

/** What a scanner client says about a decoded text. */
sealed interface ScanVerdict {
    /** Valid and used: the scanner stops (the client navigates away). */
    data object Accept : ScanVerdict

    /** Wrong kind of code: show [message] for a moment and keep scanning. */
    data class Reject(val message: String) : ScanVerdict

    /** Not interesting: keep scanning silently. */
    data object Ignore : ScanVerdict
}

/**
 * Full-screen QR scanner: camera permission flow (request, rationale, "open settings" when blocked, no-camera
 * message), live preview with a viewfinder frame, torch toggle (only when the phone has a flash), and large
 * glove-friendly buttons. Pure zxing-core decoding, no Google services.
 *
 * Each distinct code is reported once per 2.5 s through [onDecoded]; the same text seen again within that time is
 * ignored. After [ScanVerdict.Accept] nothing more is reported. Never auto-act on content you did not validate.
 *
 * @param scanSession change it to start scanning again after [ScanVerdict.Accept] (e.g. after a "not found" notice):
 *   the accepted state and the repeat filter are reset.
 * @param extraActions additional large buttons for the bottom row (e.g. "Type the ID instead"), shown whether or
 *   not the camera works.
 */
@Composable
fun QrScannerScreen(
    title: String,
    hint: String,
    onClose: () -> Unit,
    onDecoded: (String) -> ScanVerdict,
    modifier: Modifier = Modifier,
    scanSession: Int = 0,
    extraActions: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val hasCameraHardware = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var granted by remember { mutableStateOf(cameraGranted(context)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        asked = true
    }
    // Coming back from the system settings page.
    LifecycleResumeEffect(Unit) {
        granted = cameraGranted(context)
        onPauseOrDispose {}
    }
    // The camera is not requested on open: the panel below explains why and asks when the user taps "Allow camera".
    val blockedForGood = asked && !granted && activity != null &&
        !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)

    var torch by rememberSaveable { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var cameraFailed by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var done by remember(scanSession) { mutableStateOf(false) }
    var lastText by remember(scanSession) { mutableStateOf<String?>(null) }
    var lastAt by remember(scanSession) { mutableStateOf(0L) }
    val decoded by rememberUpdatedState(onDecoded)
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(message) { if (message != null) { delay(3_000); message = null } }

    val onText: (String) -> Unit = remember(scanSession) {
        { text ->
            val now = SystemClock.elapsedRealtime()
            if (!done && !(text == lastText && now - lastAt < REPEAT_MS)) {
                lastText = text
                lastAt = now
                when (val v = decoded(text)) {
                    ScanVerdict.Accept -> { done = true; haptic.performHapticFeedback(HapticFeedbackType.Confirm) }
                    is ScanVerdict.Reject -> { message = v.message; haptic.performHapticFeedback(HapticFeedbackType.Reject) }
                    ScanVerdict.Ignore -> Unit
                }
            }
        }
    }

    // The screen is black whatever the app theme is: light status-bar icons, or the clock vanishes on a light theme.
    val statusBarActivity = LocalActivity.current
    val statusBarView = LocalView.current
    DisposableEffect(statusBarActivity) {
        val window = statusBarActivity?.window
        if (window == null) {
            onDispose { }
        } else {
            val controller = WindowCompat.getInsetsController(window, statusBarView)
            val wasLight = controller.isAppearanceLightStatusBars
            controller.isAppearanceLightStatusBars = false
            onDispose { controller.isAppearanceLightStatusBars = wasLight }
        }
    }

    val cameraOn = granted && hasCameraHardware && !cameraFailed
    Box(modifier.fillMaxSize().background(Color.Black)) {
        if (cameraOn) {
            CameraPreview(
                torch = torch,
                onFlashUnit = { hasFlash = it },
                onText = onText,
                onFailure = { cameraFailed = true },
                modifier = Modifier.fillMaxSize(),
            )
            Viewfinder(Modifier.fillMaxSize())
        } else {
            NoCameraPanel(
                hasCameraHardware = hasCameraHardware && !cameraFailed,
                blockedForGood = blockedForGood,
                onAllow = { launcher.launch(Manifest.permission.CAMERA) },
                onSettings = { openAppSettings(context) },
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
            )
        }

        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(56.dp),
                colors = IconButtonDefaults.iconButtonColors(containerColor = SCRIM, contentColor = Color.White),
            ) { Icon(Icons.Rounded.Close, stringResource(R.string.qr_close)) }
            Surface(color = SCRIM, shape = MaterialTheme.shapes.large, modifier = Modifier.padding(start = 12.dp)) {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            message?.let {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                ) { Text(it, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) }
            }
            if (cameraOn) {
                Surface(color = SCRIM, shape = MaterialTheme.shapes.large) {
                    Text(hint, color = Color.White, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (cameraOn && hasFlash) {
                    val label = stringResource(if (torch) R.string.qr_torch_off else R.string.qr_torch_on)
                    FilledIconToggleButton(
                        checked = torch,
                        onCheckedChange = { torch = it },
                        modifier = Modifier.size(72.dp).semantics { contentDescription = label },
                    ) { Icon(if (torch) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff, null, Modifier.size(32.dp)) }
                }
                extraActions?.invoke()
            }
        }
    }
}

@Composable
private fun NoCameraPanel(
    hasCameraHardware: Boolean,
    blockedForGood: Boolean,
    onAllow: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Rounded.NoPhotography, null, Modifier.size(64.dp), tint = Color.White)
        Text(
            stringResource(if (hasCameraHardware) R.string.qr_permission_title else R.string.qr_no_camera_title),
            color = Color.White, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            stringResource(
                when {
                    !hasCameraHardware -> R.string.qr_no_camera_body
                    blockedForGood -> R.string.qr_permission_blocked_body
                    else -> R.string.qr_permission_body
                },
            ),
            color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
        )
        if (hasCameraHardware) {
            if (blockedForGood) {
                Button(onClick = onSettings, modifier = Modifier.padding(top = 4.dp), contentPadding = BIG_PADDING) {
                    Text(stringResource(R.string.qr_open_settings))
                }
            } else {
                Button(onClick = onAllow, modifier = Modifier.padding(top = 4.dp), contentPadding = BIG_PADDING) {
                    Text(stringResource(R.string.qr_allow_camera))
                }
            }
        }
    }
}

private val BIG_PADDING = androidx.compose.foundation.layout.PaddingValues(horizontal = 28.dp, vertical = 18.dp)
private val SCRIM = Color.Black.copy(alpha = 0.55f)
private const val REPEAT_MS = 2_500L

/** Four corner brackets around the middle of the screen: where to hold the code. Decorative. */
@Composable
private fun Viewfinder(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val side = size.minDimension * 0.68f
        val left = (size.width - side) / 2f
        val top = (size.height - side) / 2f - size.height * 0.04f
        val arm = side * 0.18f
        val stroke = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(Color.White, Offset(x, y), Offset(x + dx * arm, y), stroke.width, StrokeCap.Round)
            drawLine(Color.White, Offset(x, y), Offset(x, y + dy * arm), stroke.width, StrokeCap.Round)
        }
        corner(left, top, 1f, 1f)
        corner(left + side, top, -1f, 1f)
        corner(left, top + side, 1f, -1f)
        corner(left + side, top + side, -1f, -1f)
    }
}

/** CameraX preview + luminance analysis (zxing) bound to the lifecycle. Assumes the permission is granted. */
@Composable
private fun CameraPreview(
    torch: Boolean,
    onFlashUnit: (Boolean) -> Unit,
    onText: (String) -> Unit,
    onFailure: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember(context) { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    var camera by remember { mutableStateOf<Camera?>(null) }
    val textCallback by rememberUpdatedState(onText)
    val flashCallback by rememberUpdatedState(onFlashUnit)
    val failureCallback by rememberUpdatedState(onFailure)

    DisposableEffect(lifecycleOwner, previewView) {
        val main = ContextCompat.getMainExecutor(context)
        val executor = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(context)
        var disposed = false
        var provider: ProcessCameraProvider? = null
        var preview: Preview? = null
        var analysis: ImageAnalysis? = null
        future.addListener({
            if (disposed) return@addListener
            try {
                val p = future.get()
                val selector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build()
                val pv = Preview.Builder().setResolutionSelector(selector).build().also { it.surfaceProvider = previewView.surfaceProvider }
                val an = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                ResolutionStrategy(android.util.Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                            )
                            .build(),
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                var frame = 0
                an.setAnalyzer(executor) { image: ImageProxy ->
                    try {
                        val plane = image.planes[0]
                        val buffer = plane.buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        // Light-on-dark codes are rarer: try them on every third frame only.
                        val text = QrDecoder.decode(bytes, image.width, image.height, plane.rowStride, tryInverted = frame++ % 3 == 2)
                        if (text != null) main.execute { if (!disposed) textCallback(text) }
                    } catch (_: Exception) {
                        // A bad frame is skipped; the next one is analysed.
                    } finally {
                        image.close()
                    }
                }
                val c = p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, pv, an)
                provider = p
                preview = pv
                analysis = an
                camera = c
                flashCallback(c.cameraInfo.hasFlashUnit())
            } catch (e: Exception) {
                failureCallback()
            }
        }, main)
        onDispose {
            disposed = true
            analysis?.clearAnalyzer()
            runCatching { provider?.unbind(*listOfNotNull(preview, analysis).toTypedArray()) }
            executor.shutdown()
            camera = null
        }
    }
    LaunchedEffect(camera, torch) { camera?.cameraControl?.enableTorch(torch) }
    AndroidView(factory = { previewView }, modifier = modifier)
}

private fun cameraGranted(context: Context): Boolean =
    context.isGranted(Manifest.permission.CAMERA)

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
