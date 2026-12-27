package app.fieldtick.printing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LinkKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BrotherPrinterStoreTest {
    private val wifi = BrotherPrinter("a", "Lab QL", BrotherModel.QL_820NWB, LinkKind.WIFI_TCP, host = "192.0.2.50", port = 9100, defaultMediaId = "ql-c62", rotate180 = true)
    private val bt = BrotherPrinter("b", "Tape", BrotherModel.PT_P910BT, LinkKind.BLUETOOTH_SPP, btAddress = "02:00:5E:00:00:01", btName = "PT-P910BT0000")

    @Test fun codecRoundTripsAndSurvivesGarbage() {
        val list = listOf(wifi, bt)
        assertThat(BrotherPrinterCodec.decode(BrotherPrinterCodec.encode(list))).isEqualTo(list)
        assertThat(BrotherPrinterCodec.decode(null)).isEmpty()
        assertThat(BrotherPrinterCodec.decode("not json")).isEmpty()
        // A removed model or link kind drops only that entry.
        val json = BrotherPrinterCodec.encode(list).replace("QL_820NWB", "QL_9999")
        assertThat(BrotherPrinterCodec.decode(json).map { it.id }).containsExactly("b")
    }

    @Test fun addressParsing() {
        assertThat(PrinterAddress.parse("192.168.1.50")).isEqualTo("192.168.1.50" to 9100)
        assertThat(PrinterAddress.parse(" 10.0.0.7:9101 ")).isEqualTo("10.0.0.7" to 9101)
        assertThat(PrinterAddress.parse("brother-ql.local")).isEqualTo("brother-ql.local" to 9100)
        for (bad in listOf("", "  ", "300.1.1.1", "1.2.3", "http://1.2.3.4", "1.2.3.4/x", "a b", "host:", "host:0", "host:70000", "host:abc", "::1", "-bad.local", "a..b", "1.2.3.4.5")) {
            assertThat(PrinterAddress.parse(bad)).isNull()
        }
    }

    @Test fun storeKeepsPrintersAndTheDefault() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("test_printers_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = BrotherPrinterStore(prefs)
        assertThat(store.printers.value).isEmpty()
        val first = store.add(wifi.copy(id = ""))
        assertThat(first.id).isNotEmpty()
        assertThat(store.defaultId.value).isEqualTo(first.id) // the first printer becomes the default
        val second = store.add(bt)
        assertThat(store.defaultId.value).isEqualTo(first.id)
        store.setDefault(second.id)
        store.update(second.id) { it.copy(defaultMediaId = "pt-tze24") }
        assertThat(store.get(second.id)!!.defaultMediaId).isEqualTo("pt-tze24")
        // Persisted: a new store over the same file sees everything.
        val again = BrotherPrinterStore(prefs)
        assertThat(again.printers.value.map { it.id }).containsExactly(first.id, second.id)
        assertThat(again.defaultId.value).isEqualTo(second.id)
        again.remove(second.id)
        assertThat(again.defaultId.value).isEqualTo(first.id)
        assertThat(again.printers.value.map { it.id }).containsExactly(first.id)
    }

    @Test fun addressForDisplay() {
        assertThat(wifi.address).isEqualTo("192.0.2.50")
        assertThat(wifi.copy(port = 9101).address).isEqualTo("192.0.2.50:9101")
        assertThat(bt.address).isEqualTo("PT-P910BT0000")
    }

    @Test fun discoveryOnlyKeepsBrotherPrinters() {
        val ok = BrotherDiscovery.candidateOf("Brother QL-820NWB", "192.0.2.9", "_pdl-datastream._tcp", 9100, emptyMap())
        assertThat(ok!!.model).isEqualTo(BrotherModel.QL_820NWB)
        assertThat(ok.port).isEqualTo(9100)
        // The LPD / IPP ports are not the raw print port.
        assertThat(BrotherDiscovery.candidateOf("Brother PT-P750W", "192.0.2.10", "_ipp._tcp", 631, emptyMap())!!.port).isEqualTo(9100)
        assertThat(BrotherDiscovery.candidateOf("Office printer", "192.0.2.11", "_printer._tcp", 515, mapOf("ty" to "Brother MFC"))!!.model).isNull()
        assertThat(BrotherDiscovery.candidateOf("HP LaserJet", "192.0.2.12", "_ipp._tcp", 631, mapOf("ty" to "HP LaserJet"))).isNull()
        assertThat(BrotherDiscovery.candidateOf("Brother QL-810W", "", "_ipp._tcp", 631, emptyMap())).isNull()
    }
}
