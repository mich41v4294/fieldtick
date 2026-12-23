/*
 * Raysid wire protocol for FieldTick.
 *
 * Parts of this file (the spectrum delta decoder loop, the 0x3E spectrum request and the 0x10
 * restart encoders, the status/meta field loops) are ported from LuRaCs RaysidClient
 * (https://github.com/EBELU/LuRaCs/tree/main/luracs/clients/RaysidClient), which carries this notice:
 *
 *   Copyright (c) 2026, EBELU
 *
 *   Redistribution and use in source and binary forms, with or without modification, are permitted
 *   provided that the following conditions are met:
 *   1. Redistributions of source code must retain the above copyright notice, this list of
 *      conditions and the following disclaimer.
 *   2. Redistributions in binary form must reproduce the above copyright notice, this list of
 *      conditions and the following disclaimer in the documentation and/or other materials provided
 *      with the distribution.
 *   3. Neither the name of the copyright holder nor the names of its contributors may be used to
 *      endorse or promote products derived from this software without specific prior written
 *      permission.
 *
 *   THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR
 *   IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND
 *   FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR
 *   CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
 *   DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
 *   DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY,
 *   WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN
 *   ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 *
 * Full licence text: third_party_licenses/LuRaCs-RaysidClient-BSD-3-Clause.txt.
 *
 * Everything else is reimplemented from facts (no code copied), cross-checked between:
 * - the manufacturer's protocol reference, raysid.com/api/API.md (2026-11-09, "verified on a live
 *   Raysid-29A9, firmware v1.4 build 9645"; no licence, facts only);
 * - nullt3r/raysid-client (Apache-2.0; constants recovered from the official app);
 * - Vit882/Raysid-for-Garmin- docs/RAYSID-PROTOCOL.md (GPL-3.0, facts only; btsnoop captures);
 * - p01t3rge1st/raysid-app DOKUMENTACJA_TECHNICZNA.md (no licence file, facts only).
 * docs/drivers/RAYSID.md has the per-feature evidence matrix.
 */
package app.fieldtick.detector.raysid

import java.util.UUID

/**
 * Pure Raysid protocol: constants, outbound encoders, the inbound checksum and parsers, and the
 * compressed spectrum codec.
 *
 * Inbound frame model (manufacturer API.md §2, nullt3r, Vit882's captures):
 * `[Size][Type][payload …][c0 c1 c2]`, where Size is the whole frame including the checksum
 * (`0` = 256). The checksum is the XOR of 3-byte groups over everything before it, each group read
 * with its first byte as the most significant, stored little-endian. Some firmware puts one extra
 * byte between frames; its value differs per firmware and even per power cycle (0x10, 0x55, 0x72,
 * 0x84 have been reported), so [RaysidFramer] skips it without knowing it.
 */
object RaysidProtocol {
    // ---- GATT: Microchip/ISSC "Transparent UART" (BM70/RN487x modules), NOT Nordic UART ----------
    val SERVICE: UUID = UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455")
    /** Host → device. */
    val TX_WRITE: UUID = UUID.fromString("49535343-8841-43f4-a8d4-ecbe34729bb3")
    /** Device → host notifications. */
    val RX_NOTIFY: UUID = UUID.fromString("49535343-1e4d-4bd9-ba61-23c647249616")
    /** Generic Access "Device Name" (read only as a serial fallback; optional). */
    val GAP_DEVICE_NAME: UUID = UUID.fromString("00002a00-0000-1000-8000-00805f9b34fb")

    // ---- inbound types (device → app) --------------------------------------------------------------
    /** Spectrum statistics: total counts, live time, average dose rate, counts above range. */
    const val T_META = 0x01
    /** Temperature, battery, charging, Th-peak channel, state flags. */
    const val T_STATUS = 0x02
    /** Current "Dynamic" alarm thresholds (API.md §15). */
    const val T_DYNAMIC_ALARM = 0x03
    /** Accumulated dose (API.md §15, nullt3r). */
    const val T_DOSE = 0x06
    /** Settings block, the reply to `1B 01` (API.md §9, Vit882's captures). */
    const val T_SETTINGS = 0x0A
    /** Firmware version and device id, the reply to `1F 00`. */
    const val T_VERSION = 0x11
    /** Count rate, dose rate, isotope-window bars and flags. */
    const val T_CPS = 0x17
    /** API.md: spectrum paused/resumed; Vit882: button event. Meaning unverified. */
    const val T_STATE_CHANGE = 0x18
    /** Event-log blocks and state. */
    const val T_EVENT_BLOCK = 0x21
    const val T_EVENT_LOG = 0x23
    /** Device-side alarm event lifecycle (API.md §8, Vit882's captures). */
    const val T_EVENT = 0x22
    /** Spectrum limits, the reply to `1B 02`. */
    const val T_LIMITS = 0x2B
    /** Compressed spectrum fragments: full (÷1), medium (÷3), low (÷9) resolution. */
    const val T_SPECTRUM_1 = 0x30
    const val T_SPECTRUM_3 = 0x31
    const val T_SPECTRUM_9 = 0x32
    val SPECTRUM_TYPES = setOf(T_SPECTRUM_1, T_SPECTRUM_3, T_SPECTRUM_9)

