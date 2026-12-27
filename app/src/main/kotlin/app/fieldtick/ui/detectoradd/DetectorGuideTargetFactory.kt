package app.fieldtick.ui.detectoradd

import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.SimulatedDetectorDriver

/** Which transports a registered driver supports (the manual driver-id/JSON setup was removed). */
object DetectorGuideTargetFactory {
    fun transportsFor(driver: app.fieldtick.detector.DetectorDriver): List<DetectorGuideTransport> {
        if (driver.isSimulator) return listOf(DetectorGuideTransport.SIMULATOR)
        val result = LinkedHashSet<DetectorGuideTransport>()
        runCatching { driver.links }.getOrElse { emptyList() }.forEach { link ->
            when (link) {
                is LinkProfile.BleGatt -> result += DetectorGuideTransport.BLE
                is LinkProfile.BtSpp -> result += DetectorGuideTransport.SPP
                is LinkProfile.UsbSerial, is LinkProfile.UsbBulk -> result += DetectorGuideTransport.USB
                is LinkProfile.Tcp, is LinkProfile.HttpPoll -> result += DetectorGuideTransport.LAN
                is LinkProfile.AudioInput -> result += DetectorGuideTransport.AUDIO
            }
        }
        if (driver is SimulatedDetectorDriver) result += DetectorGuideTransport.SIMULATOR
        return result.toList()
    }
}
