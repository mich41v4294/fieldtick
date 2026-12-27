package app.fieldtick.brother

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StatusAndMediaTest {
    private fun ql(e1: Int = 0, e2: Int = 0, w: Int = 62, t: Int = 0x4A, l: Int = 0, st: Int = 0) =
        PrinterStatus.parse(statusFrame(BrotherModel.QL_820NWB, e1, e2, w, t, l, st))!!

    private fun pt(e1: Int = 0, e2: Int = 0, w: Int = 24, t: Int = 0x01, st: Int = 0, note: Int = 0, ext: Int = 0, battery: Int = 0) =
        PrinterStatus.parse(statusFrame(BrotherModel.PT_P900W, e1, e2, w, t, 0, st, note, ext, battery))!!

    // ---- error bits (QL-800 reference tables (1) and (2); P900 reference tables (1), (2), (11)) -------------------

    @Test fun qlErrorInformation1() {
        assertThat(ql(e1 = 0x01).errors).containsExactly(BrotherError.NO_MEDIA)
        assertThat(ql(e1 = 0x02).errors).containsExactly(BrotherError.END_OF_MEDIA)
        assertThat(ql(e1 = 0x04).errors).containsExactly(BrotherError.CUTTER_JAM)
        assertThat(ql(e1 = 0x10).errors).containsExactly(BrotherError.PRINTER_IN_USE)
        assertThat(ql(e1 = 0x20, st = 0x04).errors).containsExactly(BrotherError.PRINTER_TURNED_OFF)
        assertThat(ql(e1 = 0x20, st = 0x00).errors).isEmpty()
        assertThat(ql(e1 = 0x40 or 0x80).errors).isEmpty() // "not used" bits
        assertThat(ql(e1 = 0x01 or 0x04).errors).containsExactly(BrotherError.NO_MEDIA, BrotherError.CUTTER_JAM)
    }

    @Test fun qlErrorInformation2() {
        assertThat(ql(e2 = 0x01).errors).containsExactly(BrotherError.WRONG_MEDIA)
        assertThat(ql(e2 = 0x02).errors).containsExactly(BrotherError.BUFFER_FULL)
        assertThat(ql(e2 = 0x04).errors).containsExactly(BrotherError.COMMUNICATION)
        assertThat(ql(e2 = 0x10).errors).containsExactly(BrotherError.COVER_OPEN)
        assertThat(ql(e2 = 0x40).errors).containsExactly(BrotherError.MEDIA_CANNOT_BE_FED)
        assertThat(ql(e2 = 0x80).errors).containsExactly(BrotherError.SYSTEM_ERROR)
        assertThat(ql(e2 = 0x20).errors).isEmpty() // cancel key (not used)
    }

    @Test fun ptErrorInformation() {
        assertThat(pt(e1 = 0x08).errors).containsExactly(BrotherError.WEAK_BATTERY)
        assertThat(pt(e1 = 0x08).hasErrors).isFalse() // weak battery alone does not block printing
        assertThat(pt(e1 = 0x01).errors).containsExactly(BrotherError.NO_MEDIA)
        assertThat(pt(e1 = 0x04).errors).containsExactly(BrotherError.CUTTER_JAM)
        assertThat(pt(e2 = 0x01).errors).containsExactly(BrotherError.WRONG_MEDIA)
        assertThat(pt(e2 = 0x08).errors).containsExactly(BrotherError.BUFFER_FULL)
        assertThat(pt(e2 = 0x10).errors).containsExactly(BrotherError.COVER_OPEN)
        assertThat(pt(e2 = 0x20).errors).containsExactly(BrotherError.OVERHEATING)
        assertThat(pt(e2 = 0x40).errors).containsExactly(BrotherError.BLACK_MARK_NOT_FOUND)
        assertThat(pt(e2 = 0x80).errors).containsExactly(BrotherError.SYSTEM_ERROR)
        assertThat(pt(ext = 0x21).errors).containsExactly(BrotherError.INCOMPATIBLE_MEDIA)
        assertThat(pt(w = 24, t = 0xFF).errors).containsExactly(BrotherError.INCOMPATIBLE_MEDIA)
        // The cover-open notification (07 = 05 type, 01) arrives without error bits on some PT models.
        assertThat(pt(st = 0x05, note = 0x01).errors).containsExactly(BrotherError.COVER_OPEN)
    }

    @Test fun statusFieldsAndModelRecognition() {
        val s = ql(w = 62, t = 0x4A, st = 0x01)
        assertThat(s.statusType).isEqualTo(StatusType.PRINTING_COMPLETED)
        assertThat(s.model).isEqualTo(BrotherModel.QL_820NWB)
        assertThat(s.isQl).isTrue()
        assertThat(PrinterStatus.parse(statusFrame(BrotherModel.QL_1110NWB))!!.model).isEqualTo(BrotherModel.QL_1110NWB)
        assertThat(PrinterStatus.parse(statusFrame(BrotherModel.PT_P910BT))!!.model).isEqualTo(BrotherModel.PT_P910BT)
        assertThat(PrinterStatus.parse(statusFrame(BrotherModel.PT_E550W))!!.model).isEqualTo(BrotherModel.PT_E550W)
        assertThat(pt(battery = 0x34).batteryPercent).isEqualTo(5)
        assertThat(pt(battery = 0x30).batteryPercent).isEqualTo(100)
        assertThat(pt(battery = 0xFF).batteryPercent).isNull()
    }

    @Test fun malformedFramesAreRejected() {
        assertThat(PrinterStatus.parse(ByteArray(31))).isNull()
        assertThat(PrinterStatus.parse(ByteArray(32))).isNull() // wrong head mark
        val good = statusFrame(BrotherModel.QL_820NWB)
        assertThat(PrinterStatus.parse(good)).isNotNull()
        val (st, next) = PrinterStatus.findIn(byteArrayOf(1, 2, 3, 0x80.toByte(), 5) + good + byteArrayOf(9))!!
        assertThat(st.model).isEqualTo(BrotherModel.QL_820NWB)
        assertThat(next).isEqualTo(37)
        assertThat(PrinterStatus.findIn(good.copyOfRange(0, 20))).isNull()
    }

    // ---- loaded-media detection ---------------------------------------------------------------------------------

    @Test fun detectsQlStock() {
        val m = BrotherModel.QL_820NWB
        assertThat(ql(w = 62, t = 0x4A).loadedMedia(m)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("ql-c62")!!))
        assertThat(ql(w = 12, t = 0x4A).loadedMedia(m)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("ql-c12")!!))
        assertThat(ql(w = 29, t = 0x4B, l = 90).loadedMedia(m)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("ql-d29x90")!!))
        assertThat(ql(w = 62, t = 0x4B, l = 100).loadedMedia(m)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("ql-d62x100")!!))
        assertThat(ql(w = 24, t = 0x4B, l = 24).loadedMedia(m)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("ql-r24")!!))
        assertThat(ql(w = 0, t = 0x00).loadedMedia(m)).isEqualTo(LoadedMedia.None)
        assertThat(ql(w = 99, t = 0x4A).loadedMedia(m)).isEqualTo(LoadedMedia.Unknown(99, 0, 0x4A))
        // 102 mm exists only on the 1296 pin models.
        assertThat(ql(w = 102, t = 0x4A).loadedMedia(BrotherModel.QL_820NWB)).isInstanceOf(LoadedMedia.Unknown::class.java)
        assertThat(ql(w = 102, t = 0x4A).loadedMedia(BrotherModel.QL_1110NWB)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("ql-c102")!!))
        assertThat(ql(w = 103, t = 0x4A).loadedMedia(BrotherModel.QL_1115NWB)).isInstanceOf(LoadedMedia.Unknown::class.java)
    }

    @Test fun detectsPtStock() {
        val m = BrotherModel.PT_P900W
        assertThat(pt(w = 24, t = 0x01).loadedMedia(m)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("pt-tze24")!!))
        assertThat(pt(w = 4, t = 0x03).loadedMedia(m)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("pt-tze3.5")!!))
        assertThat(pt(w = 12, t = 0x11).loadedMedia(m)).isEqualTo(LoadedMedia.Known(BrotherMedias.byId("pt-hse11.7")!!))
        assertThat(pt(w = 24, t = 0xFF).loadedMedia(m)).isInstanceOf(LoadedMedia.Unknown::class.java)
        assertThat(pt(w = 0, t = 0x00).loadedMedia(m)).isEqualTo(LoadedMedia.None)
        // 36 mm tape does not exist for the 128 pin PT-P750W.
        assertThat(PrinterStatus.parse(statusFrame(BrotherModel.PT_P750W, widthMm = 36, typeCode = 0x01))!!.loadedMedia(BrotherModel.PT_P750W)).isInstanceOf(LoadedMedia.Unknown::class.java)
    }

    // ---- media tables -------------------------------------------------------------------------------------------

    @Test fun everyGeometrySumsToTheHeadWidth() {
        for (media in BrotherMedias.ALL) for (fam in RasterFamily.entries) {
            val g = media.geometry(fam) ?: continue
            assertThat(g.leftPins + g.printPins + g.rightPins).isEqualTo(fam.headPins)
            if (media.isFixedLength) assertThat(g.printLengthDots).isGreaterThan(0) else assertThat(g.printLengthDots).isEqualTo(0)
        }
    }

    @Test fun printableWidthIsTheSameOnBothQlHeads() {
        for (media in BrotherMedias.QL_CONTINUOUS + BrotherMedias.QL_DIE_CUT) {
            val a = media.geometry(RasterFamily.QL_720)
            val b = media.geometry(RasterFamily.QL_1296)
            if (a != null && b != null) {
                assertThat(a.printPins).isEqualTo(b.printPins)
                assertThat(a.printLengthDots).isEqualTo(b.printLengthDots)
            }
        }
    }

    @Test fun documentedValuesSpotChecks() {
        val q = BrotherModel.QL_820NWB
        assertThat(BrotherMedias.byId("ql-c12")!!.geometryFor(q)).isEqualTo(MediaGeometry(585, 106, 29))
        assertThat(BrotherMedias.byId("ql-c29")!!.geometryFor(q)).isEqualTo(MediaGeometry(408, 306, 6))
        assertThat(BrotherMedias.byId("ql-c54")!!.geometryFor(q)).isEqualTo(MediaGeometry(130, 590, 0))
        assertThat(BrotherMedias.byId("ql-d17x54")!!.geometryFor(q)).isEqualTo(MediaGeometry(555, 165, 0, 566))
        assertThat(BrotherMedias.byId("ql-d62x100")!!.geometryFor(q)).isEqualTo(MediaGeometry(12, 696, 12, 1109))
        assertThat(BrotherMedias.byId("ql-r58")!!.geometryFor(q)).isEqualTo(MediaGeometry(51, 618, 51, 618))
        assertThat(BrotherMedias.byId("ql-d102x152")!!.geometryFor(BrotherModel.QL_1110NWB)).isEqualTo(MediaGeometry(76, 1164, 56, 1660))
        assertThat(BrotherMedias.byId("pt-tze24")!!.geometryFor(BrotherModel.PT_P910BT)).isEqualTo(MediaGeometry(112, 320, 128))
        assertThat(BrotherMedias.byId("pt-tze12")!!.geometryFor(BrotherModel.PT_P750W)).isEqualTo(MediaGeometry(29, 70, 29))
        assertThat(BrotherMedias.byId("pt-hse23.6")!!.geometryFor(BrotherModel.PT_P900W)).isEqualTo(MediaGeometry(144, 256, 160))
    }

    @Test fun mediaAvailabilityPerModel() {
        val ids = { m: BrotherModel -> BrotherMedias.forModel(m).map { it.id } }
        assertThat(ids(BrotherModel.QL_810W)).containsAtLeast("ql-c12", "ql-c62", "ql-d29x90", "ql-d54x29")
        assertThat(ids(BrotherModel.QL_810W)).containsNoneOf("ql-c102", "pt-tze24")
        assertThat(ids(BrotherModel.QL_1110NWB)).containsAtLeast("ql-c102", "ql-c103", "ql-d102x51", "ql-d103x164")
        assertThat(ids(BrotherModel.QL_1110NWB)).doesNotContain("ql-d54x29")
        assertThat(ids(BrotherModel.QL_1115NWB)).containsNoneOf("ql-c103", "ql-d103x164")
        assertThat(ids(BrotherModel.PT_P750W)).containsExactly("pt-tze3.5", "pt-tze6", "pt-tze9", "pt-tze12", "pt-tze18", "pt-tze24")
        assertThat(ids(BrotherModel.PT_P910BT)).contains("pt-tze36")
        assertThat(ids(BrotherModel.PT_P910BT)).containsAtLeast("pt-hse5.8", "pt-hse23.6")
        assertThat(BrotherMedias.ALL.map { it.id }.toSet().size).isEqualTo(BrotherMedias.ALL.size)
    }

    @Test fun modelTable() {
        assertThat(BrotherModel.QL_820NWB.transports).containsExactly(LinkKind.WIFI_TCP, LinkKind.BLUETOOTH_SPP)
        assertThat(BrotherModel.PT_P910BT.transports).containsExactly(LinkKind.BLUETOOTH_SPP)
        assertThat(BrotherModel.PT_P750W.transports).containsExactly(LinkKind.WIFI_TCP)
        assertThat(BrotherModel.entries.all { it.transports.isNotEmpty() }).isTrue()
        assertThat(BrotherModel.fromName("QL-820NWB3456")).isEqualTo(BrotherModel.QL_820NWB)
        assertThat(BrotherModel.fromName("Brother QL-810W")).isEqualTo(BrotherModel.QL_810W)
        assertThat(BrotherModel.fromName("PT-P910BT8812")).isEqualTo(BrotherModel.PT_P910BT)
        assertThat(BrotherModel.fromName("Some Speaker")).isNull()
        assertThat(BrotherModel.PT_P710BT.documented).isFalse()
        assertThat(BrotherModel.RAW_PORT).isEqualTo(9100)
        assertThat(RasterFamily.PT_560.rowBytes).isEqualTo(70)
        assertThat(RasterFamily.QL_1296.rowBytes).isEqualTo(162)
    }
}