    // ---- outbound commands (app → device). The same numbers mean other things inbound. ------------
    const val C_TICK_BUZZER = 0x03
    const val C_ALARM1_SOUND = 0x06
    const val C_ALARM1_VIBRATION = 0x07
    const val C_ALARM2_SOUND = 0x09
    const val C_ALARM2_VIBRATION = 0x0A
    /** `10 range`: switch the input range and restart the spectrum (API.md §12, LuRaCs, nullt3r). */
    const val C_SPECTRUM_RESTART = 0x10
    const val C_PING = 0x12
    /** `13 MSB LSB`: alarm 1 level, cps. */
    const val C_ALARM1_LEVEL = 0x13
    /** `14 MSB LSB`: alarm 2 level, µR/h. */
    const val C_ALARM2_LEVEL = 0x14
    const val C_ALARM1_ENABLE = 0x17
    const val C_ALARM2_ENABLE = 0x18
    /** `1B 01` → settings (0x0A); `1B 02` → spectrum limits (0x2B). */
    const val C_SETTINGS_SYNC = 0x1B
    /** `1F 00` → version (0x11). */
    const val C_VERSION = 0x1F
    const val C_SPECTRUM_REQUEST = 0x3E
    const val C_DOSE_RESET = 0x41

    /** Ping tabs: 0 = main screen (full data rate), 1 = spectrum (fragments stream). */
    const val TAB_CPS = 0
    const val TAB_SPECTRUM = 1

    /**
     * Input range ("opamp" gain), settings byte 18 and the argument of `10`. [code] 8 is the most
     * sensitive, narrowest range. Labels per API.md ("1k/2k/3k"), LuRaCs and the app's menu.
     */
    enum class EnergyRange(val code: Int, val maxKeV: Double) {
        LOW(8, 1000.0), MID(4, 2000.0), HIGH(2, 3500.0);

        companion object {
            fun fromCode(code: Int): EnergyRange? = entries.firstOrNull { it.code == code }
        }
    }

    /**
     * raysid-app's connect packet: a wrapped ping with tab 0 and the fixed time 0x6417208F (2023).
     * Kept as a golden vector for [wrap]; not sent, because the device would get a stale clock.
     */
    val HELLO: ByteArray = hex("FF EE EE 17 64 8F 32 12 00 64 17 20 8F 0E")

    /** The device drops the link after ~10 s without a ping (API.md §3, Vit882). */
    const val LINK_TIMEOUT_MS = 10_000L
    /** Vit882 pings every 4 s on real hardware; the manufacturer suggests 1–2 s. */
    const val PING_INTERVAL_MS = 4_000L
    /** LuRaCs paces writes 0.5 s apart; raysid-app sent two writes 0.2 s apart. */
    const val MIN_WRITE_SPACING_MS = 200L
    /** CPS frames every 250 ms on the main tab (API.md §11; Vit882 measured ~240 ms). */
    const val NOMINAL_INTERVAL_MS = 250L
    /** The first settings reply after connecting may be lost: re-ask after ~1 s (API.md §10). */
    const val SETTINGS_REPLY_TIMEOUT_MS = 1_000L

    // ---- spectrum --------------------------------------------------------------------------------
    const val FULL_CHANNELS = 1800
    const val MAX_START_CHANNEL = FULL_CHANNELS - 1

    // ---- frame geometry ----------------------------------------------------------------------------
    const val CHECKSUM_BYTES = 3
    const val MIN_FRAME = 2 + CHECKSUM_BYTES
    const val MAX_FRAME = 256

    fun frameSize(lengthByte: Int): Int = if (lengthByte == 0) 256 else lengthByte
    /** Length byte for a frame of [size] bytes. */
    fun lengthByteFor(size: Int): Int {
        require(size in MIN_FRAME..MAX_FRAME) { "frame size $size" }
        return if (size == 256) 0 else size
    }

    // =============================================================================================
    // Outbound
    // =============================================================================================

    /** Sum of the payload's 4-byte little-endian words (last one partial, unpadded), mod 2³². */
    fun crc1(payload: ByteArray): Long {
        var sum = 0L
        var i = 0
        while (i < payload.size) {
            var w = 0L
            for (k in 0 until minOf(4, payload.size - i)) w = w or ((payload[i + k].toLong() and 0xFF) shl (8 * k))
            sum += w
            i += 4
        }
        return sum and 0xFFFF_FFFFL
    }

    /** `FF | crc2 | EE | crc1 (BE32) | payload | total size`; crc2 = XOR over `EE … payload`. */
    fun wrap(payload: ByteArray): ByteArray {
        val c = crc1(payload)
        val inner = byteArrayOf(0xEE.toByte(), (c ushr 24).toByte(), (c ushr 16).toByte(), (c ushr 8).toByte(), c.toByte()) + payload
        var x = 0
        for (b in inner) x = x xor (b.toInt() and 0xFF)
        val packet = byteArrayOf(0xFF.toByte(), x.toByte()) + inner
        return packet + (packet.size + 1).toByte()
    }

