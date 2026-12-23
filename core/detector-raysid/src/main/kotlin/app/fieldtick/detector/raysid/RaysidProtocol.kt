/*
 * Raysid wire protocol for FieldTick.
 *
 * Parts of this file (the status 0x02 and spectrum-meta 0x01 layouts, the CPS field loop and
 * overload rule, the spectrum delta decoder loop, the 0x3E spectrum request and the 0x10 reset
 * encoders, and the inbound checksum comparisons) are ported from LuRaCs RaysidClient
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
 * Further facts (UUIDs, HELLO bytes, the outbound wrapping, the CPS value scaling, the battery
 * packet, the 0.446 keV/channel calibration) were taken as facts from the raysid-app technical
 * documentation (https://github.com/p01t3rge1st/raysid-app, DOKUMENTACJA_TECHNICZNA.md); no code
 * from that project was copied. See docs/drivers/RAYSID.md for the cross-check and open questions.
 */
package app.fieldtick.detector.raysid

import java.util.UUID

/**
 * Pure Raysid protocol: constants, outbound encoders, inbound checksums and parsers, the compressed
 * spectrum codec. Everything marked "verify on hardware" is consistent across both sources but was
 * not checked against a capture.
 *
 * Inbound frame model (one place, [frameSize]): `[L][type][body …][c0][c1][c2][trailer]`, where the
 * frame is `(L == 0 ? 256 : L) + 1` bytes long, the three checksum bytes sit right before the last
 * byte, and the trailer byte is not validated. Both reference clients behave exactly like this:
 * LuRaCs consumes `L + 1` bytes from a contiguous buffer and retries the spectrum checksum without
 * the last byte; raysid-app reads `L` bytes of a spectrum and ignores the rest of the notification.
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

    // ---- inbound types ---------------------------------------------------------------------------
    /** Spectrum metadata (LuRaCs `decode_spectrum_meta_packet`). */
    const val T_META = 0x01
    /** Battery, temperature and state. */
    const val T_STATUS = 0x02
    /** Seen on air, meaning unknown (LuRaCs logs and ignores them). */
    const val T_UNKNOWN_03 = 0x03
    const val T_UNKNOWN_06 = 0x06
    /** Count rate and dose rate. */
    const val T_CPS = 0x17
    /** Compressed spectrum fragments: full (÷1), medium (÷3), low (÷9) resolution. */
    const val T_SPECTRUM_1 = 0x30
    const val T_SPECTRUM_3 = 0x31
    const val T_SPECTRUM_9 = 0x32
    val SPECTRUM_TYPES = setOf(T_SPECTRUM_1, T_SPECTRUM_3, T_SPECTRUM_9)

    // ---- outbound commands -----------------------------------------------------------------------
    const val C_RESET = 0x10
    const val C_PING = 0x12
    const val C_SPECTRUM_REQUEST = 0x3E
    const val TAB_CPS = 0
    const val TAB_SPECTRUM = 1

    /** LuRaCs `EnergyRange` argument of the 0x10 reset. Not advertised (see RAYSID.md). */
    enum class EnergyRange(val code: Int) { LOW(8), MID(4), HIGH(2) }

    /** Documented connect packet: a wrapped ping (tab 0, fixed time 0x6417208F), sent twice 200 ms apart. */
    val HELLO: ByteArray = hex("FF EE EE 17 64 8F 32 12 00 64 17 20 8F 0E")
    const val HELLO_REPEAT_DELAY_MS = 200L
    /** Both clients ping every 10 s; the ping also carries the active app tab and the time. */
    const val PING_INTERVAL_MS = 10_000L
    /** LuRaCs paces writes 0.5 s apart; raysid-app sends HELLO twice 0.2 s apart. */
    const val MIN_WRITE_SPACING_MS = 200L

    /** Assumed CPS push period. Verify on hardware (neither source states it). */
    const val NOMINAL_INTERVAL_MS = 1_000L

    // ---- spectrum --------------------------------------------------------------------------------
    const val FULL_CHANNELS = 1800
    /** raysid-app: Cs-137 662 keV near channel 1485 → 0.446 keV/channel, linear. Approximate. */
    const val KEV_PER_CHANNEL = 0.446
    /** raysid-app rejects larger start channels; LuRaCs rejects channel indices ≥ 1800. */
    const val MAX_START_CHANNEL = FULL_CHANNELS - 1

    // ---- frame geometry (change here when a hardware capture says otherwise) --------------------
    /** Bytes after the declared length. */
    const val TRAILER_BYTES = 1
    /** The first checksum byte is this many bytes from the end. */
    const val CHECKSUM_FROM_END = 4
    const val MAX_FRAME = 256 + TRAILER_BYTES

    fun declaredLength(lengthByte: Int): Int = if (lengthByte == 0) 256 else lengthByte
    fun frameSize(lengthByte: Int): Int = declaredLength(lengthByte) + TRAILER_BYTES
    /** Length byte for a frame of [size] bytes. */
    fun lengthByteFor(size: Int): Int {
        val l = size - TRAILER_BYTES
        require(l in 2..256) { "frame size $size" }
        return if (l == 256) 0 else l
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

    /** LuRaCs `reset(Erange)`: `10 | energy range`. Clears the spectrum and sets the range (unverified). */
    fun reset(range: EnergyRange = EnergyRange.MID): ByteArray = wrap(byteArrayOf(C_RESET.toByte(), range.code.toByte()))

    // =============================================================================================
    // Inbound checksums
    // =============================================================================================

    /** XOR of big-endian 3-byte groups over `[from, to)`, the last group zero-padded on the right. */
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

    /**
     * CPS (0x17) check exactly as both clients do it: XOR over `[1, n−3)`; the frame's byte `n−4`
     * must equal the middle and byte `n−3` the high byte of the result. The low byte is not compared.
     */
    fun cpsChecksumOk(f: ByteArray): Boolean {
        val n = f.size
        if (n < 6) return false
        val c = xor3(f, 1, n - 3)
        return u8(f, n - 4) == (c ushr 8 and 0xFF) && u8(f, n - 3) == (c ushr 16 and 0xFF)
    }

    /** Spectrum (0x30–0x32) check: XOR over `[0, n−4)` equals the 3 bytes at `n−4` read little-endian. */
    fun spectrumChecksumOk(f: ByteArray): Boolean {
        val n = f.size
        if (n < CHECKSUM_FROM_END + 2) return false
        val at = n - CHECKSUM_FROM_END
        return xor3(f, 0, at) == (u8(f, at) or (u8(f, at + 1) shl 8) or (u8(f, at + 2) shl 16))
    }

    /** Sets the CPS checksum bytes of a frame built by a fake/test. Size must be ≡ 1 (mod 3). */
    fun sealCps(f: ByteArray): ByteArray {
        val n = f.size
        require((n - 5) % 3 == 2) { "CPS test frames need size ≡ 1 (mod 3) so byte n−4 is in the uncompared lane" }
        val c = xor3(f, 1, n - 3) // byte n−4 only touches the low lane
        f[n - 4] = (c ushr 8).toByte()
        f[n - 3] = (c ushr 16).toByte()
        f[n - 2] = xor3(f, 1, n - 3).toByte()
        return f
    }

    /** Sets the 3 LE checksum bytes at `n−4` (spectrum style). */
    fun sealSpectrumStyle(f: ByteArray): ByteArray {
        val at = f.size - CHECKSUM_FROM_END
        val c = xor3(f, 0, at)
        f[at] = c.toByte(); f[at + 1] = (c ushr 8).toByte(); f[at + 2] = (c ushr 16).toByte()
        return f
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

    data class CpsPacket(
        val cps: Double?,
        /** µSv/h. */
        val doseRateMicroSvH: Double?,
        /** raysid-app: byte 14 > 1 in an 18-length frame. Values are dropped then (as both clients do). */
        val overload: Boolean,
        /** Unpacked raw value per field code (first occurrence), for diagnostics. */
        val fields: Map<Int, Long>,
    )

    /** CPS 0x17: fields `(code, u16 LE value)` from byte 2; 2 fields if the frame is ≤ 20 bytes, else 12. */
    fun parseCps(f: ByteArray): CpsPacket? {
        val n = f.size
        if (n < 13 || u8(f, 1) != T_CPS) return null
        val overload = u8(f, 0) == 18 && n > 14 && u8(f, 14) > 1
        val count = if (n > 20) 12 else 2
        val bodyEnd = n - CHECKSUM_FROM_END
        val fields = LinkedHashMap<Int, Long>()
        for (k in 0 until count) {
            val base = 2 + 3 * k
            if (base + 2 >= bodyEnd) break
            val code = u8(f, base)
            if (code !in fields) fields[code] = unpackValue(u8(f, base + 1) or (u8(f, base + 2) shl 8))
        }
        if (overload) return CpsPacket(null, null, true, fields)
        val cps = fields[CPS_FIELD_CPS]?.let { it / 600.0 }?.takeIf { it <= MAX_PLAUSIBLE_CPS }
        val dose = fields[CPS_FIELD_DOSE]?.let { it / 60_000.0 }?.takeIf { it <= MAX_PLAUSIBLE_DOSE }
        if (cps == null) return null
        return CpsPacket(cps, dose, false, fields)
    }

    /** Builds a 13-byte CPS frame (hand-constructed layout, see RAYSID.md). */
    fun encodeCps(cps: Double, doseRateMicroSvH: Double): ByteArray {
        val f = ByteArray(13)
        f[0] = lengthByteFor(13).toByte()
        f[1] = T_CPS.toByte()
        putField(f, 2, CPS_FIELD_CPS, Math.round(cps * 600))
        putField(f, 5, CPS_FIELD_DOSE, Math.round(doseRateMicroSvH * 60_000))
        f[12] = f[0]
        return sealCps(f)
    }

    private fun putField(f: ByteArray, at: Int, code: Int, unpacked: Long) {
        val v = packValue(unpacked) ?: 0xFFFF
        f[at] = code.toByte(); f[at + 1] = v.toByte(); f[at + 2] = (v ushr 8).toByte()
    }

    data class StatusPacket(
        val temperatureC: Double,
        val batteryPct: Int,
        /** raysid-app reads "charging" as byte 5 ≠ 0; LuRaCs as byte 6 bit 0. Unverified, so both kept raw. */
        val byte5: Int?,
        val byte6: Int?,
        /** LuRaCs CH239 / AVG_CH239 (700 + u16 LE), meaning unknown (stabilisation peak?). */
        val ch239: Int?,
        val avgCh239: Int?,
        /** LuRaCs: bit 0 TEMP_OK, bit 1 CHANNEL_FULL. */
        val stateFlags: Int?,
        val uartErrors: Int?,
    )

    /** Status 0x02: temperature `u16 LE /10 − 100` °C at 2, battery % at 4; LuRaCs extras from 6 to 13. */
    fun parseStatus(f: ByteArray): StatusPacket? {
        val n = f.size
        if (n < 6 || u8(f, 1) != T_STATUS) return null
        val temp = u16(f, 2) / 10.0 - 100.0
        val battery = u8(f, 4)
        if (battery > 100 || temp < -40.0 || temp > 80.0) return null
        val ext = n >= 14
        return StatusPacket(
            temperatureC = temp,
            batteryPct = battery,
            byte5 = u8(f, 5),
            byte6 = if (n > 6) u8(f, 6) else null,
            ch239 = if (ext) 700 + u16(f, 7) else null,
            avgCh239 = if (ext) 700 + u16(f, 9) else null,
            stateFlags = if (ext) u8(f, 11) else null,
            uartErrors = if (ext) u16(f, 12) else null,
        )
    }

    /** Builds an 18-byte status frame (hand-constructed: LuRaCs layout + spectrum-style checksum + trailer). */
    fun encodeStatus(temperatureC: Double, batteryPct: Int, charging: Boolean, ch239: Int = 939, avgCh239: Int = 939, stateFlags: Int = 1): ByteArray {
        val f = ByteArray(18)
        f[0] = lengthByteFor(18).toByte()
        f[1] = T_STATUS.toByte()
        putU16(f, 2, Math.round((temperatureC + 100.0) * 10).toInt())
        putU16(f, 4, batteryPct)
        f[6] = (if (charging) 1 else 0).toByte()
        putU16(f, 7, ch239 - 700)
        putU16(f, 9, avgCh239 - 700)
        f[11] = stateFlags.toByte()
        putU16(f, 12, 0)
        f[17] = f[0]
        return sealSpectrumStyle(f)
    }

    data class MetaPacket(
        /** LuRaCs `spectrum_ticks` / accumulator "counts": total counts of the device spectrum (unverified). */
        val spectrumCounts: Long,
        /** LuRaCs `uptime` = u32 / 12: accumulation time, presumably seconds (unverified). */
        val uptimeS: Double,
        /** LuRaCs `energy`, meaning unknown. */
        val energy: Long,
        /** Counts above the spectrum range. */
        val highEnergyCounts: Long,
    )

    /** Meta 0x01 (LuRaCs): u32 LE at 2, 6 and 10, u24 LE at 14. */
    fun parseMeta(f: ByteArray): MetaPacket? {
        if (f.size < 17 || u8(f, 1) != T_META) return null
        return MetaPacket(u32(f, 2), u32(f, 6) / 12.0, u32(f, 10), u24(f, 14))
    }

    /** Builds a 22-byte meta frame (hand-constructed). */
    fun encodeMeta(m: MetaPacket): ByteArray {
        val f = ByteArray(22)
        f[0] = lengthByteFor(22).toByte()
        f[1] = T_META.toByte()
        putU32(f, 2, m.spectrumCounts)
        putU32(f, 6, Math.round(m.uptimeS * 12))
        putU32(f, 10, m.energy)
        putU24(f, 14, m.highEnergyCounts)
        f[21] = f[0]
        return sealSpectrumStyle(f)
    }

    // =============================================================================================
    // Compressed spectrum
    // =============================================================================================

    fun divisorOf(type: Int): Int? = when (type) { T_SPECTRUM_1 -> 1; T_SPECTRUM_3 -> 3; T_SPECTRUM_9 -> 9; else -> null }

    class SpectrumFragment(
        /** 1, 3 or 9 full-resolution channels per value. */
        val divisor: Int,
        /** First compressed channel (= start channel ÷ divisor). */
        val firstCompressedChannel: Int,
        /** Value per compressed channel, already ÷ divisor (= counts per full-resolution channel). */
        val values: DoubleArray,
        /** The data ran into the checksum before a block was complete. */
        val truncated: Boolean,
    ) {
        val firstFullChannel: Int get() = firstCompressedChannel * divisor
        val endFullChannel: Int get() = minOf(FULL_CHANNELS, (firstCompressedChannel + values.size) * divisor)
    }

    /**
     * Decodes a validated spectrum frame:
     * `L | type | start (u16 LE, full-res channel) | first value (u24 LE) | blocks… | checksum | trailer`.
     * Block = control byte (`0` → one 24-bit delta; else bits 7–6 type, bits 5–0 count) + deltas:
     * type 0 two signed nibbles per byte (high first), 1 int8, 2 two int12 per 3 bytes, 3 int16 LE,
     * 4 one int24 LE. Deltas accumulate; each running value ÷ divisor is one compressed channel.
     */
    fun parseSpectrum(f: ByteArray): SpectrumFragment? {
        val n = f.size
        val div = if (n >= 2) divisorOf(u8(f, 1)) else null
        if (div == null || n < 7 + CHECKSUM_FROM_END) return null
        val start = u16(f, 2)
        if (start > MAX_START_CHANNEL) return null
        val first = start / div
        val capacity = (FULL_CHANNELS + div - 1) / div - first
        var cur = u24(f, 4).toLong()
        val out = ArrayList<Double>(256)
        out += cur.toDouble() / div
        val end = n - CHECKSUM_FROM_END
        var p = 7
        var truncated = false
        fun add(d: Long): Boolean {
            cur += d
            if (out.size >= capacity) return false
            out += cur.toDouble() / div
            return true
        }
        loop@ while (p < end) {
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
        return SpectrumFragment(div, first, out.toDoubleArray(), truncated)
    }

    private fun signExtend(v: Int, bits: Int): Long {
        val m = 1 shl bits
        return (if (v >= m / 2) v - m else v).toLong()
    }

    /**
     * Encodes compressed-channel values (already summed over [divisor] channels) as spectrum frames of
     * at most [MAX_FRAME] bytes, for the fake device and tests. Full frames use length byte 0 (256)
     * and are padded with no-op control bytes `0x40` (type 1, count 0); the last frame is shorter.
     */
    fun encodeSpectrum(sums: LongArray, divisor: Int, startFullChannel: Int = 0): List<ByteArray> {
        val type = when (divisor) { 1 -> T_SPECTRUM_1; 3 -> T_SPECTRUM_3; 9 -> T_SPECTRUM_9; else -> error("divisor $divisor") }
        val frames = ArrayList<ByteArray>()
        var c = startFullChannel / divisor
        val endC = c + sums.size
        val firstC = c
        while (c < endC) {
            val body = java.io.ByteArrayOutputStream()
            val bodyMax = MAX_FRAME - 7 - CHECKSUM_FROM_END
            var prev = sums[c - firstC]
            val head = ByteArray(7)
            head[1] = type.toByte()
            putU16(head, 2, c * divisor)
            putU24(head, 4, prev)
            c++
            while (c < endC) {
                // a run of deltas with the same smallest type (at most 63)
                val d0 = sums[c - firstC] - prev
                val t = deltaType(d0)
                val run = ArrayList<Long>()
                var q = c
                var last = prev
                while (q < endC && run.size < (if (t == 4) 1 else 63)) {
                    val d = sums[q - firstC] - last
                    if (deltaType(d) != t) break
                    run += d; last = sums[q - firstC]; q++
                }
                val block = encodeBlock(t, run)
                if (body.size() + block.size > bodyMax) break
                body.write(block)
                prev = last
                c = q
            }
            val full = c < endC
            while (full && body.size() < bodyMax) body.write(0x40)
            val f = head + body.toByteArray() + ByteArray(CHECKSUM_FROM_END)
            f[0] = lengthByteFor(f.size).toByte()
            f[f.size - 1] = f[0]
            frames += sealSpectrumStyle(f)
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
     * full channels (as the raysid-app widget does); finer fragments win over coarser ones.
     */
    class SpectrumAssembler(val channels: Int = FULL_CHANNELS) {
        val values = DoubleArray(channels)
        /** 0 = not covered yet, else the divisor that filled the channel. */
        val resolution = IntArray(channels)

        fun apply(fr: SpectrumFragment) {
            for (k in fr.values.indices) {
                val base = (fr.firstCompressedChannel + k) * fr.divisor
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
    fun u24(b: ByteArray, i: Int): Long = (u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16)).toLong()
    fun u32(b: ByteArray, i: Int): Long = u24(b, i) or (u8(b, i + 3).toLong() shl 24)
    private fun putU16(b: ByteArray, i: Int, v: Int) { b[i] = v.toByte(); b[i + 1] = (v ushr 8).toByte() }
    private fun putU24(b: ByteArray, i: Int, v: Long) { b[i] = v.toByte(); b[i + 1] = (v ushr 8).toByte(); b[i + 2] = (v ushr 16).toByte() }
    private fun putU32(b: ByteArray, i: Int, v: Long) { putU24(b, i, v); b[i + 3] = (v ushr 24).toByte() }

    fun hex(s: String): ByteArray = s.split(' ', ':').filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()
    fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
}
