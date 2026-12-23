package app.fieldtick.protocol

import java.util.UUID

/**
 * RadiaCode BLE protocol constants.
 *
 * Derived from cdump/radiacode (MIT) and 303Bryan/ha-radiacode (MIT); see NOTICE.
 */
object RadiacodeGatt {
    val SERVICE: UUID = UUID.fromString("e63215e5-7003-49d8-96b0-b024798fb901")
    val WRITE_CHAR: UUID = UUID.fromString("e63215e6-7003-49d8-96b0-b024798fb901")
    val NOTIFY_CHAR: UUID = UUID.fromString("e63215e7-7003-49d8-96b0-b024798fb901")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** Request bytes per GATT write (all reference clients use 18). */
    const val WRITE_CHUNK = 18

    /** Advertised-name prefixes seen in the wild. Prefer matching the service UUID. */
    val NAME_PREFIXES = listOf("RC-", "RadiaCode")
}

object Cmd {
    const val GET_STATUS = 0x0005
    const val SET_EXCHANGE = 0x0007
    const val GET_VERSION = 0x000A
    const val GET_SERIAL = 0x000B
    const val FW_IMAGE_GET_INFO = 0x0012
    const val FW_SIGNATURE = 0x0101
    const val RD_HW_CONFIG = 0x0807
    const val RD_FLASH = 0x081C
    const val RD_VIRT_SFR = 0x0824
    const val WR_VIRT_SFR = 0x0825
    const val RD_VIRT_STRING = 0x0826
    const val WR_VIRT_STRING = 0x0827
    const val RD_VIRT_SFR_BATCH = 0x082A
    const val WR_VIRT_SFR_BATCH = 0x082B
    const val SET_TIME = 0x0A04

    fun name(cmd: Int): String = when (cmd) {
        GET_STATUS -> "GET_STATUS"
        SET_EXCHANGE -> "SET_EXCHANGE"
        GET_VERSION -> "GET_VERSION"
        GET_SERIAL -> "GET_SERIAL"
        RD_VIRT_SFR -> "RD_VIRT_SFR"
        WR_VIRT_SFR -> "WR_VIRT_SFR"
        RD_VIRT_STRING -> "RD_VIRT_STRING"
        WR_VIRT_STRING -> "WR_VIRT_STRING"
        RD_VIRT_SFR_BATCH -> "RD_VIRT_SFR_BATCH"
        WR_VIRT_SFR_BATCH -> "WR_VIRT_SFR_BATCH"
        SET_TIME -> "SET_TIME"
        GET_STATUS -> "GET_STATUS"
        FW_IMAGE_GET_INFO -> "FW_IMAGE_GET_INFO"
        FW_SIGNATURE -> "FW_SIGNATURE"
        RD_HW_CONFIG -> "RD_HW_CONFIG"
        RD_FLASH -> "RD_FLASH"
        else -> "0x%04x".format(cmd)
    }
}

/** Virtual string ids (argument of RD_VIRT_STRING / WR_VIRT_STRING). */
object VS {
    const val CONFIGURATION = 0x02
    const val FW_DESCRIPTOR = 0x03
    const val SERIAL_NUMBER = 0x08
    const val TEXT_MESSAGE = 0x0F
    const val MEM_SNAPSHOT = 0xE0
    const val DATA_BUF = 0x100
    const val SFR_FILE = 0x101
    const val SPECTRUM = 0x200
    const val ENERGY_CALIB = 0x202
    const val SPEC_ACCUM = 0x205
    const val SPEC_DIFF = 0x206
    const val SPEC_RESET = 0x207
}

/** Virtual special-function registers (RD_VIRT_SFR / WR_VIRT_SFR). All are 32-bit on the wire. */
object Vsfr {
    const val DEVICE_CTRL = 0x0500
    const val DEVICE_LANG = 0x0502
    const val DEVICE_ON = 0x0503
    const val DEVICE_TIME = 0x0504
    const val DISP_CTRL = 0x0510
    const val DISP_BRT = 0x0511
    const val DISP_CONTR = 0x0512
    const val DISP_OFF_TIME = 0x0513
    const val DISP_ON = 0x0514
    const val DISP_DIR = 0x0515
    const val DISP_BACKLT_ON = 0x0516
    const val SOUND_CTRL = 0x0520
    const val SOUND_VOL = 0x0521
    const val SOUND_ON = 0x0522
    const val SOUND_BUTTON = 0x0523
    const val VIBRO_CTRL = 0x0530
    const val VIBRO_ON = 0x0531
    const val LEDS_CTRL = 0x0540
    const val LED0_BRT = 0x0541
    const val LED1_BRT = 0x0542
    const val LED2_BRT = 0x0543
    const val LED3_BRT = 0x0544
    const val LEDS_ON = 0x0545
    const val ALARM_MODE = 0x05E0
    const val PLAY_SIGNAL = 0x05E1
    const val BLE_TX_PWR = 0x0700