    /** The payload of a wrapped packet, or null if any check fails (used by the fake device). */
    fun unwrap(packet: ByteArray): ByteArray? {
        if (packet.size < 9 || u8(packet, 0) != 0xFF || u8(packet, 2) != 0xEE) return null
        if (u8(packet, packet.size - 1) != packet.size) return null
        var x = 0
        for (i in 2 until packet.size - 1) x = x xor u8(packet, i)
        if (x != u8(packet, 1)) return null
        val payload = packet.copyOfRange(7, packet.size - 1)
        val c = (u8(packet, 3).toLong() shl 24) or (u8(packet, 4).toLong() shl 16) or (u8(packet, 5).toLong() shl 8) or u8(packet, 6).toLong()
        return payload.takeIf { crc1(it) == c }
    }

    /** A wrapped command `code args…`. */
    fun command(code: Int, vararg args: Int): ByteArray = wrap(ByteArray(1 + args.size) { if (it == 0) code.toByte() else args[it - 1].toByte() })

    /** A 0/1 switch `code v` (sound, vibration, alarm enable). */
    fun flag(code: Int, on: Boolean): ByteArray = command(code, if (on) 1 else 0)

    /** A 16-bit value, most significant byte first (`13`/`14` alarm levels, API.md §7.1). */
    fun word(code: Int, value: Int): ByteArray {
        require(value in 0..0xFFFF) { "value $value" }
        return command(code, value ushr 8, value and 0xFF)
    }

    /** Ping payload `12 | tab | unix seconds (BE32)`. */
    fun pingPayload(tab: Int, unixSeconds: Long): ByteArray = byteArrayOf(
        C_PING.toByte(), tab.toByte(),
        (unixSeconds ushr 24).toByte(), (unixSeconds ushr 16).toByte(), (unixSeconds ushr 8).toByte(), unixSeconds.toByte(),
    )

    fun ping(tab: Int, unixSeconds: Long): ByteArray = wrap(pingPayload(tab, unixSeconds))

    /** LuRaCs `build_spectrum_request`: `3E | start (BE16) | end + 1 (BE16)`, full-resolution channels. */
    fun spectrumRequest(startChannel: Int = 0, endChannel: Int = FULL_CHANNELS - 1): ByteArray {
        require(startChannel in 0..endChannel && endChannel < FULL_CHANNELS)
        val e = endChannel + 1
        return wrap(byteArrayOf(C_SPECTRUM_REQUEST.toByte(), (startChannel ushr 8).toByte(), startChannel.toByte(), (e ushr 8).toByte(), e.toByte()))
    }

    /** `1B 01`: the device answers with the settings block [T_SETTINGS]. */
    fun settingsRequest(): ByteArray = command(C_SETTINGS_SYNC, 1)

    /** `1F 00`: the device answers with [T_VERSION]. */
    fun versionRequest(): ByteArray = command(C_VERSION, 0)

    /**
     * `10 range`: restarts the spectrum and sets the input range. To clear the spectrum without
     * changing the range, send the range the settings block reports (see RaysidConnection).
     */
    fun spectrumRestart(range: EnergyRange): ByteArray = command(C_SPECTRUM_RESTART, range.code)

    /** `41`: resets the device's accumulated dose (API.md §15, nullt3r). */
    fun doseReset(): ByteArray = command(C_DOSE_RESET)

    // =============================================================================================
    // Inbound checksum
    // =============================================================================================

    /** XOR of 3-byte groups over `[from, to)`, first byte most significant, last group zero-padded. */
    fun xor3(b: ByteArray, from: Int, to: Int): Int {
        var out = 0
        var i = from
        while (i < to) {
            var v = u8(b, i) shl 16
            if (i + 1 < to) v = v or (u8(b, i + 1) shl 8)
            if (i + 2 < to) v = v or u8(b, i + 2)
            out = out xor v
            i += 3
        }
        return out and 0xFFFFFF
    }

    /** The 3 bytes at the end are the [xor3] of everything before them, least significant first. */
    fun checksumOk(f: ByteArray, from: Int = 0, size: Int = f.size - from): Boolean {
        if (size < MIN_FRAME || from + size > f.size) return false
        val at = from + size - CHECKSUM_BYTES
        return xor3(f, from, at) == (u8(f, at) or (u8(f, at + 1) shl 8) or (u8(f, at + 2) shl 16))
    }

    /** Writes the checksum into the last 3 bytes. */
    fun seal(f: ByteArray): ByteArray {
        val at = f.size - CHECKSUM_BYTES
        val c = xor3(f, 0, at)
        f[at] = c.toByte(); f[at + 1] = (c ushr 8).toByte(); f[at + 2] = (c ushr 16).toByte()
        return f
    }

    /** A sealed frame `[size][type][body][checksum]`. */
    fun frame(type: Int, body: ByteArray): ByteArray {
        val f = ByteArray(2 + body.size + CHECKSUM_BYTES)
        f[0] = lengthByteFor(f.size).toByte()
        f[1] = type.toByte()
        body.copyInto(f, 2)
        return seal(f)
    }

    // =============================================================================================
    // Inbound parsers. All return null on anything implausible and never throw.
    // =============================================================================================

    /** `(v mod 6000) · 10^(v div 6000)`: a 16-bit decimal float. v ≤ 65535 ⇒ ≤ 5999·10¹⁰ (fits Long). */
    fun unpackValue(v: Int): Long {
        require(v in 0..0xFFFF)
        var r = (v % 6000).toLong()
        repeat(v / 6000) { r *= 10 }
        return r
    }

