package app.fieldtick.fuzz

import app.fieldtick.detector.CapabilitiesJson
import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.SettingsJson
import app.fieldtick.detector.calibration.CalibrationJson
import app.fieldtick.detector.atom.AtomProtocol
import app.fieldtick.detector.bgeigie.BGeigieProtocol
import app.fieldtick.detector.framing.DelimiterFramer
import app.fieldtick.detector.framing.StreamFramer
import app.fieldtick.detector.gqgmc.GqGmcProtocol
import app.fieldtick.detector.kc761.Kc761Protocol
import app.fieldtick.detector.lan.GenericJsonHttpConfig
import app.fieldtick.detector.lan.JsonPathExtractor
import app.fieldtick.detector.lan.URadMonitorProtocol
import app.fieldtick.detector.linegeiger.LineGeigerConfig
import app.fieldtick.detector.linegeiger.LineGeigerParser
import app.fieldtick.detector.linegeiger.LineGeigerPreset
import app.fieldtick.detector.linegeiger.RegexValidator
import app.fieldtick.detector.multigeiger.MultiGeigerProtocol
import app.fieldtick.detector.opengamma.OpenGammaProtocol
import app.fieldtick.detector.radpro.RadProProtocol
import app.fieldtick.detector.raysid.RaysidFramer
import app.fieldtick.detector.raysid.RaysidProtocol
import app.fieldtick.detector.scinticore.ScintiCoreFrameFramer
import app.fieldtick.detector.scinticore.ScintiCoreProtocol
import app.fieldtick.detector.scinticore.ScintiCoreWim
import app.fieldtick.detector.shproto.ShprotoFramer
import app.fieldtick.detector.shproto.ShprotoProtocol
import app.fieldtick.protocol.DataBufDecoder
import app.fieldtick.protocol.DeviceConfig
import app.fieldtick.protocol.ProtocolException
import app.fieldtick.protocol.ResponseAssembler
import app.fieldtick.protocol.SfrFileParser
import app.fieldtick.protocol.SpectrumDecoder
import app.fieldtick.protocol.VsfrBatch
import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest

/**
 * Bytes and text that arrive from a detector (or a stranger's detector on the same network): none of them may crash the
 * connection loop. Binary frame parsers return null on garbage; the typed exceptions below are the documented ones.
 */
class DetectorFuzzTest {
    private val proto = arrayOf(ProtocolException::class.java, IllegalArgumentException::class.java)

    /** Splits [data] in random-sized notifications so framers see frames spanning and sharing packets. */
    private fun feedAll(f: StreamFramer, data: FuzzedDataProvider) {
        while (data.remainingBytes() > 0) f.feed(data.consumeBytes(data.consumeInt(1, 40)))
        f.reset()
    }

    @FuzzTest(maxDuration = "60s")
    fun radiacode(data: FuzzedDataProvider) {
        val version = data.consumeInt(0, 4)
        val bytes = data.consumeRemainingAsBytes()
        Fz.run(*proto) { DataBufDecoder(null).decode(bytes) }
        Fz.run(*proto) { SpectrumDecoder.decode(bytes, version) }
        Fz.run(*proto) { DeviceConfig.fromBytes(bytes) }
        Fz.run(*proto) { SfrFileParser.parse(bytes) }
        Fz.run(*proto) { VsfrBatch.parse(bytes, version * 7) }
        Fz.run(*proto) {
            val a = ResponseAssembler()
            var i = 0
            while (i < bytes.size) { val n = minOf(20, bytes.size - i); a.feed(bytes.copyOfRange(i, i + n)); i += n }
        }
    }

    @FuzzTest(maxDuration = "60s")
    fun radiacodeConfigText(data: ByteArray) {
        val text = String(data, Charsets.UTF_8)
        Fz.run(*proto) { DeviceConfig.parse(text) }
        Fz.run(*proto) { SfrFileParser.parse(text) }
    }

    @FuzzTest(maxDuration = "60s")
    fun scinticoreAndRaysid(data: FuzzedDataProvider) {
        val mode = data.consumeBoolean()
        val f = data.consumeBytes(data.consumeInt(0, 600))
        Fz.run {
            ScintiCoreProtocol.parseResponse(f)
            ScintiCoreWim.decodeTelemetry(f); ScintiCoreWim.decodeHardwareStats(f); ScintiCoreWim.decodeDetectorConfig(f)
            ScintiCoreWim.decodeUiConfig(f); ScintiCoreWim.decodeSpectrumChunk(f)
            RaysidProtocol.parseCps(f); RaysidProtocol.parseStatus(f, mode); RaysidProtocol.parseMeta(f); RaysidProtocol.parseSettings(f)
            RaysidProtocol.parseDose(f); RaysidProtocol.parseVersion(f); RaysidProtocol.parseEvent(f); RaysidProtocol.parseSpectrum(f)
        }
        Fz.run { feedAll(RaysidFramer(), data); feedAll(ScintiCoreFrameFramer(), data) }
    }

