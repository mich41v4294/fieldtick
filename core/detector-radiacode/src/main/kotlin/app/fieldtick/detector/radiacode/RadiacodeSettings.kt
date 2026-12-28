package app.fieldtick.detector.radiacode

import app.fieldtick.detector.AlarmRange
import app.fieldtick.detector.AlertSource
import app.fieldtick.detector.CountRateUnit
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorSettings
import app.fieldtick.detector.DeviceAlarmSpec
import app.fieldtick.detector.DisplayOrientation
import app.fieldtick.detector.DisplaySpec
import app.fieldtick.detector.DoseUnit
import app.fieldtick.detector.PlannedField
import app.fieldtick.detector.RegisterWriteResult
import app.fieldtick.detector.RestoreAction
import app.fieldtick.detector.RestoreFieldResult
import app.fieldtick.detector.RestoreReport
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.SettingGroup
import app.fieldtick.detector.SettingKeys
import app.fieldtick.detector.SettingVerifyException
import app.fieldtick.detector.SettingsRestore
import app.fieldtick.protocol.CtrlBits
import app.fieldtick.protocol.DeviceConfig
import app.fieldtick.protocol.DeviceRejectedException
import app.fieldtick.protocol.RadiacodeClient
import app.fieldtick.protocol.RcSettings
import app.fieldtick.protocol.RegisterReading
import app.fieldtick.protocol.SfrInfo
import app.fieldtick.protocol.SfrType
import app.fieldtick.protocol.Vsfr
import app.fieldtick.protocol.VsfrCatalog
import app.fieldtick.protocol.hex32
import app.fieldtick.protocol.readSfrDirectory
import app.fieldtick.protocol.readVsfrBatch
import app.fieldtick.protocol.writeEnergyCalibration
import kotlin.math.roundToLong

/**
 * What this RadiaCode accepts, from its own configuration (`[DeviceParams]`), with cdump's values
 * as fallback: auto-off choices, brightness range, alarm limits in register units.
 */
internal class RadiacodeSpec(
    val autoOffS: List<Int>,
    val brightness: IntRange,
    val limits: Map<RcSettings.Quantity, RcSettings.RegisterLimits>,
    /**
     * Display languages the firmware can switch between (DEVICE_LANG). Empty = no choice: the register is still
     * there, but writes don't stick (owner report, RC-103 fw 4.15: wrote en, read back ru, twice).
     */
    val languages: List<String> = RadiacodeSettings.LANGUAGES,
) {
    val display = DisplaySpec(
        brightnessLevels = brightness,
        autoOffChoicesS = autoOffS,
        orientations = DisplayOrientation.entries,
        screenSwitch = true,
        backlightSwitch = true,
    )

    val alarms = DeviceAlarmSpec(
        levels = 2,
        doseRateMicroSvH = range(RcSettings.Quantity.DOSE_RATE, 0.01),
        doseMicroSv = range(RcSettings.Quantity.DOSE, 0.01),
        countRateCps = range(RcSettings.Quantity.COUNT_RATE, 0.1),
    )

    private fun range(q: RcSettings.Quantity, unit: Double): AlarmRange? = limits[q]?.let { l ->
        AlarmRange(l.min * unit, l.max * unit, unit, l.defaults.map { SettingKeys.double(SettingKeys.fmt(it * unit))!! })
    }

    companion object {
        fun from(config: DeviceConfig?): RadiacodeSpec = RadiacodeSpec(
            autoOffS = RcSettings.parseAutoOff(config?.param("VSFR_DISP_OFF_TIME")) ?: RcSettings.DEFAULT_AUTO_OFF_S,
            brightness = RcSettings.parseRange(config?.param("DispBacklight")) ?: RcSettings.DEFAULT_BRIGHTNESS,
            limits = RcSettings.alarmLimits(config),
            languages = languagesOf(config),
        )

        /**
         * A bilingual firmware labels its menu choices in both languages ("5 s|5 с" in `VSFR_DISP_OFF_TIME`, as on
         * fw 4.14); an English-only one doesn't ("5 s;10 s;…", fw 4.15, `Language=English`), and then has no language
         * to switch to. Without a configuration (legacy firmware) the documented en/ru choice is kept.
         */
        fun languagesOf(config: DeviceConfig?): List<String> {
            if (config == null) return RadiacodeSettings.LANGUAGES
            val labels = config.param("VSFR_DISP_OFF_TIME") ?: return RadiacodeSettings.LANGUAGES
            return if ('|' in labels) RadiacodeSettings.LANGUAGES else emptyList()
        }
    }
}

