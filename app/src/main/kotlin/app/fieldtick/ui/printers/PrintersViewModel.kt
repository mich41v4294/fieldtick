package app.fieldtick.ui.printers

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.ble.BondedSppDevice
import app.fieldtick.ble.SppDiscovery
import app.fieldtick.brother.BrotherMedias
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LinkKind
import app.fieldtick.printing.BrotherCandidate
import app.fieldtick.printing.BrotherDiscovery
import app.fieldtick.printing.BrotherPrinter
import app.fieldtick.printing.PrinterAddress
import app.fieldtick.qr.label.LabelContent
import app.fieldtick.sessions.model.BrotherJobUi
import app.fieldtick.sessions.model.BrotherPrinterUi
import app.fieldtick.sessions.model.PrinterReadiness
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Settings › Printers: the configured printers, discovery of new ones, and the test print. */
class PrintersViewModel(private val app: FieldTickApp) : ViewModel() {
    private val graph get() = app.graph
    private val print get() = graph.labelPrint
    private val discovery = BrotherDiscovery(app)

    val printers: StateFlow<List<BrotherPrinterUi>> get() = print.printers
    val job: StateFlow<BrotherJobUi> get() = print.job
    val fieldsMask: StateFlow<Int> get() = print.fieldsMask
    val found: StateFlow<List<BrotherCandidate>> get() = discovery.found
    val scanning: StateFlow<Boolean> get() = discovery.scanning
    val discoveryAvailable: Boolean get() = discovery.available

    private val _bonded = MutableStateFlow<List<BondedSppDevice>>(emptyList())
    val bonded: StateFlow<List<BondedSppDevice>> = _bonded

    fun setFieldsMask(mask: Int) = print.setFieldsMask(mask)

    fun startDiscovery() = discovery.start()
    fun stopDiscovery() = discovery.stop()

    fun bluetoothGranted(): Boolean = SppDiscovery.hasConnectPermission(app)
    fun refreshBonded() { _bonded.value = SppDiscovery.bondedDevices(app) }

    fun missingPermissions(model: LinkKind): List<String> =
        graph.printerLinks.missingPermissions(BrotherPrinter("", "", BrotherModel.PT_P750W, model))

    fun refresh(id: String) = print.refreshStatus(id)

    /** Adds a Wi-Fi printer. Returns false when [address] is not usable. */
    fun addWifi(address: String, model: BrotherModel, name: String): Boolean {
        val (host, port) = PrinterAddress.parse(address) ?: return false
        add(BrotherPrinter(id = "", name = name.ifBlank { model.displayName }, model = model, link = LinkKind.WIFI_TCP, host = host, port = port))
        return true
    }

    fun addDiscovered(c: BrotherCandidate, model: BrotherModel) =
        add(BrotherPrinter(id = "", name = model.displayName, model = model, link = LinkKind.WIFI_TCP, host = c.host, port = c.port))

    fun addBluetooth(d: BondedSppDevice, model: BrotherModel, name: String) =
        add(BrotherPrinter(id = "", name = name.ifBlank { d.name ?: model.displayName }, model = model, link = LinkKind.BLUETOOTH_SPP, btAddress = d.address, btName = d.name.orEmpty()))

    private fun add(p: BrotherPrinter) {
        val saved = graph.printerStore.add(p)
        print.refreshStatus(saved.id)
    }

    fun remove(id: String) = graph.printerStore.remove(id)
    fun setDefault(id: String) = graph.printerStore.setDefault(id)
    fun setStock(id: String, mediaId: String?) = graph.printerStore.update(id) { it.copy(defaultMediaId = mediaId) }
    fun setRotate(id: String, on: Boolean) = graph.printerStore.update(id) { it.copy(rotate180 = on) }

    /** Prints one test label: QR code, ID and text, so orientation, size and scanning can be checked at once. */
    fun testPrint(id: String) {
        val printer = printers.value.firstOrNull { it.id == id } ?: return
        val ready = printer.readiness as? PrinterReadiness.Ready
        val media = BrotherMedias.forModel(printer.model).let { list ->
            list.firstOrNull { it.id == ready?.loaded?.id } ?: list.firstOrNull { it.id == printer.defaultMediaId }
                ?: list.firstOrNull { it.id == "ql-c62" || it.id == "pt-tze24" } ?: list.firstOrNull()
        } ?: return
        val now = LocalDateTime.now().format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
        val label = LabelContent(
            uuid = TEST_UUID, name = "FieldTick ▲ test", dateText = now, doseText = "0,12 μSv/h", note = "", person = "", locationText = "", chainText = "",
        )
        print.print(id, media.id, listOf(label))
    }

    fun clearJob() = print.clearJob()
    fun retryJob() = print.resume()
    fun cancelJob() { print.cancel(); print.clearJob() }

    override fun onCleared() { discovery.stop() }

    companion object {
        /** A well-formed ID that is on no phone: scanning the test label says "not on this phone". */
        const val TEST_UUID = "00000000-0000-4000-8000-00000000f1e1"

        fun factory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer { PrintersViewModel(context.applicationContext as FieldTickApp) }
        }
    }
}
