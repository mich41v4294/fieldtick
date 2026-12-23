package app.fieldtick.protocol

/** Unit conversions for values on the wire. */
object Units {
    /** Device dose rate (R/h or rem/h) → µSv/h. The device uses a fixed 1 R = 0.01 Sv. */
    fun doseRateToMicroSvH(raw: Double): Double = raw * 10_000.0

    /** Device dose rate → µR/h (used by the RadiaCode .rctrk format). */
    fun doseRateToMicroRH(raw: Double): Double = raw * 1_000_000.0

    /** Device accumulated dose (R or rem) → µSv. */
    fun doseToMicroSv(raw: Double): Double = raw * 10_000.0

    /** µSv/h → µR/h, the unit of the device's DR_LEV registers. */
    fun microSvHToMicroRH(uSvH: Double): Double = uSvH * 100.0

    /** µR/h (DR_LEV registers) → µSv/h; inverse of [microSvHToMicroRH]. */
    fun microRHToMicroSvH(uRH: Double): Double = uRH / 100.0
}

data class FirmwareVersion(
    val bootMajor: Int, val bootMinor: Int, val bootBuild: String,
    val major: Int, val minor: Int, val build: String,
) {
    val display: String get() = "$major.$minor"
    fun atLeast(maj: Int, min: Int): Boolean = major > maj || (major == maj && minor >= min)

    companion object {
        /** `[u16 minor][u16 major][u8 len][ascii]` for the boot loader, then the same for the application. */
        fun parse(payload: ByteArray): FirmwareVersion {
            val r = ByteReader(payload)
            val bMin = r.u16(); val bMaj = r.u16(); val bBuild = r.bytes(r.u8()).ascii()
            val tMin = r.u16(); val tMaj = r.u16(); val tBuild = r.bytes(r.u8()).ascii()
            return FirmwareVersion(bMaj, bMin, bBuild, tMaj, tMin, tBuild)
        }

        private fun ByteArray.ascii() = toString(Charsets.US_ASCII).trimEnd('\u0000').trim()
    }
}

data class ExchangeInfo(val targetId: Long, val txSize: Int, val rxSize: Int) {
    companion object {
        fun parse(payload: ByteArray): ExchangeInfo {
            if (payload.size < 8 || payload.size in 9..11) throw ProtocolException("SET_EXCHANGE reply has invalid size ${payload.size}")
            val r = ByteReader(payload)
            val info = ExchangeInfo(r.u32(), r.u16(), r.u16())
            if (info.txSize < 4 || info.rxSize < 4) throw ProtocolException("SET_EXCHANGE limits invalid: $info")
            return info
        }
    }
}

/** Serial looks like `RC-110-000001`. */
data class DeviceIdentity(val serial: String, val firmware: FirmwareVersion) {
    val model: String get() = Regex("^(RC-\\d{3}G?)").find(serial)?.value ?: "RadiaCode"

    /** Approximate Cs-137 sensitivity, cps per µSv/h (manufacturer specs). */
    val cpsPerMicroSvH: Double get() = when {
        model.startsWith("RC-110") -> 77.0
        model.startsWith("RC-103G") -> 40.0
        else -> 30.0
    }
}