    /** Inverse of [unpackValue] (rounds to the representable precision); null if out of range. */
    fun packValue(u: Long): Int? {
        if (u < 0) return null
        var m = u
        var e = 0
        while (m >= 6000) { m = (m + 5) / 10; e++ }
        val v = e * 6000 + m.toInt()
        return v.takeIf { it <= 0xFFFF }
    }

    const val CPS_FIELD_CPS = 0
    const val CPS_FIELD_DOSE = 1
    const val MAX_PLAUSIBLE_CPS = 1e6
    const val MAX_PLAUSIBLE_DOSE = 1e4
    /** API.md §11: flags byte bit 0 = ADC overload (values frozen), 1 = signal fault, 2 = temperature, 3 = battery. */
    const val CPS_FLAG_OVERLOAD = 1
    const val CPS_FLAG_SIGNAL_FAULT = 2
    const val CPS_FLAG_TEMPERATURE = 4
    const val CPS_FLAG_BATTERY = 8

    data class CpsPacket(
        /** Null in frames that only carry isotope-window bars, and on overload. */
        val cps: Double?,
        /** µSv/h. */
        val doseRateMicroSvH: Double?,
        /** The byte after the blocks (API.md §11), null if the frame has none. */
        val flags: Int?,
        /** Unpacked raw value per block code (first occurrence), for diagnostics. */
        val fields: Map<Int, Long>,
    ) {
        /** Flag bit 0: the device froze both values (it shows "OVL"); they are dropped here. */
        val overload: Boolean get() = flags != null && flags and CPS_FLAG_OVERLOAD != 0
    }

    /**
     * CPS 0x17: blocks `(code, u16 LE packed value)` from byte 2, then one flags byte when
     * `(size − 5) mod 3 == 1`, then the checksum. Code 0 = cps × 600, code 1 = µR/h × 600 (so
     * µSv/h = v / 60000), 2…34 = isotope-window bars (÷10, diagnostics only).
     */
    fun parseCps(f: ByteArray): CpsPacket? {
        val n = f.size
        if (n < MIN_FRAME + 3 || u8(f, 1) != T_CPS) return null
        val bodyEnd = n - CHECKSUM_BYTES
        val hasFlags = (n - 5) % 3 == 1
        val blocksEnd = if (hasFlags) bodyEnd - 1 else bodyEnd
        val fields = LinkedHashMap<Int, Long>()
        var off = 2
        while (off + 3 <= blocksEnd) {
            val code = u8(f, off)
            if (code !in fields) fields[code] = unpackValue(u16(f, off + 1))
            off += 3
        }
        val flags = if (hasFlags) u8(f, bodyEnd - 1) else null
        if (flags != null && flags and CPS_FLAG_OVERLOAD != 0) return CpsPacket(null, null, flags, fields)
        val cps = fields[CPS_FIELD_CPS]?.let { it / 600.0 }?.takeIf { it <= MAX_PLAUSIBLE_CPS }
        val dose = fields[CPS_FIELD_DOSE]?.let { it / 60_000.0 }?.takeIf { it <= MAX_PLAUSIBLE_DOSE }
        return CpsPacket(cps, if (cps != null) dose else null, flags, fields)
    }

    /** Builds a CPS frame: blocks 0 and 1 (plus [extra] blocks), the flags byte and the checksum. */
    fun encodeCps(cps: Double, doseRateMicroSvH: Double, flags: Int = 0, extra: Map<Int, Long> = emptyMap()): ByteArray {
        val body = java.io.ByteArrayOutputStream()
        fun block(code: Int, unpacked: Long) {
            val v = packValue(unpacked) ?: 0xFFFF
            body.write(code); body.write(v and 0xFF); body.write(v ushr 8)
        }
        block(CPS_FIELD_CPS, Math.round(cps * 600))
        block(CPS_FIELD_DOSE, Math.round(doseRateMicroSvH * 60_000))
        extra.forEach { (k, v) -> block(k, v) }
        body.write(flags)
        return frame(T_CPS, body.toByteArray())
    }

    data class StatusPacket(
        val temperatureC: Double,
        val batteryPct: Int,
        /** Byte 6 (API.md, nullt3r, LuRaCs). Null in frames too short to carry it. */
        val charging: Boolean?,
        /**
         * Channel of the 239 keV reference line (LuRaCs "CH239", nullt3r `channelTh`): 700 + s16 at 7.
         * It parameterises the energy calibration ([RaysidCalibration]).
         */
        val ch239: Int?,
        /** Running average: s16 at 9 ÷ 100 + 700 (nullt3r; LuRaCs reads 700 + u16 — see RAYSID.md). */
        val avgCh239: Double?,
        /** Byte 11: bit 0 temperature OK, bit 1 spectrum full, bit 2 spectrum stopped. */
        val stateFlags: Int?,
        /** LuRaCs "UART errors", u16 at 12. Meaning unverified. */
        val uartErrors: Int?,
        /** The battery field as sent (percent, or tenths of a percent on API.md §4.2 firmware). */
        val batteryRaw: Int = batteryPct,
    )

