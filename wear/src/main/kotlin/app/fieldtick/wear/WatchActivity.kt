package app.fieldtick.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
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
import androidx.wear.compose.material3.TimeText
import app.fieldtick.wear.ui.ActionsScreen
import app.fieldtick.wear.ui.AmbientUi
import app.fieldtick.wear.ui.FieldTickTheme
import app.fieldtick.wear.ui.LiveScreen
import app.fieldtick.wear.ui.LocalAmbient
import app.fieldtick.wear.ui.StatusScreen
import kotlinx.coroutines.launch

/**
 * Watch app: LIVE (big value, gauge, sparkline) · ACTIONS · STATUS, swiped horizontally.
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(ambientObserver)
        WatchNotifications.ensureChannels(this)
        AlarmCenter.load(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val prefs = WatchPrefs.get(this)
        setContent {
            FieldTickTheme {
                CompositionLocalProvider(LocalAmbient provides ambientUi) {
                    WatchApp(prefs)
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

    override fun onResume() {
        super.onResume()
        // Foreground start is always allowed; covers the case where a background start was refused.
        if (LiveStore.armed && LiveStore.guardState.value != GuardState.RUNNING) {
            Log.i("FieldTick", "arming guard from foreground")
            WatchGuardService.tryStart(this, fromForeground = true)
        }
        lifecycleScope.launch { PhoneLink.refresh(applicationContext) }
    }
}

@Composable
fun WatchApp(prefs: WatchPrefs) {
    val amb = LocalAmbient.current
    val pagerState = rememberPagerState(pageCount = { 3 })
    AppScaffold(timeText = { if (!amb.ambient) TimeText() }) {
        if (amb.ambient) {
            // Always-on: only the low-power LIVE view (it draws its own minute clock).
            ScreenScaffold(timeText = {}) { _ -> LiveScreen(prefs) }
        } else {
            HorizontalPagerScaffold(pagerState = pagerState) {
                HorizontalPager(state = pagerState) { page ->
                    AnimatedPage(pageIndex = page, pagerState = pagerState) {
                        when (page) {
                            // The gauge uses the full ring, so LIVE hides the curved time text.
                            0 -> ScreenScaffold(timeText = {}) { _ -> LiveScreen(prefs) }
                            1 -> ActionsScreen(prefs)
                            else -> StatusScreen()
                        }
                    }
                }
            }
        }
    }
}
