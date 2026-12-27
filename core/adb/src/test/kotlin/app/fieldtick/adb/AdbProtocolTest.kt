package app.fieldtick.adb

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Test

/**
 * The ADB wire format: 24-byte little-endian header, additive payload checksum, magic = ~command.
 * The CNXN vector is pinned byte-for-byte (it is what every ADB peer sees first).
 */
class AdbProtocolTest {

    @Test fun cnxnIsPinnedByteForByte() {
        val message = AdbProtocol.cnxn()
        // command CNXN, version 0x01000000, maxdata 4096, payload "host::\0" (7 bytes, checksum 604).
        val expected = bytesOf(
            0x43, 0x4e, 0x58, 0x4e, // command 0x4e584e43, LE
            0x00, 0x00, 0x00, 0x01, // arg0 version
            0x00, 0x10, 0x00, 0x00, // arg1 maxdata 4096
            0x07, 0x00, 0x00, 0x00, // data_length 7
            0x32, 0x02, 0x00, 0x00, // data_check 562 ('h'+'o'+'s'+'t'+':' +':'+0)
            0xbc, 0xb1, 0xa7, 0xb1, // magic ~command
            0x68, 0x6f, 0x73, 0x74, 0x3a, 0x3a, 0x00, // "host::\0"
        )
        assertThat(message).isEqualTo(expected)
    }

    @Test fun roundTripsEveryCommand() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val cnxn = AdbProtocol.readMessage(ByteArrayInputStream(AdbProtocol.cnxn()))
        assertThat(cnxn.command).isEqualTo(AdbProtocol.CMD_CNXN)
        assertThat(String(cnxn.payload, Charsets.US_ASCII)).isEqualTo("host::\u0000")
        assertThat(cnxn.arg0).isEqualTo(AdbProtocol.CONNECT_VERSION)
        assertThat(cnxn.arg1).isEqualTo(AdbProtocol.CONNECT_MAXDATA)

        val auth = AdbProtocol.readMessage(ByteArrayInputStream(AdbProtocol.auth(AdbProtocol.AUTH_SIGNATURE, payload)))
        assertThat(auth.command).isEqualTo(AdbProtocol.CMD_AUTH)
        assertThat(auth.arg0).isEqualTo(AdbProtocol.AUTH_SIGNATURE)
        assertThat(auth.payload).isEqualTo(payload)

        val open = AdbProtocol.readMessage(ByteArrayInputStream(AdbProtocol.open(3, "shell:pm install")))
        assertThat(open.command).isEqualTo(AdbProtocol.CMD_OPEN)
        assertThat(open.arg0).isEqualTo(3)
        assertThat(String(open.payload, Charsets.UTF_8)).isEqualTo("shell:pm install\u0000")

        assertThat(AdbProtocol.readMessage(ByteArrayInputStream(AdbProtocol.okay(1, 2))).command).isEqualTo(AdbProtocol.CMD_OKAY)
        assertThat(AdbProtocol.readMessage(ByteArrayInputStream(AdbProtocol.clse(1, 2))).command).isEqualTo(AdbProtocol.CMD_CLSE)

        val wrte = AdbProtocol.readMessage(ByteArrayInputStream(AdbProtocol.wrte(1, 2, payload)))
        assertThat(wrte.command).isEqualTo(AdbProtocol.CMD_WRTE)
        assertThat(wrte.arg0).isEqualTo(1)
        assertThat(wrte.arg1).isEqualTo(2)
        assertThat(wrte.payload).isEqualTo(payload)

        val stls = AdbProtocol.readMessage(ByteArrayInputStream(AdbProtocol.stls()))
        assertThat(stls.command).isEqualTo(AdbProtocol.CMD_STLS)
        assertThat(stls.arg0).isEqualTo(AdbProtocol.STLS_VERSION)
        assertThat(stls.payload).isEmpty()
    }

    @Test fun openDestinationIsNulTerminated() {
        val parsed = AdbProtocol.readMessage(ByteArrayInputStream(AdbProtocol.open(9, "sync:")))
        assertThat(parsed.arg0).isEqualTo(9)
        assertThat(parsed.payload.last()).isEqualTo(0.toByte())
        assertThat(parsed.payload.size).isEqualTo("sync:".length + 1)
    }

    @Test fun checksumIsAdditiveUnsignedSum() {
        // 0xFF + 0x01 = 256 (unsigned bytes, not signed).
        assertThat(AdbProtocol.checksum(byteArrayOf(-1, 1))).isEqualTo(256)
        assertThat(AdbProtocol.checksum(ByteArray(0))).isEqualTo(0)
    }

    @Test fun magicMismatchIsRejected() {
        val bytes = AdbProtocol.cnxn().copyOf()
        bytes[20] = (bytes[20] + 1).toByte() // corrupt the magic
        val failure = runCatching { AdbProtocol.readMessage(ByteArrayInputStream(bytes)) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(failure).hasMessageThat().contains("magic")
    }

    @Test fun absurdPayloadLengthIsRejected() {
        val bytes = AdbProtocol.cnxn().copyOf()
        // data_length lives at offset 12..15 (LE); set it to 0x7FFFFFFF.
        bytes[12] = 0xff.toByte(); bytes[13] = 0xff.toByte(); bytes[14] = 0xff.toByte(); bytes[15] = 0x7f
        val failure = runCatching { AdbProtocol.readMessage(ByteArrayInputStream(bytes)) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
    }

    @Test fun wrongChecksumIsRejected() {
        val bytes = AdbProtocol.cnxn().copyOf()
        bytes[16] = (bytes[16] + 7).toByte() // corrupt data_check
        val failure = runCatching { AdbProtocol.readMessage(ByteArrayInputStream(bytes)) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(failure).hasMessageThat().contains("checksum")
    }

    @Test fun crc32ChecksumIsAcceptedAsFallback() {
        // protocol.txt documents the field as crc32 even though every implementation sends the
        // additive sum; a peer that ever honours the document must still work.
        val payload = "device::\u0000".toByteArray(Charsets.US_ASCII)
        val crc = AdbProtocol.crc32(payload)
        val bytes = AdbProtocol.generate(AdbProtocol.CMD_CNXN, AdbProtocol.CONNECT_VERSION, 4096, payload).copyOf()
        // Overwrite data_check (offset 16..19, LE) with the CRC-32.
        bytes[16] = crc.toByte()
        bytes[17] = (crc ushr 8).toByte()
        bytes[18] = (crc ushr 16).toByte()
        bytes[19] = (crc ushr 24).toByte()
        val parsed = AdbProtocol.readMessage(ByteArrayInputStream(bytes))
        assertThat(String(parsed.payload, Charsets.US_ASCII)).isEqualTo("device::\u0000")
    }

    @Test fun truncatedStreamIsRejected() {
        val bytes = AdbProtocol.cnxn()
        val failure = runCatching { AdbProtocol.readMessage(ByteArrayInputStream(bytes.copyOfRange(0, bytes.size - 2))) }
            .exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
    }

    private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
}