    /**
     * Status 0x02: temperature `u16 LE /10 − 100` °C at 2, battery u16 LE at 4 (percent; one API.md
     * table says ÷10, which three sources contradict, so a value is read as ÷10 only when it is above
     * 100 or [batteryInTenths] — the connection latches that once it has seen such a value),
     * charging at 6, then the LuRaCs/nullt3r extras.
     */
    fun parseStatus(f: ByteArray, batteryInTenths: Boolean = false): StatusPacket? {
        val n = f.size
        if (n < 9 || u8(f, 1) != T_STATUS) return null
        val body = n - CHECKSUM_BYTES
        val temp = u16(f, 2) / 10.0 - 100.0
        val raw = if (body >= 6) u16(f, 4) else u8(f, 4)
        val battery = when {
            raw > 1000 -> return null
            raw > 100 || batteryInTenths -> raw / 10
            else -> raw
        }
        if (temp < -40.0 || temp > 80.0) return null
        return StatusPacket(
            temperatureC = temp,
            batteryPct = battery,
            charging = if (body > 6) u8(f, 6) != 0 else null,
            ch239 = if (body >= 9) 700 + s16(f, 7) else null,
            avgCh239 = if (body >= 11) s16(f, 9) / 100.0 + 700.0 else null,
            stateFlags = if (body >= 12) u8(f, 11) else null,
            uartErrors = if (body >= 14) u16(f, 12) else null,
            batteryRaw = raw,
        )
    }

    /** A 27-byte status frame, the size both nullt3r and Vit882 report. */
    fun encodeStatus(
        temperatureC: Double, batteryPct: Int, charging: Boolean,
        ch239: Int = 847, avgCh239: Double = 847.0, stateFlags: Int = 1,
    ): ByteArray {
        val b = ByteArray(27 - 2 - CHECKSUM_BYTES)
        putU16(b, 0, Math.round((temperatureC + 100.0) * 10).toInt())
        putU16(b, 2, batteryPct)
        b[4] = (if (charging) 1 else 0).toByte()
        putU16(b, 5, ch239 - 700)
        putU16(b, 7, Math.round((avgCh239 - 700.0) * 100).toInt())
        b[9] = stateFlags.toByte()
        return frame(T_STATUS, b)
    }

    data class MetaPacket(
        /** Total counts of the device spectrum. */
        val spectrumCounts: Long,
        /** Spectrum live time, s (u32 ÷ 12; API.md, LuRaCs, nullt3r). */
        val liveTimeS: Double,
        /** u32 at 10; API.md: ÷ 600 = µR/h. */
        val doseRaw: Long,
        /** Counts above the spectrum range. */
        val highEnergyCounts: Long,
    ) {
        /** Average dose rate over the spectrum time (API.md), µSv/h. Unverified. */
        val avgDoseRateMicroSvH: Double get() = doseRaw / 60_000.0
    }

    /** Meta 0x01: u32 LE at 2, 6 and 10, u24 LE at 14 (20-byte frame). */
    fun parseMeta(f: ByteArray): MetaPacket? {
        if (f.size < 17 + CHECKSUM_BYTES || u8(f, 1) != T_META) return null
        return MetaPacket(u32(f, 2), u32(f, 6) / 12.0, u32(f, 10), u24(f, 14))
    }

    fun encodeMeta(m: MetaPacket): ByteArray {
        val b = ByteArray(15)
        putU32(b, 0, m.spectrumCounts)
        putU32(b, 4, Math.round(m.liveTimeS * 12))
        putU32(b, 8, m.doseRaw)
        putU24(b, 12, m.highEnergyCounts)
        return frame(T_META, b)
    }

    /**
     * The settings block 0x0A (API.md §9; bytes 4, 6 and 10 confirmed by Vit882's captures, bytes 18
     * and 23 by nullt3r). [raw] is the whole frame without the checksum.
     */
    class Settings(val raw: ByteArray) {
        init { require(raw.size >= SETTINGS_BODY_END) }

        val mode: Int get() = u8(raw, 2)
        val ticksEnabled: Boolean get() = u8(raw, 3) and 1 != 0
        /** One click per N counts. */
        val ticksScale: Int get() = u8(raw, 4)
        val tickLed: Boolean get() = u8(raw, 5) != 0
        /** Clicks on the buzzer ("Sound clicks"). */
        val tickBuzzer: Boolean get() = u8(raw, 6) != 0
        val tickVibration: Boolean get() = u8(raw, 7) != 0
        val alarmBits: Int get() = u8(raw, 10)
        /** 0 = auto, else 1/3/9 channels per spectrum point. */
        val spectrumDetalization: Int get() = u8(raw, 11)
        val energyRangeCode: Int get() = u8(raw, 18)
        val energyRange: EnergyRange? get() = EnergyRange.fromCode(energyRangeCode)
        /** Alarm 1 (count rate) level, cps; 0 = Dynamic. */
        val alarm1LevelCps: Int get() = u16(raw, 19)
        /** Alarm 2 (dose rate) level, µR/h = 0.01 µSv/h; 0 = Dynamic. */
        val alarm2LevelMicroRh: Int get() = u16(raw, 21)
        /** "Sensitivity/Accuracy" averaging: 1, 4, 16 or 64. */
        val averaging: Int get() = u8(raw, 23)
        val advertisingMode: Int get() = u8(raw, 15)