/**
 * One documented setting: snapshot key ↔ register. [encode] validates (IllegalArgumentException,
 * nothing sent) and returns the raw u32; [decode] turns a raw read into the canonical string.
 * [mask] selects the bits compared on read-back (byte/bool registers travel in the low byte,
 * as ha-radiacode's hardware-tested reads show).
 */
internal class RcField(
    val key: String,
    val register: Int,
    val mask: Long,
    val encode: (String) -> Long,
    val decode: (Long) -> String?,
)

/**
 * The detector's settings over [client]: read, validated + verified writes, restore and the raw
 * developer write. Every write is followed by a read-back; callers hold the connection's op lock.
 */
internal class RadiacodeSettings(
    private val client: RadiacodeClient,
    val spec: RadiacodeSpec,
    private val log: (String) -> Unit,
) {
    private fun bool(s: String): Long = when (SettingKeys.bool(s)) { true -> 1; false -> 0; null -> throw IllegalArgumentException("not a boolean: $s") }
    private fun boolOf(raw: Long) = SettingKeys.fmt((raw and 0xFF) != 0L)

    private fun level(q: RcSettings.Quantity, perAppUnit: Double, what: String): (String) -> Long = { s ->
        val v = SettingKeys.double(s) ?: throw IllegalArgumentException("$what: not a number: $s")
        val raw = (v * perAppUnit).roundToLong()
        val l = spec.limits[q]
        if (l != null) require(raw in l.min..l.max) {
            "$what ${SettingKeys.fmt(v)} outside ${SettingKeys.fmt(l.min / perAppUnit)}..${SettingKeys.fmt(l.max / perAppUnit)}"
        } else require(raw >= 1) { "$what must be > 0" }
        raw
    }

    private fun maskOf(s: Set<AlertSource>): Long = s.fold(0L) { m, a -> m or (1L shl a.ordinal) }
    private fun sourcesOf(mask: Long): Set<AlertSource> = AlertSource.entries.filterTo(LinkedHashSet()) { mask and (1L shl it.ordinal) != 0L }
    private fun sources(s: String) = SettingKeys.sources(s) ?: throw IllegalArgumentException("unknown alert source in $s")

    /** Documented settings, in safe write order: levels → alert sources → enables → display → units. */
    val fields: List<RcField> = listOf(
        RcField(SettingKeys.doseRateAlarm(1), Vsfr.DR_LEV1_uR_h, FULL, level(RcSettings.Quantity.DOSE_RATE, 100.0, "dose-rate level 1")) { SettingKeys.fmt(it / 100.0) },
        RcField(SettingKeys.doseRateAlarm(2), Vsfr.DR_LEV2_uR_h, FULL, level(RcSettings.Quantity.DOSE_RATE, 100.0, "dose-rate level 2")) { SettingKeys.fmt(it / 100.0) },
        RcField(SettingKeys.doseAlarm(1), Vsfr.DS_LEV1_uR, FULL, level(RcSettings.Quantity.DOSE, 100.0, "dose level 1")) { SettingKeys.fmt(it / 100.0) },
        RcField(SettingKeys.doseAlarm(2), Vsfr.DS_LEV2_uR, FULL, level(RcSettings.Quantity.DOSE, 100.0, "dose level 2")) { SettingKeys.fmt(it / 100.0) },
        RcField(SettingKeys.countRateAlarm(1), Vsfr.CR_LEV1_cp10s, FULL, level(RcSettings.Quantity.COUNT_RATE, 10.0, "count-rate level 1")) { SettingKeys.fmt(it / 10.0) },
        RcField(SettingKeys.countRateAlarm(2), Vsfr.CR_LEV2_cp10s, FULL, level(RcSettings.Quantity.COUNT_RATE, 10.0, "count-rate level 2")) { SettingKeys.fmt(it / 10.0) },
        RcField(SettingKeys.SOUND_SOURCES, Vsfr.SOUND_CTRL, 0xFFFF, { maskOf(sources(it)) }) { SettingKeys.fmt(sourcesOf(it and 0xFFFF)) },
        // CLICKS can't vibrate (cdump set_vibro_ctrl): silently dropped, like the official app.
        RcField(SettingKeys.VIBRATION_SOURCES, Vsfr.VIBRO_CTRL, 0xFF, { maskOf(sources(it)) and CtrlBits.CLICKS.toLong().inv() }) {
            SettingKeys.fmt(sourcesOf(it and 0xFF and CtrlBits.CLICKS.toLong().inv()))
        },
        RcField(SettingKeys.SOUND_ON, Vsfr.SOUND_ON, 0xFF, ::bool, ::boolOf),
        RcField(SettingKeys.VIBRATION_ON, Vsfr.VIBRO_ON, 0xFF, ::bool, ::boolOf),
        RcField(SettingKeys.DISPLAY_BRIGHTNESS, Vsfr.DISP_BRT, 0xFF, { s ->
            val v = SettingKeys.int(s) ?: throw IllegalArgumentException("brightness: not a number: $s")
            require(v in spec.brightness) { "brightness must be ${spec.brightness.first}..${spec.brightness.last}" }
            v.toLong()
        }) { (it and 0xFF).toString() },
        RcField(SettingKeys.DISPLAY_AUTO_OFF_S, Vsfr.DISP_OFF_TIME, FULL, { s ->
            val i = spec.autoOffS.indexOf(SettingKeys.int(s))
            require(i >= 0) { "auto-off must be one of ${spec.autoOffS} s" }
            i.toLong()
        }) { spec.autoOffS.getOrNull(it.toInt())?.toString() },
        RcField(SettingKeys.DISPLAY_ORIENTATION, Vsfr.DISP_DIR, 0xFF, { s ->
            when (SettingKeys.enum<DisplayOrientation>(s)) {
                DisplayOrientation.AUTO -> RcSettings.DIR_AUTO.toLong()
                DisplayOrientation.RIGHT -> RcSettings.DIR_RIGHT.toLong()
                DisplayOrientation.LEFT -> RcSettings.DIR_LEFT.toLong()
                null -> throw IllegalArgumentException("unknown orientation $s")
            }
        }) { when ((it and 0xFF).toInt()) { RcSettings.DIR_AUTO -> "AUTO"; RcSettings.DIR_RIGHT -> "RIGHT"; RcSettings.DIR_LEFT -> "LEFT"; else -> null } },
        RcField(SettingKeys.DISPLAY_ON, Vsfr.DISP_ON, 0xFF, ::bool, ::boolOf),
        RcField(SettingKeys.DISPLAY_BACKLIGHT, Vsfr.DISP_BACKLT_ON, 0xFF, ::bool, ::boolOf),
        RcField(SettingKeys.UNITS_DOSE, Vsfr.DS_UNITS, 0xFF, { s ->
            when (SettingKeys.enum<DoseUnit>(s)) { DoseUnit.SIEVERT -> 1L; DoseUnit.ROENTGEN -> 0L; null -> throw IllegalArgumentException("unknown dose unit $s") }
        }) { if ((it and 0xFF) == RcSettings.DS_UNITS_SV.toLong()) "SIEVERT" else "ROENTGEN" },
        RcField(SettingKeys.UNITS_COUNT_RATE, Vsfr.CR_UNITS, 0xFF, { s ->
            when (SettingKeys.enum<CountRateUnit>(s)) { CountRateUnit.CPM -> 1L; CountRateUnit.CPS -> 0L; null -> throw IllegalArgumentException("unknown count-rate unit $s") }
        }) { if ((it and 0xFF) == RcSettings.CR_UNITS_CPM.toLong()) "CPM" else "CPS" },
        RcField(SettingKeys.LANGUAGE, Vsfr.DEVICE_LANG, 0xFF, { s ->
            when (s.trim().lowercase()) { "en" -> RcSettings.LANG_EN.toLong(); "ru" -> RcSettings.LANG_RU.toLong(); else -> throw IllegalArgumentException("language must be one of $LANGUAGES") }
        }) { when ((it and 0xFF).toInt()) { RcSettings.LANG_EN -> "en"; RcSettings.LANG_RU -> "ru"; else -> null } },
    ).filter { it.key != SettingKeys.LANGUAGE || spec.languages.size > 1 } // single-language firmware: nothing to set or restore

    private val byKey = fields.associateBy { it.key }
    private val order = (fields.map { it.key } + CALIBRATION_KEYS).withIndex().associate { (i, k) -> k to i }

    // ---- read ------------------------------------------------------------------------------------

    private class Raw(val fields: Map<Int, Long?>, val vendor: List<Pair<SfrInfo, Long?>>)

    private suspend fun readRaw(): Raw {
        val ids = fields.map { it.register } + CALIBRATION_REGISTERS + VENDOR_REGISTERS.map { it.address }
        val values = client.readVsfrBatch(ids)
        val map = ids.zip(values).toMap()
        return Raw(map, VENDOR_REGISTERS.map { it to map[it.address] })
    }

    private fun decode(raw: Raw): DetectorSettings {
        val v = LinkedHashMap<String, String>()
        for (f in fields) raw.fields[f.register]?.let { r -> f.decode(r)?.let { v[f.key] = it } }
        val cal = CALIBRATION_REGISTERS.map { id -> raw.fields[id]?.let { Float.fromBits(it.toInt()).toDouble() }?.takeIf { it.isFinite() } }
        if (cal.all { it != null }) cal.forEachIndexed { i, a -> v[SettingKeys.calibration(i)] = SettingKeys.fmt(a!!) }
        for ((info, r) in raw.vendor) if (r != null) v[SettingKeys.VENDOR_PREFIX + info.name] = RegisterReading(info, r).display
        return DetectorSettings.fromValues(v)
    }

    suspend fun read(): DetectorSettings = decode(readRaw())

    // ---- write -----------------------------------------------------------------------------------

    /**
     * Writes the canonical [patch] values: validates all first (nothing sent on error), writes only
     * registers that differ, reads back and throws [SettingVerifyException] on a mismatch.
     */
    suspend fun apply(patch: Map<String, String>) {
        val unknown = patch.keys - byKey.keys
        require(unknown.isEmpty()) { "not writable: $unknown" }
        val encoded = fields.filter { it.key in patch }.map { it to it.encode(patch.getValue(it.key)) }
        if (encoded.isEmpty()) return
        val before = readRaw()
        checkLevelPairs(before, encoded)
        for ((f, value) in encoded) {
            val have = before.fields[f.register]
            if (have != null && (have and f.mask) == (value and f.mask)) continue
            client.writeVsfr(f.register, value.toInt())
            log("device: ${f.key} (${hex32(f.register)}) ${have?.let { "0x%X".format(it) } ?: "?"} → 0x%X".format(value))
        }
        val after = readRaw()
        for ((f, value) in encoded) {
            val got = after.fields[f.register]
            if (got == null || (got and f.mask) != (value and f.mask)) {
                throw SettingVerifyException(f.key, f.decode(value) ?: "0x%X".format(value), got?.let { f.decode(it) ?: "0x%X".format(it) })
            }
        }
    }

    /** Level 1 must not exceed level 2 once the patch is applied. */
    private fun checkLevelPairs(before: Raw, encoded: List<Pair<RcField, Long>>) {
        val next = HashMap<Int, Long?>(before.fields)
        encoded.forEach { (f, v) -> next[f.register] = v }
        for ((l1, l2, what) in LEVEL_PAIRS) {
            if (encoded.none { it.first.register == l1 || it.first.register == l2 }) continue
            val a = next[l1] ?: continue
            val b = next[l2] ?: continue
            require(a <= b) { "$what: level 1 must not be above level 2" }
        }
    }

    // ---- restore ---------------------------------------------------------------------------------

    suspend fun restore(cmd: DetectorCommand.RestoreSettings, identity: DetectorIdentity): RestoreReport {
        val groups = cmd.effectiveGroups
        val current = read().toValues()
        val plan = SettingsRestore.plan(current, cmd.snapshot.values, groups).sortedBy { order[it.key] ?: Int.MAX_VALUE }
        val results = LinkedHashMap<String, RestoreFieldResult>()
        fun result(p: PlannedField, status: RestoreStatus, after: String? = p.current, message: String? = p.note) {
            results[p.key] = RestoreFieldResult(p.key, p.group, p.current, p.target, after, status, message)
        }

        // Validate and encode everything first.
        val toWrite = ArrayList<Pair<PlannedField, Long>>()
        for (p in plan) {
            when (p.action) {
                RestoreAction.SKIP -> result(p, RestoreStatus.SKIPPED)
                RestoreAction.UNCHANGED -> result(p, RestoreStatus.UNCHANGED)
                RestoreAction.WRITE -> {
                    if (p.group == SettingGroup.CALIBRATION) continue
                    val f = byKey[p.key]
                    if (f == null) { result(p, RestoreStatus.SKIPPED, message = "not writable"); continue }
                    try { toWrite += p to f.encode(p.target) } catch (e: IllegalArgumentException) { result(p, RestoreStatus.SKIPPED, message = e.message) }
                }
            }
        }
        // Level pairs that would end up crossed are skipped as a whole.
        val targetLevels = HashMap<Int, Long>()
        for ((k, v) in current) {
            val f = byKey[k] ?: continue
            try { targetLevels[f.register] = f.encode(v) } catch (_: IllegalArgumentException) { /* current value outside limits: ignore */ }
        }
        toWrite.forEach { (p, v) -> targetLevels[byKey.getValue(p.key).register] = v }
        for ((l1, l2, what) in LEVEL_PAIRS) {
            val a = targetLevels[l1] ?: continue
            val b = targetLevels[l2] ?: continue
            if (a <= b) continue
            toWrite.removeAll { (p, _) ->
                val reg = byKey.getValue(p.key).register
                (reg == l1 || reg == l2).also { if (it) result(p, RestoreStatus.SKIPPED, message = "$what: level 1 above level 2") }
            }
        }

        // Write in safe order; a refusal is reported, link problems abort.
        val failed = HashSet<String>()
        for ((p, value) in toWrite) {
            val f = byKey.getValue(p.key)
            try {
                client.writeVsfr(f.register, value.toInt())
                log("restore: ${p.key} ${p.current} → ${p.target}")
            } catch (e: DeviceRejectedException) {
                failed += p.key
                result(p, RestoreStatus.FAILED, message = e.message)
            }
        }

        // Calibration (explicitly requested and confirmed; same unit only).
        val calPlan = plan.filter { it.group == SettingGroup.CALIBRATION }
        var calWritten = false
        if (calPlan.isNotEmpty() && calPlan.any { it.action == RestoreAction.WRITE }) {
            val same = cmd.snapshot.identity.serial.isNotBlank() && cmd.snapshot.identity.serial == identity.serial &&
                cmd.snapshot.identity.model == identity.model
            val coef = CALIBRATION_KEYS.map { k -> SettingKeys.double(cmd.snapshot.values[k]) }
            when {
                !same -> calPlan.filter { it.action == RestoreAction.WRITE }.forEach { result(it, RestoreStatus.SKIPPED, message = "calibration belongs to another unit (${cmd.snapshot.identity.serial.ifBlank { "unknown" }})") }
                coef.any { it == null } -> calPlan.filter { it.action == RestoreAction.WRITE }.forEach { result(it, RestoreStatus.SKIPPED, message = "incomplete calibration") }
                else -> try {
                    client.writeEnergyCalibration(coef[0]!!.toFloat(), coef[1]!!.toFloat(), coef[2]!!.toFloat())
                    calWritten = true
                    log("restore: energy calibration ${coef.joinToString()}")
                } catch (e: DeviceRejectedException) {
                    calPlan.filter { it.action == RestoreAction.WRITE }.forEach { result(it, RestoreStatus.FAILED, message = e.message) }
                }
            }
        }

        // Read back and verify.
        val after = read().toValues()
        for ((p, value) in toWrite) {
            if (p.key in failed) continue
            val f = byKey.getValue(p.key)
            val expected = f.decode(value)
            val got = after[p.key]
            val ok = SettingsRestore.sameValue(p.key, expected, got)
            result(p, if (ok) RestoreStatus.WRITTEN else RestoreStatus.MISMATCH, got, if (ok) null else "reads back ${got ?: "nothing"}")
        }
        if (calWritten) for (p in calPlan) {
            val got = after[p.key]
            val ok = SettingsRestore.sameValue(p.key, p.target, got)
            result(p, if (p.action == RestoreAction.UNCHANGED && ok) RestoreStatus.UNCHANGED else if (ok) RestoreStatus.WRITTEN else RestoreStatus.MISMATCH, got)
        }
        return RestoreReport(plan.mapNotNull { results[it.key] })
    }

    // ---- developer register write ------------------------------------------------------------------

    suspend fun writeRegister(address: Long, value: Long): RegisterWriteResult {
        require(address in 0..0xFFFF_FFFFL) { "address out of range" }
        val id = address.toInt()
        RegisterWritePolicy.refusal(address)?.let { throw IllegalArgumentException(it) }
        val dir = try { client.readSfrDirectory() } catch (e: DeviceRejectedException) { null }
        require(dir != null && dir.entries.isNotEmpty()) { "the detector's register directory can't be read, so raw writes are refused" }
        val info = dir.byAddress(id) ?: throw IllegalArgumentException("${hex32(id)} is not in the detector's register directory")
        require(!info.action && VsfrCatalog.byAddress(id)?.action != true) { "${info.name} is an action register" }
        val max = when {
            info.type == SfrType.BOOL -> 1L
            info.sizeBytes >= 4 -> 0xFFFF_FFFFL
            else -> (1L shl (8 * info.sizeBytes)) - 1
        }
        val min = if (info.signed && info.type != SfrType.BOOL && info.sizeBytes < 4) -(1L shl (8 * info.sizeBytes - 1)) else 0L
        require(value in min..max || (info.signed && info.sizeBytes >= 4 && value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())) {
            "${info.name} (${info.sizeBytes} B ${info.type.name.lowercase()}) can't hold $value"
        }
        val mask = if (info.sizeBytes >= 4) 0xFFFF_FFFFL else (1L shl (8 * info.sizeBytes)) - 1
        val before = client.readVsfrBatch(listOf(id)).single()
        client.writeVsfr(id, value.toInt())
        val after = client.readVsfrBatch(listOf(id)).single()
        log("developer write ${info.name} ${hex32(id)}: ${before?.let { "0x%X".format(it) }} → 0x%X, reads 0x%s".format(value and 0xFFFF_FFFFL, after?.let { "%X".format(it) }))
        return RegisterWriteResult(
            address = address, name = info.name, sizeBytes = info.sizeBytes, before = before, written = value and 0xFFFF_FFFFL,
            readBack = after, verified = after != null && (after and mask) == (value and mask),
        )
    }

    companion object {
        private const val FULL = 0xFFFF_FFFFL
        val LANGUAGES = listOf("en", "ru")
        val CALIBRATION_REGISTERS = listOf(Vsfr.CHN_TO_keV_A0, Vsfr.CHN_TO_keV_A1, Vsfr.CHN_TO_keV_A2)
        val CALIBRATION_KEYS = (0..2).map(SettingKeys::calibration)
        private val LEVEL_PAIRS = listOf(
            Triple(Vsfr.DR_LEV1_uR_h, Vsfr.DR_LEV2_uR_h, "dose rate"),
            Triple(Vsfr.DS_LEV1_uR, Vsfr.DS_LEV2_uR, "dose"),
            Triple(Vsfr.CR_LEV1_cp10s, Vsfr.CR_LEV2_cp10s, "count rate"),
        )

        /** Undocumented encodings: read and shown raw, never written by typed commands or restore. */
        val VENDOR_REGISTERS: List<SfrInfo> = listOf(
            Vsfr.SOUND_VOL, Vsfr.SOUND_BUTTON, Vsfr.DISP_CONTR, Vsfr.DISP_CTRL, Vsfr.LEDS_CTRL, Vsfr.LEDS_ON,
            Vsfr.LED0_BRT, Vsfr.LED1_BRT, Vsfr.LED2_BRT, Vsfr.LED3_BRT, Vsfr.ALARM_MODE, Vsfr.CPS_FILTER, Vsfr.RAW_FILTER, Vsfr.USE_nSv_h,
        ).map { VsfrCatalog.byAddress(it)!! }
    }
}

