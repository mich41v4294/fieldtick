package app.fieldtick.fuzz

import app.fieldtick.audiopulse.Pcm16Decoder
import app.fieldtick.car.DrivePayloads
import app.fieldtick.signal.spectrum.KuthReference
import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest

/** Small text and sample codecs whose input comes from preferences, a car-app peer or an audio stream. */
class MiscFuzzTest {
    @FuzzTest(maxDuration = "30s")
    fun carPayloads(data: ByteArray) {
        val s = String(data, Charsets.UTF_8)
        Fz.run { DrivePayloads.parseHotspot(s); DrivePayloads.parsePin(1L, s) }
    }

    @FuzzTest(maxDuration = "30s")
    fun preferenceLines(data: ByteArray) {
        val s = String(data, Charsets.UTF_8)
        Fz.run {
            KuthReference.decode(s)
            KuthReference.decodeAll(s)
        }
    }

    /** Arbitrary chunking of an audio stream must keep sample alignment and never throw. */
    @FuzzTest(maxDuration = "30s")
    fun pcm(data: FuzzedDataProvider) {
        val d = Pcm16Decoder()
        Fz.run { while (data.remainingBytes() > 0) d.decode(data.consumeBytes(data.consumeInt(0, 33))) }
    }
}
