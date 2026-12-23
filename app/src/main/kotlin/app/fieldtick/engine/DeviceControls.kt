package app.fieldtick.engine

import app.fieldtick.model.AlarmConfig
import app.fieldtick.protocol.ByteWriter
import app.fieldtick.protocol.Cmd
import app.fieldtick.protocol.CtrlBits
import app.fieldtick.protocol.Framing
import app.fieldtick.protocol.RadiacodeClient
import app.fieldtick.protocol.Units
import app.fieldtick.protocol.Vsfr
import kotlin.math.roundToLong

/**
 * Detector settings written over VSFR registers. Register semantics follow cdump/radiacode (MIT);
 * every write here still needs on-device verification (see the report / PLAN §16).
 */
object DeviceControls {

    /** What the backup-alarm configuration should look like for [config]. */
    data class BackupAlarmTarget(
        val soundCtrl: Long,
        val vibroCtrl: Long,
        val soundOn: Long,
        val vibroOn: Long,
        val doseRateLevel1MicroRH: Long,
        val doseRateLevel2MicroRH: Long,
    )

    /**
     * Clicks off, alarm sound + vibration on, dose-rate levels = the app's NOTICE / WARNING thresholds, so a
     * detector whose phone link died still beeps at the first safety level. The engine mirrors the resulting
     * DOSE_RATE_ALARM1/2 events only while its own data is stale (see `AlarmRouting.shouldMirror`), at the app
     * level the register values correspond to (`DeviceAlarmLevels.forDoseRateRegisters`).
     */
    fun backupTarget(config: AlarmConfig): BackupAlarmTarget = BackupAlarmTarget(
        soundCtrl = CtrlBits.ALARMS_ONLY.toLong(),
        vibroCtrl = (CtrlBits.ALARMS_ONLY and CtrlBits.CLICKS.inv()).toLong(),
        soundOn = 1,
        vibroOn = 1,
        doseRateLevel1MicroRH = Units.microSvHToMicroRH(config.doseRateNotice).roundToLong().coerceIn(1, MAX_LEVEL),
        doseRateLevel2MicroRH = Units.microSvHToMicroRH(config.doseRateWarning).roundToLong().coerceIn(1, MAX_LEVEL),
    )

    /** Reads the sound/vibration/alarm registers; unreadable ones stay null (the read format is unverified). */
    suspend fun readAlarmRegisters(c: RadiacodeClient, log: (String) -> Unit): DeviceAlarmRegisters {
        val errors = mutableListOf<String>()
        suspend fun rd(name: String, id: Int): Long? = try {
            c.readVsfr(id)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            errors += "$name: ${e.message}"
            null
        }
        val r = DeviceAlarmRegisters(
            soundCtrl = rd("SOUND_CTRL", Vsfr.SOUND_CTRL),
            vibroCtrl = rd("VIBRO_CTRL", Vsfr.VIBRO_CTRL),
            soundOn = rd("SOUND_ON", Vsfr.SOUND_ON),
            vibroOn = rd("VIBRO_ON", Vsfr.VIBRO_ON),
            doseRateLevel1MicroRH = rd("DR_LEV1", Vsfr.DR_LEV1_uR_h),
            doseRateLevel2MicroRH = rd("DR_LEV2", Vsfr.DR_LEV2_uR_h),
            error = errors.takeIf { it.isNotEmpty() }?.joinToString("; "),
        )
        log(
            "device alarm registers: SOUND_CTRL=${hex(r.soundCtrl)} VIBRO_CTRL=${hex(r.vibroCtrl)} " +
                "SOUND_ON=${r.soundOn} VIBRO_ON=${r.vibroOn} DR_LEV1=${r.doseRateLevel1MicroRH} µR/h " +
                "DR_LEV2=${r.doseRateLevel2MicroRH} µR/h" + (r.error?.let { " (read errors: $it)" } ?: ""),
        )
        return r
    }

    /**
     * Reads and logs the registers first, then writes only the ones that differ from [config]'s target
     * (or could not be read). Order: levels first, then masks, then the enables, so the detector never
     * beeps at stale levels.
     */
    suspend fun writeBackupAlarms(c: RadiacodeClient, config: AlarmConfig, log: (String) -> Unit): DeviceAlarmRegisters {
        val before = readAlarmRegisters(c, log)
        val t = backupTarget(config)
        val writes = listOf(
            Triple("DR_LEV1", Vsfr.DR_LEV1_uR_h, t.doseRateLevel1MicroRH to before.doseRateLevel1MicroRH),
            Triple("DR_LEV2", Vsfr.DR_LEV2_uR_h, t.doseRateLevel2MicroRH to before.doseRateLevel2MicroRH),
            Triple("SOUND_CTRL", Vsfr.SOUND_CTRL, t.soundCtrl to before.soundCtrl),
            Triple("VIBRO_CTRL", Vsfr.VIBRO_CTRL, t.vibroCtrl to before.vibroCtrl),
            Triple("SOUND_ON", Vsfr.SOUND_ON, t.soundOn to before.soundOn),
            Triple("VIBRO_ON", Vsfr.VIBRO_ON, t.vibroOn to before.vibroOn),
        )
        var written = 0
        for ((name, id, values) in writes) {
            val (want, have) = values
            if (have == want) continue
            c.writeVsfr(id, want.toInt())
            written++
            log("device: $name ${hex(have)} → ${hex(want)}")
        }
        log(if (written == 0) "device backup alarms already configured" else "device backup alarms: $written register(s) written")
        return DeviceAlarmRegisters(
            soundCtrl = t.soundCtrl, vibroCtrl = t.vibroCtrl, soundOn = t.soundOn, vibroOn = t.vibroOn,
            doseRateLevel1MicroRH = t.doseRateLevel1MicroRH, doseRateLevel2MicroRH = t.doseRateLevel2MicroRH,
            backupAlarmsWritten = true, error = before.error,
        )
    }

    /** `WR_VIRT_SFR DOSE_RESET` with no value, as cdump's `dose_reset()` sends it. */
    suspend fun resetDose(c: RadiacodeClient) {
        Framing.requireOk(c.execute(Cmd.WR_VIRT_SFR, ByteWriter(4).i32(Vsfr.DOSE_RESET).toByteArray()), "dose reset")
    }

    /** Display brightness 0..9. */
    suspend fun setBrightness(c: RadiacodeClient, level: Int) {
        require(level in 0..9) { "brightness must be 0..9" }
        c.writeVsfr(Vsfr.DISP_BRT, level)
    }

    /** Display auto-off: 5, 10, 15 or 30 s (register codes 0..3, per cdump). */
    suspend fun setAutoOff(c: RadiacodeClient, seconds: Int) {
        val code = when (seconds) {
            5 -> 0
            10 -> 1
            15 -> 2
            30 -> 3
            else -> throw IllegalArgumentException("auto-off must be 5, 10, 15 or 30 s")
        }
        c.writeVsfr(Vsfr.DISP_OFF_TIME, code)
    }

    private fun hex(v: Long?) = v?.let { "0x" + it.toString(16) } ?: "?"

    /** 1 R/h (10 mSv/h), the top of the detector's range: anything above is a misconfiguration. */
    private const val MAX_LEVEL = 1_000_000L
}
