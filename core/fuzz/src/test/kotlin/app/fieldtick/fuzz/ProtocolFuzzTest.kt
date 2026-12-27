package app.fieldtick.fuzz

import app.fieldtick.adb.AdbCertificate
import app.fieldtick.adb.AdbProtocol
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.PrinterStatus
import app.fieldtick.capture.CaptureFormatException
import app.fieldtick.capture.CaptureZipReader
import app.fieldtick.spake2.Spake2
import app.fieldtick.terrain.Bil32
import app.fieldtick.terrain.Png
import app.fieldtick.terrain.Tiff
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.CrashRequest
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchCrashReport
import app.fieldtick.wearbridge.WatchSettingsMessage
import app.fieldtick.wearbridge.WatchStatus
import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import java.io.IOException
import java.security.GeneralSecurityException

/** Handshake, pairing, printer, capture-zip, watch-bridge and DEM decoders. */
class ProtocolFuzzTest {
    @FuzzTest(maxDuration = "60s")
    fun adbMessage(data: ByteArray) {
        Fz.run(IOException::class.java) {
            AdbProtocol.readMessage(Fz.stream(data))
            // Several frames back to back (a stream), as the client loop reads them.
            val s = Fz.stream(data)
            repeat(4) { AdbProtocol.readMessage(s) }
        }
    }

    @FuzzTest(maxDuration = "60s")
    fun adbCertificate(data: ByteArray) {
        Fz.run(GeneralSecurityException::class.java, IllegalArgumentException::class.java) { AdbCertificate.parse(data) }
    }

    /** The peer's SPAKE2 message is attacker-controlled: wrong length or off-curve must give null, never an exception. */
    @FuzzTest(maxDuration = "60s")
    fun spake2Message(data: ByteArray) {
        val s = Spake2(true, "client".toByteArray(), "server".toByteArray()) { n -> ByteArray(n) { (it * 7 + 1).toByte() } }
        s.generateMessage("123456".toByteArray())
        Fz.run { s.processMessage(data) }
    }

    @FuzzTest(maxDuration = "60s")
    fun brotherStatus(data: ByteArray) {
        Fz.run {
            PrinterStatus.parse(data)
            val found = PrinterStatus.findIn(data) ?: return@run
            for (m in BrotherModel.entries) { found.first.loadedMedia(m) }
            found.first.errors; found.first.batteryPercent; found.first.toString()
        }
    }

    @FuzzTest(maxDuration = "60s")
    fun captureZip(data: ByteArray) {
        Fz.run(CaptureFormatException::class.java) { CaptureZipReader.read(Fz.stream(data)) }
    }

    @FuzzTest(maxDuration = "60s")
    fun wearBridge(data: ByteArray) {
        Fz.run {
            CrashRequest.decode(data); WatchCrashReport.decode(data); LiveFrame.decode(data)
            WatchStatus.decode(data); WatchSettingsMessage.decode(data); AlarmMessage.decode(data)
        }
    }

    /** DEM tiles come from the network: PNG/TIFF/BIL bombs must be refused, not allocated. */
    @FuzzTest(maxDuration = "60s")
    fun demDecoders(data: FuzzedDataProvider) {
        val w = data.consumeInt(0, 5000); val h = data.consumeInt(0, 5000)
        val bytes = data.consumeRemainingAsBytes()
        Fz.run { Png.decode(bytes); Tiff.decode(bytes) }
        Fz.run(IllegalArgumentException::class.java) { Bil32.decode(bytes, w, h) }
    }
}
