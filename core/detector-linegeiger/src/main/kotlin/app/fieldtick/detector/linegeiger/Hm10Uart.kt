package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.Bonding
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.CharacteristicSpec
import app.fieldtick.detector.Chunking
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.SubscribeMode
import app.fieldtick.detector.WriteType
import java.util.UUID

/**
 * HM-10 / CC254x BLE-to-UART transparent serial service (`0xFFE0` service, `0xFFE1` read/write/notify).
 * Commonly fitted to DIY Geiger counters and Rad Pro UART-to-BLE bridges.
 */
object Hm10Uart {
    val SERVICE: UUID = GattProfile.uuid16(0xFFE0)
    val DATA: UUID = GattProfile.uuid16(0xFFE1)

    fun profile(
        name: String = "HM-10 UART (FFE0/FFE1)",
        preferredMtu: Int = 247,
        writeType: WriteType = WriteType.WITHOUT_RESPONSE,
        subscribe: SubscribeMode = SubscribeMode.NOTIFY,
        bonding: Bonding = Bonding.NONE,
        interChunkDelayMs: Long = 0,
    ): GattProfile = GattProfile(
        name = name,
        serviceUuid = SERVICE,
        characteristics = listOf(
            CharacteristicSpec(
                uuid = DATA,
                roles = setOf(CharacteristicRole.INBOUND, CharacteristicRole.WRITE),
                writeType = writeType,
                subscribe = subscribe,
                label = "HM-10 serial (FFE1)",
            ),
        ),
        preferredMtu = preferredMtu,
        chunking = Chunking.MtuPayload,
        bonding = bonding,
        interChunkDelayMs = interChunkDelayMs,
    )
}