/**
 * Allow-list of the developer register write. The RadiaCode register directory lists address,
 * size, type and signedness only — no access flags — so writability is decided here: settings
 * registers 0x0500–0x06FF and 0x8000–0x801F, minus actions (DEVICE_ON, PLAY_SIGNAL, MS_RUN,
 * DOSE_RESET), the clock (DEVICE_TIME, managed by the handshake) and the energy calibration
 * (CHN_TO_keV_*, only through a confirmed restore). Never: BLE_TX_PWR (could cut the link),
 * measurement outputs (0x8020+), the 0xC000+ hardware/calibration block and 0xFFFF…. system registers.
 */
object RegisterWritePolicy {
    private val DENIED = setOf(
        Vsfr.DEVICE_ON, Vsfr.DEVICE_TIME, Vsfr.PLAY_SIGNAL, 0x0603 /* MS_RUN */, Vsfr.DOSE_RESET,
        Vsfr.CHN_TO_keV_A0, Vsfr.CHN_TO_keV_A1, Vsfr.CHN_TO_keV_A2,
        Vsfr.DEVICE_CTRL, Vsfr.DISP_CTRL, Vsfr.LEDS_CTRL, 0x0600 /* MS_CTRL */, 0x0601 /* MS_MODE */, 0x0602 /* MS_SUB_MODE */,
    ).map { it.toLong() }.toSet()

    /** Why [address] may not be written, or null if it may. */
    fun refusal(address: Long): String? = when {
        address >= 0xC000L -> "${hex32(address.toInt())}: hardware/system registers are never written"
        address in DENIED -> "${VsfrCatalog.byAddress(address.toInt())?.name ?: hex32(address.toInt())} is an action, control or calibration register"
        VsfrCatalog.byAddress(address.toInt())?.action == true -> "action register"
        address in 0x0500L..0x06FFL || address in 0x8000L..0x801FL -> null
        address == Vsfr.BLE_TX_PWR.toLong() -> "BLE_TX_PWR could cut the Bluetooth link"
        else -> "${hex32(address.toInt())} is not a settings register"
    }

    fun allowed(address: Long): Boolean = refusal(address) == null
}
