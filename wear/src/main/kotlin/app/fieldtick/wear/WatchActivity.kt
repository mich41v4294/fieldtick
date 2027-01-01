package app.fieldtick.wear

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AnimatedPage
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.ScreenScaffold
import app.fieldtick.android.isGranted
import app.fieldtick.wear.ui.ActionsScreen
import app.fieldtick.wear.ui.AmbientUi
import app.fieldtick.wear.ui.CapFontScale
import app.fieldtick.wear.ui.FieldTickTheme
import app.fieldtick.wear.ui.LiveScreen
import app.fieldtick.wear.ui.LocalAmbient
import app.fieldtick.wear.ui.NotificationRationale
import app.fieldtick.wear.faces.WatchFacePushSupport
import app.fieldtick.wear.faces.WatchFaces
import app.fieldtick.wear.ui.StatusScreen
import app.fieldtick.wear.ui.WatchFacesScreen
import app.fieldtick.wear.ui.WatchTimeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Watch app: LIVE (big value, gauge, sparkline) · ACTIONS · STATUS · WATCH FACES (Wear OS 6+ only), swiped horizontally.
 * Supports always-on ambient mode (LIVE only, outline text, ~1 update per minute).
 */
class WatchActivity : ComponentActivity() {
    private var ambientUi by mutableStateOf(AmbientUi())

    private val ambientCallback = object : AmbientLifecycleObserver.AmbientLifecycleCallback {
        override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
            ambientUi = AmbientUi(
                ambient = true,
                burnInProtection = ambientDetails.burnInProtectionRequired,
                lowBit = ambientDetails.deviceHasLowBitAmbient,
                tick = ambientUi.tick + 1,
            )
        }

        override fun onUpdateAmbient() {
            ambientUi = ambientUi.copy(tick = ambientUi.tick + 1)
        }

        override fun onExitAmbient() {
            ambientUi = AmbientUi(tick = ambientUi.tick + 1)
        }
    }

    private val ambientObserver = AmbientLifecycleObserver(this, ambientCallback)

    /** Set by the phone's "Watch faces" row (deep link); [WatchApp] brings that page to the front once, then clears it. */
    private var showFacesPage by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showFacesPage = WatchPages.isFacesIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(ambientObserver)
        WatchNotifications.ensureChannels(this)
        AlarmCenter.load(this)
        val prefs = WatchPrefs.get(this)
        showFacesPage = WatchPages.isFacesIntent(intent)
        // The watch relays the phone's alarms as notifications, so it asks for the permission at launch; a one-screen
        // rationale comes first (the system dialog alone would not say why).
        var rationale by mutableStateOf(needsNotificationRationale(prefs))
        setContent {
            FieldTickTheme {
                CompositionLocalProvider(LocalAmbient provides ambientUi) {
                    if (rationale) {
                        NotificationRationale(
                            onContinue = {
                                rationale = false
                                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                            },
                            onNotNow = {
                                prefs.notificationRationaleSnoozedUntilMs = System.currentTimeMillis() + RATIONALE_SNOOZE_MS
                                rationale = false
                            },
                        )
                    } else {
                        WatchApp(prefs, showFacesPage = showFacesPage, onFacesPageShown = { showFacesPage = false })
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // An unacknowledged serious alarm always takes over while the app is in front.
                AlarmCenter.active.collect { a ->
                    if (AlarmCenter.needsScreen(a)) {
                        startActivity(Intent(this@WatchActivity, AlarmActivity::class.java))
                    }
                }
            }
        }
    }

    private fun needsNotificationRationale(prefs: WatchPrefs): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !isGranted(Manifest.permission.POST_NOTIFICATIONS) &&
            System.currentTimeMillis() >= prefs.notificationRationaleSnoozedUntilMs

    override fun onResume() {
        super.onResume()
        // Foreground start is always allowed; covers the case where a background start was refused.
        if (LiveStore.armed && LiveStore.guardState.value != GuardState.RUNNING) {
            Log.i("FieldTick", "arming guard from foreground")
            WatchGuardService.tryStart(this, fromForeground = true)
        }
        lifecycleScope.launch { PhoneLink.refresh(applicationContext) }
        // Also at every start (besides the package-replaced receiver): brings an installed face to the bundled version.
        lifecycleScope.launch(Dispatchers.IO) { WatchFaces.updateInstalled(applicationContext) }
    }
}

/** Pager pages that something outside the pager can ask for. */
object WatchPages {
    /** Index of the Watch faces page (only present where Watch Face Push exists). */
    const val FACES = 3

    /** The phone's "Watch faces" row opens the app with [app.fieldtick.wearbridge.WearPaths.OPEN_FACES_URI]. */
    fun isFacesIntent(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_VIEW && intent.data?.toString() == app.fieldtick.wearbridge.WearPaths.OPEN_FACES_URI
}

/** "Not now" on the notification rationale: ask again after this long (the Status page offers it any time). */
private const val RATIONALE_SNOOZE_MS = 3L * 24 * 60 * 60 * 1000

@Composable
fun WatchApp(prefs: WatchPrefs, showFacesPage: Boolean = false, onFacesPageShown: () -> Unit = {}) {
    val amb = LocalAmbient.current
    // The Watch faces page exists only where Watch Face Push does (Wear OS 6+); older watches keep the three pages.
    val facesPage = remember { WatchFacePushSupport.isSupported() }
    val pagerState = rememberPagerState(pageCount = { if (facesPage) 4 else 3 })
    LaunchedEffect(showFacesPage, facesPage) {
        if (showFacesPage) {
            if (facesPage) pagerState.scrollToPage(WatchPages.FACES)
            onFacesPageShown()
        }
    }
    // The clock is on every page, ambient included (the LIVE gauge leaves the top of the ring free for it).
    AppScaffold(timeText = { WatchTimeText() }) {
        // The phone's pinpoint mode takes the whole screen while it runs (not in ambient: the always-on view stays minimal).
        app.fieldtick.wear.ui.PinpointHost(ambient = amb.ambient) {
        if (amb.ambient) {
            // Always-on: only the low-power LIVE view.
            ScreenScaffold { _ -> CapFontScale { LiveScreen(prefs) } }
        } else {
            HorizontalPagerScaffold(pagerState = pagerState) {
                HorizontalPager(state = pagerState) { page ->
                    // The pager keeps a neighbour page composed: only the page in front runs its 1-s clock, and every
                    // page while a swipe is under way (so it is up to date by the time it shows).
                    val inFront = pagerState.currentPage == page || pagerState.isScrollInProgress
                    AnimatedPage(pageIndex = page, pagerState = pagerState) {
                        when (page) {
                            0 -> ScreenScaffold { _ -> CapFontScale { LiveScreen(prefs) } }
                            1 -> ActionsScreen(prefs, inFront)
                            2 -> StatusScreen(inFront)
                            WatchPages.FACES -> WatchFacesScreen()
                            else -> Unit
                        }
                    }
                }
            }
        }
        }
    }
}
