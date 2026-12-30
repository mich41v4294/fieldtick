package app.fieldtick.detector.raysid

import app.fieldtick.detector.raysid.RaysidProtocol.hex
import app.fieldtick.detector.raysid.RaysidProtocol.toHex
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Byte-exact characterization of the little-endian helpers the Raysid frames are built and parsed with. */
class RaysidByteHelpersTest {
    private val b = byteArrayOf(0x01, 0x02, 0x03, 0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0x00, 0x7F)

    @Test
    fun readsLittleEndianValues() {
        assertThat(RaysidProtocol.u8(b, 3)).isEqualTo(0xFF)
        assertThat(RaysidProtocol.u16(b, 0)).isEqualTo(0x0201)
        assertThat(RaysidProtocol.s16(b, 3)).isEqualTo(-257)
        assertThat(RaysidProtocol.s16(b, 0)).isEqualTo(0x0201)
        assertThat(RaysidProtocol.u24(b, 0)).isEqualTo(0x030201L)
        assertThat(RaysidProtocol.u24(b, 3)).isEqualTo(0x80FEFFL)
        assertThat(RaysidProtocol.u32(b, 3)).isEqualTo(0x0080FEFFL)
        assertThat(RaysidProtocol.u32(b, 4)).isEqualTo(0x7F0080FEL)
    }

    @Test
    fun writesLittleEndianValues() {
        val out = ByteArray(8)
        RaysidProtocol.putU16(out, 0, 0xABCD)
        RaysidProtocol.putU24(out, 2, 0x123456L)
        RaysidProtocol.putU32(out, 4, 0xA1B2C3D4L)
        assertThat(out.toHex()).isEqualTo("CD AB 56 34 D4 C3 B2 A1")
    }

    @Test
    fun hexFormatIsSpacedUpperCaseAndParsesSpacesAndColons() {
        assertThat(byteArrayOf(0, 0x0A, 0xFF.toByte()).toHex()).isEqualTo("00 0A FF")
        assertThat(hex("00 0a FF")).isEqualTo(byteArrayOf(0, 0x0A, 0xFF.toByte()))
        assertThat(hex("00:0A:ff")).isEqualTo(byteArrayOf(0, 0x0A, 0xFF.toByte()))
        assertThat(ByteArray(0).toHex()).isEmpty()
    }
}