        fun alarmBit(bit: Int): Boolean = alarmBits and (1 shl bit) != 0
        val alarm1On: Boolean get() = alarmBit(0)
        val alarm1Led: Boolean get() = alarmBit(1)
        val alarm1Sound: Boolean get() = alarmBit(2)
        val alarm1Vibration: Boolean get() = alarmBit(3)
        val alarm2On: Boolean get() = alarmBit(4)
        val alarm2Led: Boolean get() = alarmBit(5)
        val alarm2Sound: Boolean get() = alarmBit(6)
        val alarm2Vibration: Boolean get() = alarmBit(7)

        override fun equals(other: Any?) = other is Settings && raw.contentEquals(other.raw)
        override fun hashCode() = raw.contentHashCode()
        override fun toString() = "Settings(${raw.toHex()})"

        companion object {
            /** Bytes 0…28 (API.md §9); the 32-byte frame adds the checksum. */
            const val SETTINGS_BODY_END = 29
            const val BIT_ALARM1_ON = 0
            const val BIT_ALARM1_LED = 1
            const val BIT_ALARM1_SOUND = 2
            const val BIT_ALARM1_VIBRATION = 3
            const val BIT_ALARM2_ON = 4
            const val BIT_ALARM2_LED = 5
            const val BIT_ALARM2_SOUND = 6
            const val BIT_ALARM2_VIBRATION = 7

            /** Factory-like defaults for the fake device (values from API.md §9 where it names one). */
            fun defaults(range: EnergyRange = EnergyRange.LOW): ByteArray = ByteArray(SETTINGS_BODY_END).also { r ->
                r[0] = 32; r[1] = T_SETTINGS.toByte()
                r[2] = 3; r[3] = 1; r[4] = 20; r[5] = 1; r[6] = 1; r[7] = 0
                r[8] = 100; r[9] = 150.toByte()
                r[10] = ((1 shl BIT_ALARM1_LED) or (1 shl BIT_ALARM1_SOUND) or (1 shl BIT_ALARM1_VIBRATION) or
                    (1 shl BIT_ALARM2_ON) or (1 shl BIT_ALARM2_LED) or (1 shl BIT_ALARM2_SOUND) or (1 shl BIT_ALARM2_VIBRATION)).toByte()
                r[11] = 1; r[12] = 100; r[13] = 100; r[14] = 100; r[15] = 2
                r[16] = 10; r[17] = 0
                r[18] = range.code.toByte()
                r[19] = 0; r[20] = 0
                r[21] = 50; r[22] = 0
                r[23] = 4; r[27] = 0; r[28] = 30
            }
        }
    }

    fun parseSettings(f: ByteArray): Settings? {
        if (f.size < Settings.SETTINGS_BODY_END + CHECKSUM_BYTES || u8(f, 1) != T_SETTINGS) return null
        return Settings(f.copyOf(f.size - CHECKSUM_BYTES))
    }

    /** [Settings.raw]-style body (bytes 0…28 or more) → sealed frame. */
    fun encodeSettings(raw: ByteArray): ByteArray = frame(T_SETTINGS, raw.copyOfRange(2, raw.size))

    data class DosePacket(
        /** Unpacked accumulator. */
        val sum: Long,
        /** Accumulation time, s (u64 LE at 4). */
        val seconds: Long,
    ) {
        /** API.md §15 (verified on a device): µR = sum / 3600. */
        val doseMicroSv: Double get() = sum / 3600.0 / 100.0
        /** nullt3r's reading of the same field: µSv = sum / 60000. Kept for diagnostics. */
        val doseMicroSvAlternative: Double get() = sum / 60_000.0
    }

    /** Dose 0x06 (15-byte frame): packed u16 LE sum at 2, u64 LE seconds at 4. Experimental. */
    fun parseDose(f: ByteArray): DosePacket? {
        if (f.size < 12 + CHECKSUM_BYTES || u8(f, 1) != T_DOSE) return null
        val seconds = u32(f, 4) or (u32(f, 8) shl 32)
        if (seconds < 0) return null
        return DosePacket(unpackValue(u16(f, 2)), seconds)
    }

    fun encodeDose(sumUnpacked: Long, seconds: Long): ByteArray {
        val b = ByteArray(10)
        putU16(b, 0, packValue(sumUnpacked) ?: 0xFFFF)
        putU32(b, 2, seconds and 0xFFFF_FFFFL)
        putU32(b, 6, seconds ushr 32)
        return frame(T_DOSE, b)
    }

    data class VersionPacket(val major: Int, val minor: Int, val build: Int, val deviceId: String?) {
        /** Same notation as the manufacturer's changelog ("FW v1.4.9643"). */
        val version: String get() = "$major.$minor.$build"
    }

    /**
     * Version 0x11 (nullt3r's layout; API.md names the contents but not the offsets): major at 2,
     * minor at 3, build u16 BE at 4, device id bytes 6…9. Experimental.
     */
    fun parseVersion(f: ByteArray): VersionPacket? {
        if (f.size < 6 + CHECKSUM_BYTES || u8(f, 1) != T_VERSION) return null
        val major = u8(f, 2)
        val minor = u8(f, 3)
        if (major > 10 || minor > 99) return null
        val build = (u8(f, 4) shl 8) or u8(f, 5)
        val id = if (f.size >= 10 + CHECKSUM_BYTES) f.copyOfRange(6, 10).joinToString("") { "%02X".format(it.toInt() and 0xFF) } else null
        return VersionPacket(major, minor, build, id)
    }

