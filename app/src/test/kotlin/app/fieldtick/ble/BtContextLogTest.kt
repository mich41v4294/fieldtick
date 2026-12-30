package app.fieldtick.ble

import android.app.Application
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class BtContextLogTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val adapter = ctx.getSystemService(BluetoothManager::class.java).adapter
    private val detector = "02:00:5E:00:00:01"
    private val phoneA = "02:00:5E:00:00:0A"
    private val phoneB = "02:00:5E:00:00:0B"

    private var now = 10_000L
    private var music: Boolean? = false
    private val lines = mutableListOf<String>()
    private val log = BtContextLog({ now }, { music }, { lines += it })

    private fun dev(a: String) = adapter.getRemoteDevice(a)
    private fun acl(up: Boolean, a: String, transport: Int = 2) {
        val i = Intent(if (up) BluetoothDevice.ACTION_ACL_CONNECTED else BluetoothDevice.ACTION_ACL_DISCONNECTED)
            .putExtra("android.bluetooth.device.extra.TRANSPORT", transport)
        log.onIntent(i, detector, dev(a))
    }

    @Test fun labelsAreStableAcrossConnectAndDisconnect() {
        acl(true, phoneA); now += 3_400; acl(false, phoneA)
        now += 5_000; acl(true, phoneB); now += 5_000; acl(true, phoneA)
        val text = lines.joinToString("\n")
        assertThat(text).contains("another device #1 connected (LE link")
        assertThat(text).contains("another device #1 disconnected (LE link, after 3.4\u00A0s)")
        assertThat(text).contains("another device #2 connected")
        assertThat(lines.last()).contains("#1 connected")
    }

    @Test fun theDetectorsOwnLinkIsNotLabelled() {
        acl(true, detector)
        assertThat(lines).contains("Bluetooth: the detector connected (LE link)")
        assertThat(lines.none { it.contains("#") }).isTrue()
    }

    @Test fun identicalEventsWithinTwoSecondsAreCoalesced() {
        acl(true, phoneA); now += 500; acl(true, phoneA); now += 500; acl(true, phoneA)
        assertThat(lines.count { it.contains("#1 connected") }).isEqualTo(1)
        now += 2_000; acl(true, phoneA)
        assertThat(lines.count { it.contains("#1 connected") }).isEqualTo(2)
    }

    @Test fun linesAreCappedPerMinuteAndTheSuppressedCountIsReported() {
        // Alternating events 2.5 s apart are never coalesced; 40 of them in ~100 s -> the cap bites within a minute.
        repeat(40) { n -> acl(n % 2 == 0, phoneA); now += 1_000 }
        val within = lines.filter { it.contains("another device") }
        assertThat(within.size).isLessThan(40)
        now += 61_000
        acl(true, phoneB)
        assertThat(lines.any { it.contains("context lines suppressed") }).isTrue()
        assertThat(lines.last()).contains("#2 connected")
        // No window of 60 s ever holds more than the cap.
        assertThat(lines.size).isAtMost(2 * BtContextLog.MAX_LINES_PER_MINUTE + 3)
    }

    @Test fun aStallWritesOneSummaryOfTheLastMinute() {
        acl(true, phoneA)
        now += 30_000
        log.onIntent(Intent(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED).putExtra(BluetoothA2dp.EXTRA_STATE, BluetoothA2dp.STATE_PLAYING), detector, dev(phoneB))
        music = true
        now += 5_000
        lines.clear()
        log.contextBeforeStall()
        val s = lines.single()
        assertThat(s).startsWith("Bluetooth: context before stall:")
        assertThat(s).contains("another device #1 connected")
        assertThat(s).contains("35.0\u00A0s earlier")
        assertThat(s).contains("audio playing yes (A2DP) 5.0\u00A0s earlier")
        assertThat(s).contains("music active now: yes")
    }

    @Test fun oldEventsLeaveTheSummary() {
        acl(true, phoneA)
        now += 61_000
        lines.clear()
        log.contextBeforeStall()
        assertThat(lines.single()).contains("no other Bluetooth events")
    }

    @Test fun musicStateIsLoggedOnlyWhenItChanges() {
        log.sampleMusic(); log.sampleMusic()
        music = true; now += 3_000; log.sampleMusic()
        assertThat(lines).containsExactly("Bluetooth: music active on this phone: no", "Bluetooth: music active on this phone: yes").inOrder()
    }

    @Test fun noAddressOrNameEverAppearsInTheOutput() {
        acl(true, phoneA); acl(true, phoneB, 1); acl(true, detector)
        log.onIntent(Intent(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED).putExtra(BluetoothA2dp.EXTRA_STATE, 2), detector, dev(phoneA))
        now += 3_000; acl(false, phoneA)
        log.contextBeforeStall()
        val all = lines.joinToString("\n")
        assertThat(all).doesNotContain("02:00")
        assertThat(all.lowercase()).doesNotContain("5e:00")
        assertThat(all).doesNotContain(phoneA.replace(":", ""))
        assertThat(all).doesNotContain(adapter.name ?: "\u0000")
    }
}
