package app.fieldtick.codec

/** Common checksums used by small-vendor detector protocols. */
object Checksums {
    fun sum8(b: ByteArray, from: Int = 0, to: Int = b.size): Int {
        var s = 0
        for (i in from until to) s += b[i].toInt() and 0xFF
        return s and 0xFF
    }

    fun xor8(b: ByteArray, from: Int = 0, to: Int = b.size): Int {
        var s = 0
        for (i in from until to) s = s xor (b[i].toInt() and 0xFF)
        return s
    }

    /** NMEA-style checksum: XOR of the characters (low byte of each) between `$` and `*`. */
    fun nmeaXor(body: String): Int {
        var x = 0
        for (c in body) x = x xor (c.code and 0xFF)
        return x
    }

    /** CRC-8, polynomial 0x07, init 0x00 (CRC-8/SMBUS). */
    fun crc8(b: ByteArray, from: Int = 0, to: Int = b.size, poly: Int = 0x07, init: Int = 0x00): Int {
        var crc = init
        for (i in from until to) {
            crc = crc xor (b[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 0x80 != 0) ((crc shl 1) xor poly) and 0xFF else (crc shl 1) and 0xFF }
        }
        return crc
    }

    /** CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF). */
    fun crc16Ccitt(b: ByteArray, from: Int = 0, to: Int = b.size, init: Int = 0xFFFF): Int {
        var crc = init
        for (i in from until to) {
            crc = crc xor ((b[i].toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return crc
    }

    /** CRC-16/MODBUS (poly 0xA001 reflected, init 0xFFFF). */
    fun crc16Modbus(b: ByteArray, from: Int = 0, to: Int = b.size): Int {
        var crc = 0xFFFF
        for (i in from until to) {
            crc = crc xor (b[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc
    }
}