    fun encodeVersion(major: Int, minor: Int, build: Int, deviceId: Long): ByteArray {
        val b = ByteArray(15)
        b[0] = major.toByte(); b[1] = minor.toByte(); b[2] = (build ushr 8).toByte(); b[3] = build.toByte()
        for (i in 0 until 4) b[4 + i] = (deviceId ushr (24 - 8 * i)).toByte()
        return frame(T_VERSION, b)
    }

    /** Event 0x22: state 1 = alarm event started, 4 = keep-alive, 2 = ended, 3 = saved (API.md §8). */
    data class EventPacket(val state: Int, val param: Int)

    const val EVENT_START = 1
    const val EVENT_END = 2
    const val EVENT_SAVED = 3
    const val EVENT_KEEPALIVE = 4

    fun parseEvent(f: ByteArray): EventPacket? {
        if (f.size < 4 + CHECKSUM_BYTES || u8(f, 1) != T_EVENT) return null
        return EventPacket(u8(f, 2), u8(f, 3))
    }

    fun encodeEvent(state: Int, param: Int): ByteArray = frame(T_EVENT, byteArrayOf(state.toByte(), param.toByte()))

    // =============================================================================================
    // Compressed spectrum
    // =============================================================================================

    fun divisorOf(type: Int): Int? = when (type) { T_SPECTRUM_1 -> 1; T_SPECTRUM_3 -> 3; T_SPECTRUM_9 -> 9; else -> null }

    class SpectrumFragment(
        /** 1, 3 or 9 full-resolution channels per value. */
        val divisor: Int,
        /** First full-resolution channel (header X). */
        val startChannel: Int,
        /** Value per point, already ÷ divisor (= counts per full-resolution channel). */
        val values: DoubleArray,
        /** The data ran into the checksum before a block was complete. */
        val truncated: Boolean,
    ) {
        val endChannel: Int get() = minOf(FULL_CHANNELS, startChannel + values.size * divisor)
    }

    /**
     * Decodes a validated spectrum frame (API.md §4.4):
     * `size | type | X (u16 LE, full-res channel) | first value (u24 LE) | blocks… | checksum`.
     * Block = control byte (`0` → one 24-bit delta; else bits 7–6 type, bits 5–0 count) + deltas:
     * type 0 two signed nibbles per byte (high first), 1 int8, 2 two int12 per 3 bytes, 3 int16 LE,
     * 4 one int24 LE. A control byte is only read before `size − 4`, data up to the checksum.
     * Deltas accumulate; each running value ÷ divisor fills `divisor` channels from X on.
     */
    fun parseSpectrum(f: ByteArray): SpectrumFragment? {
        val n = f.size
        val div = if (n >= 2) divisorOf(u8(f, 1)) else null
        if (div == null || n < 7 + CHECKSUM_BYTES) return null
        val start = u16(f, 2)
        if (start > MAX_START_CHANNEL) return null
        val capacity = (FULL_CHANNELS - start + div - 1) / div
        var cur = signExtend(u24(f, 4).toInt(), 24)
        val out = ArrayList<Double>(256)
        out += cur.toDouble() / div
        val end = n - CHECKSUM_BYTES
        var p = 7
        var truncated = false
        fun add(d: Long): Boolean {
            cur += d
            if (out.size >= capacity) return false
            out += cur.toDouble() / div
            return true
        }
        loop@ while (p < end - 1) {
            val b = u8(f, p++)
            val type = if (b == 0) 4 else b ushr 6
            val amount = if (b == 0) 1 else b and 0x3F
            val need = when (type) {
                0 -> (amount + 1) / 2
                1 -> amount
                2 -> 3 * (amount / 2) + 2 * (amount % 2)
                3 -> 2 * amount
                else -> 3
            }
            if (p + need > end) { truncated = true; break }
            when (type) {
                0 -> for (i in 0 until amount) {
                    val byte = u8(f, p + i / 2)
                    val nib = if (i % 2 == 0) byte ushr 4 else byte and 0x0F
                    if (!add(signExtend(nib, 4))) break@loop
                }
                1 -> for (i in 0 until amount) if (!add(f[p + i].toLong())) break@loop
                2 -> for (i in 0 until amount) {
                    val q = p + 3 * (i / 2)
                    val v = if (i % 2 == 0) (u8(f, q) shl 4) or (u8(f, q + 1) ushr 4) else ((u8(f, q + 1) and 0x0F) shl 8) or u8(f, q + 2)
                    if (!add(signExtend(v, 12))) break@loop
                }
                3 -> for (i in 0 until amount) if (!add(signExtend(u16(f, p + 2 * i), 16))) break@loop
                else -> if (!add(signExtend(u24(f, p).toInt(), 24))) break@loop
            }
            p += need
        }
        return SpectrumFragment(div, start, out.toDoubleArray(), truncated)
    }

    private fun signExtend(v: Int, bits: Int): Long {
        val m = 1 shl bits
        return (if (v >= m / 2) v - m else v).toLong()
    }

