package app.fieldtick.lan

import android.Manifest
import android.app.Application
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.AppGraph
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.lan.GenericJsonHttpDriver
import app.fieldtick.detector.lan.URadMonitorDriver
import app.fieldtick.engine.SurveyClock
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.LinkKind
import app.fieldtick.session.LinkProblem
import app.fieldtick.session.Target
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executor
import javax.net.SocketFactory

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LanAndroidHelpersTest {

    @Test
    fun localNetworkPermissionGatingApi36VsApi37() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)

        // API 36: INTERNET alone is sufficient, no runtime request, no picker.
        assertThat(LocalNetworkPermission.isPermissionRequired(sdkInt = 36)).isFalse()
        assertThat(LocalNetworkPermission.requiredRuntimePermissions(sdkInt = 36)).isEmpty()
        assertThat(LocalNetworkPermission.shouldUseNsdPicker(sdkInt = 36)).isFalse()

        shadowApp.denyPermissions(LocalNetworkPermission.PERMISSION_ACCESS_LOCAL_NETWORK)
        shadowApp.grantPermissions(Manifest.permission.INTERNET)
        assertThat(LocalNetworkPermission.isGranted(app, sdkInt = 36)).isTrue()

        // API 37: requires ACCESS_LOCAL_NETWORK and uses NSD picker.
        assertThat(LocalNetworkPermission.isPermissionRequired(sdkInt = 37)).isTrue()
        assertThat(LocalNetworkPermission.requiredRuntimePermissions(sdkInt = 37))
            .containsExactly(LocalNetworkPermission.PERMISSION_ACCESS_LOCAL_NETWORK)
        assertThat(LocalNetworkPermission.shouldUseNsdPicker(sdkInt = 37)).isTrue()
        assertThat(LocalNetworkPermission.isGranted(app, sdkInt = 37)).isFalse()

        shadowApp.grantPermissions(LocalNetworkPermission.PERMISSION_ACCESS_LOCAL_NETWORK)
        assertThat(LocalNetworkPermission.isGranted(app, sdkInt = 37)).isTrue()
    }

    @Test
    fun nsdDiscoveryGatesPickerOnApi37() {
        val calls = mutableListOf<String>()
        val backend = object : NsdDiscoveryBackend {
            override fun discoverWithPicker(serviceType: String, executor: Executor, listener: NsdManager.DiscoveryListener) {
                calls += "picker:$serviceType"
            }

            override fun discoverLegacy(serviceType: String, listener: NsdManager.DiscoveryListener) {
                calls += "legacy:$serviceType"
            }

            override fun stop(listener: NsdManager.DiscoveryListener) {
                calls += "stop"
            }
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
        }

        val api36 = NsdDiscoveryHelper(backend, sdkInt = 36)
        assertThat(api36.startDiscovery("_http._tcp", listener)).isEqualTo(NsdDiscoveryMode.LEGACY_DISCOVERY)

        val api37 = NsdDiscoveryHelper(backend, sdkInt = 37)
        assertThat(api37.startDiscovery("_http._tcp", listener)).isEqualTo(NsdDiscoveryMode.PICKER_API_37)

        assertThat(calls).containsExactly("legacy:_http._tcp", "picker:_http._tcp").inOrder()
    }

    @Test
    fun deviceSessionSurfacesLanPermissionDeniedWithoutFastRetry() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var attempts = 0
        val failingFactory = object : SocketFactory() {
            private fun fail(): Nothing {
                attempts++
                throw SecurityException("ACCESS_LOCAL_NETWORK denied")
            }
            override fun createSocket(): Socket = fail()
            override fun createSocket(host: String?, port: Int): Socket = fail()
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = fail()
            override fun createSocket(host: InetAddress?, port: Int): Socket = fail()
            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = fail()
        }
        val clock = object : SurveyClock {
            override fun elapsedMs() = 1_000_000L + testScheduler.currentTime
            override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
        }
        val session = DeviceSession(
            context = app,
            scope = backgroundScope,
            clock = clock,
            drivers = DriverRegistry(AppGraph.DRIVERS()),
            captureDir = { null },
            lanSocketFactory = { failingFactory },
            lanPermissionCheck = { true },
        )
        session.start(Target.Lan(host = "192.0.2.76", port = 7601, name = "KC761 LAN", driverId = "kc761"))
        runCurrent()
        // Wait briefly for Dispatchers.IO connect attempt to deliver PermissionLost.
        val deadline = System.currentTimeMillis() + 3_000
        while (session.state.value.problem == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            runCurrent()
        }
        val problem = session.state.value.problem
        assertThat(problem).isInstanceOf(LinkProblem.PermissionDenied::class.java)
        assertThat((problem as LinkProblem.PermissionDenied).link).isEqualTo(LinkKind.LAN)
        val countAfterFailure = attempts

        advanceTimeBy(30_000)
        runCurrent()
        assertThat(attempts).isEqualTo(countAfterFailure)
        session.stop()
        runCurrent()
    }

    @Test
    fun networkLossPausesLanReconnectAndRecoveryResumesIt() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var attempts = 0
        val failingFactory = object : SocketFactory() {
            private fun fail(): Nothing {
                attempts++
                throw IOException("network down")
            }
            override fun createSocket(): Socket = fail()
            override fun createSocket(host: String?, port: Int): Socket = fail()
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = fail()
            override fun createSocket(host: InetAddress?, port: Int): Socket = fail()
            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = fail()
        }
        val clock = object : SurveyClock {
            override fun elapsedMs() = 1_000_000L + testScheduler.currentTime
            override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
        }
        val session = DeviceSession(
            context = app,
            scope = backgroundScope,
            clock = clock,
            drivers = DriverRegistry(AppGraph.DRIVERS()),
            captureDir = { null },
            lanSocketFactory = { failingFactory },
            lanPermissionCheck = { true },
        )
        fun await(condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 5_000
            while (!condition() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
                runCurrent()
            }
            assertThat(condition()).isTrue()
        }

        session.start(Target.Lan(host = "192.0.2.76", port = 7601, name = "KC761 LAN", driverId = "kc761"))
        await { attempts > 0 && session.state.value.lastError != null }
        session.onNetworkStateChanged(false)
        await { session.state.value.problem is LinkProblem.NetworkUnavailable }
        val pausedAttempts = attempts

        advanceTimeBy(29_000)
        runCurrent()
        assertThat(attempts).isEqualTo(pausedAttempts)

        session.onNetworkStateChanged(true)
        await { attempts > pausedAttempts }
        assertThat(session.state.value.networkAvailable).isTrue()
        session.stop()
        runCurrent()
    }

    @Test
    fun lanDriversAreRegisteredInAppGraph() {
        val registry = DriverRegistry(AppGraph.DRIVERS())
        assertThat(registry.byId(URadMonitorDriver.ID)).isNotNull()
        assertThat(registry.byId(GenericJsonHttpDriver.ID)).isNotNull()
    }

    @Test
    fun wifiStreamLockIsIdempotent() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val lock = WifiStreamLock(app)
        lock.setStreaming(true)
        lock.setStreaming(true)
        lock.setStreaming(false)
        lock.close()
        assertThat(lock.isHeld).isFalse()
    }
}