    const val DR_LEV1_uR_h = 0x8000
    const val DR_LEV2_uR_h = 0x8001
    const val DS_UNITS = 0x8004
    const val CPS_FILTER = 0x8005
    const val RAW_FILTER = 0x8006
    const val DOSE_RESET = 0x8007
    const val CR_LEV1_cp10s = 0x8008
    const val CR_LEV2_cp10s = 0x8009
    const val USE_nSv_h = 0x800C
    const val CHN_TO_keV_A0 = 0x8010
    const val CHN_TO_keV_A1 = 0x8011
    const val CHN_TO_keV_A2 = 0x8012
    const val CR_UNITS = 0x8013
    const val DS_LEV1_uR = 0x8014
    const val DS_LEV2_uR = 0x8015
    const val CPS = 0x8020
    const val DR_uR_h = 0x8021
    const val DS_uR = 0x8022
    const val TEMP_degC = 0x8024

    // Diagnostics (read-only). Semantics per ha-radiacode (hardware-verified on RC-103 FW 4.14).
    /** SiPM bias voltage, mV (low 16 bits). */
    const val VBIAS_mV = 0xC000
    /** MCU reference voltage, mV (signed 32-bit). */
    val SYS_MCU_VREF: Int = 0xFFFF000CL.toInt()
    /** MCU temperature, centi-°C (signed 32-bit). */
    val SYS_MCU_TEMP: Int = 0xFFFF000DL.toInt()
    /** Bluetooth module firmware version (read by the official app). ADDRESS UNCERTAIN: cdump lists 0xFFFF010. */
    val SYS_FW_VER_BT: Int = 0xFFFF0010L.toInt()
}

/** Bit masks for SOUND_CTRL / VIBRO_CTRL. CLICKS is not allowed for vibration. */
object CtrlBits {
    const val BUTTONS = 1 shl 0
    const val CLICKS = 1 shl 1
    const val DOSE_RATE_ALARM_1 = 1 shl 2
    const val DOSE_RATE_ALARM_2 = 1 shl 3
    const val DOSE_RATE_OUT_OF_SCALE = 1 shl 4
    const val DOSE_ALARM_1 = 1 shl 5
    const val DOSE_ALARM_2 = 1 shl 6
    const val DOSE_OUT_OF_SCALE = 1 shl 7

    /** Every alarm source, no clicks, no button beeps. */
    const val ALARMS_ONLY = DOSE_RATE_ALARM_1 or DOSE_RATE_ALARM_2 or DOSE_RATE_OUT_OF_SCALE or
        DOSE_ALARM_1 or DOSE_ALARM_2 or DOSE_OUT_OF_SCALE
}

/** Device event codes carried by GRP_Event records. */
enum class DeviceEventCode(val code: Int) {
    POWER_OFF(0), POWER_ON(1), LOW_BATTERY_SHUTDOWN(2), CHANGE_DEVICE_PARAMS(3), DOSE_RESET(4),
    USER_EVENT(5), BATTERY_EMPTY_ALARM(6), CHARGE_START(7), CHARGE_STOP(8),
    DOSE_RATE_ALARM1(9), DOSE_RATE_ALARM2(10), DOSE_RATE_OFFSCALE(11),
    DOSE_ALARM1(12), DOSE_ALARM2(13), DOSE_OFFSCALE(14),
    TEMPERATURE_TOO_LOW(15), TEMPERATURE_TOO_HIGH(16), TEXT_MESSAGE(17), MEMORY_SNAPSHOT(18),
    SPECTRUM_RESET(19), COUNT_RATE_ALARM1(20), COUNT_RATE_ALARM2(21), COUNT_RATE_OFFSCALE(22);

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun of(code: Int): DeviceEventCode? = byCode[code]
    }
}