    /**
     * Encodes point values (already summed over [divisor] channels) as spectrum frames of at most
     * [maxFrame] bytes, for the fake device and tests. Frames end where the next block won't fit.
     */
    fun encodeSpectrum(sums: LongArray, divisor: Int, startFullChannel: Int = 0, maxFrame: Int = MAX_FRAME): List<ByteArray> {
        val type = when (divisor) { 1 -> T_SPECTRUM_1; 3 -> T_SPECTRUM_3; 9 -> T_SPECTRUM_9; else -> error("divisor $divisor") }
        val frames = ArrayList<ByteArray>()
        var k = 0
        while (k < sums.size) {
            val body = java.io.ByteArrayOutputStream()
            val bodyMax = maxFrame - 7 - CHECKSUM_BYTES
            var prev = sums[k]
            val head = ByteArray(5)
            putU16(head, 0, startFullChannel + k * divisor)
            putU24(head, 2, prev)
            k++
            while (k < sums.size) {
                // a run of deltas with the same smallest type (at most 63)
                val t = deltaType(sums[k] - prev)
                val run = ArrayList<Long>()
                var q = k
                var last = prev
                while (q < sums.size && run.size < (if (t == 4) 1 else 63)) {
                    val d = sums[q] - last
                    if (deltaType(d) != t) break
                    run += d; last = sums[q]; q++
                }
                var block = encodeBlock(t, run)
                if (body.size() + block.size > bodyMax) {
                    // shorten the run to what still fits (never below one value)
                    var m = run.size
                    while (m > 1 && body.size() + encodeBlock(t, run.subList(0, m)).size > bodyMax) m--
                    block = encodeBlock(t, run.subList(0, m))
                    if (body.size() + block.size > bodyMax) break
                    q = k + m
                    last = sums[q - 1]
                }
                body.write(block)
                prev = last
                k = q
            }
            frames += frame(type, head + body.toByteArray())
        }
        return frames
    }

    private fun deltaType(d: Long): Int = when (d) {
        in -8L..7L -> 0
        in -128L..127L -> 1
        in -2048L..2047L -> 2
        in -32768L..32767L -> 3
        else -> 4
    }

    private fun encodeBlock(t: Int, ds: List<Long>): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        o.write(if (t == 4) 0 else (t shl 6) or ds.size)
        when (t) {
            0 -> ds.chunked(2).forEach { p -> o.write(((p[0].toInt() and 0xF) shl 4) or ((p.getOrNull(1)?.toInt() ?: 0) and 0xF)) }
            1 -> ds.forEach { o.write(it.toInt() and 0xFF) }
            2 -> ds.chunked(2).forEach { p ->
                val a = p[0].toInt() and 0xFFF
                val b = (p.getOrNull(1)?.toInt() ?: 0) and 0xFFF
                o.write(a ushr 4)
                o.write(((a and 0xF) shl 4) or (b ushr 8))
                if (p.size == 2) o.write(b and 0xFF)
            }
            3 -> ds.forEach { o.write(it.toInt() and 0xFF); o.write((it.toInt() ushr 8) and 0xFF) }
            else -> ds.forEach { val v = it.toInt(); o.write(v and 0xFF); o.write((v ushr 8) and 0xFF); o.write((v ushr 16) and 0xFF) }
        }
        return o.toByteArray()
    }

    /**
     * Merges fragments into a full-resolution spectrum. A value of a ÷div fragment fills its `div`
     * full channels (as API.md §4.4 does); finer fragments win over coarser ones.
     */
    class SpectrumAssembler(val channels: Int = FULL_CHANNELS) {
        val values = DoubleArray(channels)
        /** 0 = not covered yet, else the divisor that filled the channel. */
        val resolution = IntArray(channels)

        fun apply(fr: SpectrumFragment) {
            for (k in fr.values.indices) {
                val base = fr.startChannel + k * fr.divisor
                for (i in 0 until fr.divisor) {
                    val ch = base + i
                    if (ch !in 0 until channels) continue
                    if (resolution[ch] == 0 || fr.divisor <= resolution[ch]) {
                        values[ch] = fr.values[k]
                        resolution[ch] = fr.divisor
                    }
                }
            }
        }

        val coveredChannels: Int get() = resolution.count { it != 0 }
        val complete: Boolean get() = resolution.all { it == 1 }
        val coarsestDivisor: Int get() = resolution.maxOrNull() ?: 0

        fun counts(): LongArray = LongArray(channels) { Math.round(values[it].coerceAtLeast(0.0)) }
    }

    // ---- byte helpers ----------------------------------------------------------------------------

    fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    fun u16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    fun s16(b: ByteArray, i: Int): Int = u16(b, i).let { if (it >= 0x8000) it - 0x10000 else it }
    fun u24(b: ByteArray, i: Int): Long = (u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16)).toLong()
    fun u32(b: ByteArray, i: Int): Long = u24(b, i) or (u8(b, i + 3).toLong() shl 24)
    internal fun putU16(b: ByteArray, i: Int, v: Int) { b[i] = v.toByte(); b[i + 1] = (v ushr 8).toByte() }
    internal fun putU24(b: ByteArray, i: Int, v: Long) { b[i] = v.toByte(); b[i + 1] = (v ushr 8).toByte(); b[i + 2] = (v ushr 16).toByte() }
    internal fun putU32(b: ByteArray, i: Int, v: Long) { putU24(b, i, v); b[i + 3] = (v ushr 24).toByte() }

    fun hex(s: String): ByteArray = s.split(' ', ':').filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()
    fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
}