    @FuzzTest(maxDuration = "60s")
    fun otherBinary(data: FuzzedDataProvider) {
        val off = data.consumeInt(0, 8); val width = data.consumeInt(0, 12)
        val f = data.consumeBytes(data.consumeInt(0, 300))
        Fz.run {
            AtomProtocol.parse(f)
            GqGmcProtocol.parseVersion(f); GqGmcProtocol.parseVoltage(f)
            if (off <= f.size) GqGmcProtocol.decodeCount(f, off, width)
            MultiGeigerProtocol.parseMeasurement(f)
            URadMonitorProtocol.parse(f)
            val k = Kc761Protocol.decode(f)
            if (k != null) {
                Kc761Protocol.parseStatus(k); Kc761Protocol.parseDeviceInfo(k); Kc761Protocol.parseCalibration(k); Kc761Protocol.parseSegment(k)
            }
            ShprotoProtocol.decodeFrame(f); ShprotoProtocol.parseHistogramChunk(f); ShprotoProtocol.parseStat(f); ShprotoProtocol.decodeTextPayload(f)
        }
        Fz.run {
            feedAll(Kc761Protocol.Kc761Framer(), data); feedAll(ShprotoFramer(), data)
            feedAll(BGeigieProtocol.SentenceFramer(), data); feedAll(DelimiterFramer(), data)
        }
    }

    @FuzzTest(maxDuration = "60s")
    fun textProtocols(data: FuzzedDataProvider) {
        val lines = data.consumeString(300).lines()
        val s = data.consumeRemainingAsString()
        Fz.run {
            BGeigieProtocol.parse(s)
            RadProProtocol.parseResponse(s); RadProProtocol.parseDeviceId(s); RadProProtocol.parseDeviceIdResponse(s)
            RadProProtocol.parseNonNegativeDouble(s); RadProProtocol.parseDatalog(s)
            OpenGammaProtocol.parseHistogramLine(s); OpenGammaProtocol.parseEventLine(s)
            OpenGammaProtocol.parseInfo(lines + s.lines()); OpenGammaProtocol.parseSettings(lines + s.lines())
            ShprotoProtocol.parseInfoText(s)
            URadMonitorProtocol.parse(s)
        }
    }

    /** User-supplied regexes and JSON-paths: the validator must reject catastrophic patterns instead of hanging the line parser. */
    @FuzzTest(maxDuration = "60s")
    fun userRegexAndPaths(data: FuzzedDataProvider) {
        val pattern = data.consumeString(300)
        val line = data.consumeString(300)
        Fz.run {
            RegexValidator.validate(pattern)
            val cfg = LineGeigerConfig(preset = LineGeigerPreset.CUSTOM, customRegex = pattern)
            LineGeigerParser(cfg).parse(line)
            LineGeigerConfig.decodeEscapes(pattern)
        }
        Fz.run(IllegalArgumentException::class.java) { JsonPathExtractor.parse(pattern) }
    }

    /** Shared or imported JSON: detector configs, settings backups, calibration books, capability blobs. */
    @FuzzTest(maxDuration = "60s")
    fun detectorJson(data: ByteArray) {
        val s = String(data, Charsets.UTF_8)
        Fz.run(IllegalArgumentException::class.java) { CustomDetectorConfig.decode(s, "id") }
        Fz.run(IllegalArgumentException::class.java) { SettingsJson.decode(s) }
        Fz.run {
            CustomDetectorConfig.parseOrNull(s, "id"); DeviceSettingsSnapshot.parse(s)
            CalibrationJson.decode(s); CapabilitiesJson.decode(s); GenericJsonHttpConfig.parseOrNull(s)
        }
        // Raw config payloads (the nested config JSON of a custom detector).
        Fz.run(IllegalArgumentException::class.java, kotlinx.serialization.SerializationException::class.java) {
            LineGeigerConfig.decodeConfigJson(s)
        }
    }
}
