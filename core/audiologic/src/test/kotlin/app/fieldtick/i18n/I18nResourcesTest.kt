package app.fieldtick.i18n

import app.fieldtick.audio.speech.PhraseTable
import app.fieldtick.audio.speech.PhraseTables
import app.fieldtick.audio.speech.RockPrompt
import app.fieldtick.audio.speech.RockPrompts
import app.fieldtick.audio.speech.SpeechLanguage
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards the Czech and Slovak translations of every module (terminology: docs/i18n/GLOSSARY.md).
 *
 * For each `src/main/res` folder with English `values/strings*.xml`, `values-cs` and `values-sk` must:
 * - translate every translatable string, plural and array (no extra keys either);
 * - keep the same format placeholders (`%1$s`, `%d`, `%.1f` …; order may change, types may not);
 * - give plurals all four Czech/Slovak categories: one, few, many (decimals) and other;
 * - not just copy the English text, unless the key is in [SAME_AS_ENGLISH] (units, brand names, codes);
 * - in every language, put a no-break space (`\u00A0`) between a number and its unit, so "0,12 µSv/h" or
 *   "3 min" never wrap apart on a narrow (watch) screen.
 *
 * The speech tables in core:audiologic (TTS) are checked too: every phrase exists in cs and sk.
 */
class I18nResourcesTest {

    private data class Res(val kind: String, val values: Map<String, String>, val translatable: Boolean)

    private val resDirs: List<File> = System.getProperty("fieldtick.resDirs").orEmpty()
        .split(File.pathSeparator).filter { it.isNotBlank() }.map(::File)
        .filter { File(it, "values").listFiles()?.any { f -> f.name.startsWith("strings") } == true }
    private val rootDir = File(System.getProperty("fieldtick.rootDir") ?: ".")

    private fun rel(f: File) = f.relativeToOrSelf(rootDir).path

    private fun parse(dir: File): Map<String, Res> {
        val out = LinkedHashMap<String, Res>()
        val files = dir.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        for (f in files) {
            val root = builder.parse(f).documentElement
            val nodes = root.childNodes
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as? Element ?: continue
                val name = e.getAttribute("name")
                val translatable = e.getAttribute("translatable") != "false"
                val items = e.getElementsByTagName("item")
                val values = when (e.tagName) {
                    "string" -> mapOf("" to e.textContent)
                    "plurals" -> (0 until items.length).associate { j ->
                        val it = items.item(j) as Element
                        it.getAttribute("quantity") to it.textContent
                    }
                    "string-array" -> (0 until items.length).associate { j -> j.toString() to items.item(j).textContent }
                    else -> continue
                }
                out[name] = Res(e.tagName, values, translatable)
            }
        }
        return out
    }

    private fun placeholders(s: String): List<String> =
        PLACEHOLDER.findAll(s).map { it.value }.filter { it != "%%" }.sorted().toList()

    @Test
    fun everyModuleHasStringResources() {
        assertWithMessage("no resource folders passed in (fieldtick.resDirs)").that(resDirs).isNotEmpty()
    }

    @Test
    fun czechAndSlovakAreCompleteAndConsistent() {
        val problems = mutableListOf<String>()
        var checked = 0
        for (dir in resDirs) {
            val en = parse(File(dir, "values"))
            for (loc in LOCALES) {
                val locDir = File(dir, "values-$loc")
                val tr = if (locDir.isDirectory) parse(locDir) else emptyMap()
                for ((key, res) in en) {
                    if (!res.translatable) continue
                    checked++
                    val t = tr[key]
                    if (t == null) {
                        problems += "${rel(locDir)}: missing $key"
                        continue
                    }
                    if (t.kind != res.kind) {
                        problems += "${rel(locDir)}: $key is a ${t.kind}, English has a ${res.kind}"
                        continue
                    }
                    when (res.kind) {
                        "string" -> {
                            val e = res.values.getValue("")
                            val v = t.values.getValue("")
                            if (placeholders(e) != placeholders(v)) {
                                problems += "${rel(locDir)}: $key placeholders ${placeholders(v)} != English ${placeholders(e)}"
                            }
                            if (v == e && key !in SAME_AS_ENGLISH && LETTERS.containsMatchIn(e)) {
                                problems += "${rel(locDir)}: $key is not translated (\"$e\"); translate it or add it to SAME_AS_ENGLISH"
                            }
                        }
                        "plurals" -> {
                            val missing = PLURAL_CATEGORIES - t.values.keys
                            if (missing.isNotEmpty()) problems += "${rel(locDir)}: plural $key lacks $missing"
                            val allowed = res.values.values.flatMap { placeholders(it) }.toSet()
                            for ((q, v) in t.values) {
                                val extra = placeholders(v).toSet() - allowed
                                if (extra.isNotEmpty()) problems += "${rel(locDir)}: plural $key[$q] has unknown placeholders $extra"
                            }
                            val enOther = res.values["other"]
                            val trOther = t.values["other"]
                            if (enOther != null && trOther != null && placeholders(enOther) != placeholders(trOther)) {
                                problems += "${rel(locDir)}: plural $key[other] placeholders ${placeholders(trOther)} != English ${placeholders(enOther)}"
                            }
                        }
                        "string-array" -> if (t.values.size != res.values.size) {
                            problems += "${rel(locDir)}: array $key has ${t.values.size} items, English ${res.values.size}"
                        }
                    }
                }
                for (key in tr.keys - en.keys) problems += "${rel(locDir)}: $key is not in English values/ (obsolete?)"
                for ((key, res) in en) if (!res.translatable && key in tr) {
                    problems += "${rel(locDir)}: $key is translatable=\"false\" but translated"
                }
            }
        }
        assertWithMessage("translation problems:\n" + problems.joinToString("\n")).that(problems).isEmpty()
        assertWithMessage("nothing checked").that(checked).isGreaterThan(1000)
    }

    @Test
    fun numbersAndUnitsAreJoinedByNoBreakSpaces() {
        val problems = mutableListOf<String>()
        for (dir in resDirs) {
            for (loc in listOf("") + LOCALES.map { "-$it" }) {
                val d = File(dir, "values$loc")
                if (!d.isDirectory) continue
                for ((key, res) in parse(d)) for ((q, v) in res.values) {
                    UNIT_AFTER_PLAIN_SPACE.find(v)?.let {
                        problems += "${rel(d)}: $key${if (q.isEmpty()) "" else "[$q]"} \"${it.value}\": use \\u00A0 before the unit"
                    }
                }
            }
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    @Test
    fun speechTablesAreTranslated() {
        val problems = mutableListOf<String>()
        val en = PhraseTables.EN
        for (lang in listOf(SpeechLanguage.CS, SpeechLanguage.SK)) {
            val t = PhraseTables.forLanguage(lang)
            for (f in PhraseTable::class.java.declaredFields.filter { it.type == String::class.java }) {
                f.isAccessible = true
                val v = f.get(t) as String?
                val e = f.get(en) as String?
                if (e == null) continue // optional, language-specific (labelOne)
                if (v.isNullOrBlank()) problems += "$lang: ${f.name} is blank"
                else if (v == e && f.name !in SPEECH_SAME_AS_ENGLISH) problems += "$lang: ${f.name} is not translated (\"$e\")"
                val ph = Regex("\\{\\w+\\}")
                if (e != null && v != null && ph.findAll(e).map { it.value }.toSet() != ph.findAll(v).map { it.value }.toSet()) {
                    problems += "$lang: ${f.name} placeholders differ from English"
                }
            }
            if (t.trend.keys != en.trend.keys) problems += "$lang: trend words incomplete"
            if (t.level.keys != en.level.keys) problems += "$lang: level words incomplete"
            if (t.doseRateUnits.keys != en.doseRateUnits.keys) problems += "$lang: dose-rate units incomplete"
            for (p in RockPrompt.entries) {
                val v = runCatching { RockPrompts.text(p, lang) }.getOrNull()
                if (v.isNullOrBlank()) problems += "$lang: rock prompt $p missing"
                else if (v == RockPrompts.text(p, SpeechLanguage.EN)) problems += "$lang: rock prompt $p not translated"
            }
        }
        assertWithMessage(problems.joinToString("\n")).that(problems).isEmpty()
    }

    private companion object {
        val LOCALES = listOf("cs", "sk")
        val PLURAL_CATEGORIES = setOf("one", "few", "many", "other")
        val PLACEHOLDER = Regex("%(\\d+\\$)?[-#+0,(]*\\d*(\\.\\d+)?[bBhHsScCdoxXeEfgGaA%]")
        val LETTERS = Regex("\\p{L}{3}")

        /**
         * A plain space between a number (or a numeric placeholder) and a unit. Single-letter units (s, m, h) are
         * only checked after %d/%f placeholders: after a digit or %s they can be the Czech/Slovak preposition "s"
         * ("RC-110 s vymyšlenými hodnotami").
         */
        val UNIT_AFTER_PLAIN_SPACE = Regex(
            "(\\d|%(\\d+\\$)?[-#+0,(]*\\d*(\\.\\d+)?[dfs]) (µSv/h|µSv|μSv/h|μSv|mSv/h|mSv|nSv/h|µR/h|μR/h|cps|cpm|keV|°C|dBm|ms|min|km|MB|kB|GB|Hz|%%|%)(?![\\p{L}\\d/])" +
                "|%(\\d+\\$)?[df] (s|m|h)(?![\\p{L}/])",
        )

        /** Keys whose Czech and Slovak text is rightly the same as the English one (units, codes, brand names). */
        val SAME_AS_ENGLISH = setOf(
            // Proper names of community data sources (map layers sheet)
            "ft_map_layer_zhava", "ft_map_layer_safecast", "ft_map_layer_bfs",
            // Units and pure formats
            "font_flex",
            "alarms_watchdog_realert_1m", "alarms_watchdog_realert_5m",
            "car_export_gpx", "car_export_kml", "car_export_csv", "car_export_safecast", "ft_grp_lb_dose",
            "sp_an_chain_k40", "sp_an_chain_cs137", "sp_an_chain_co60", "sp_an_chain_am241", "sp_an_chain_i131", "sp_an_chain_conf",
            "sp_an_kuth_k", "sp_an_kuth_u", "sp_an_kuth_th", "sp_an_kuth_ratio", "sp_an_line_label", "sp_an_line_net", "sp_an_line_below",
            "sp_an_value_percent", "sp_an_value_ppm", "sp_an_value_percent_below", "sp_an_value_ppm_below", "sp_an_value_ratio",
            "sp_an_field_k", "sp_an_field_u", "sp_an_field_th",
            "sp_iso_line_value", "sp_iso_chain_branch", "sp_iso_el_ra", "sp_iso_el_th", "sp_iso_el_tl", "sp_iso_el_am", "sp_iso_el_be",
            "ft_alarm_detail_dose_rate", "ft_setup_connect_rssi", "device_rssi_value", "unit_minutes_short", "ft_cov_minutes", "ft_cov_hours_minutes",
            "watch_ping_rtt", "dbg_rssi", "ft_connect_usb_choice_radpro_summary", "guard_status_value", "sp_axis_cps",
            "ap_live_cps", "ap_live_rate_none", "ap_threshold_fixed_value",
            "geo_service_google", "geo_service_mapy", "geo_service_osm",
            // Brand and product names, file formats, protocol names
            "st_br_target_brother", "jit_bluetooth_title", "welcome_title", "zm_title", "rw_protocol", "st_fmt_gpx", "st_fmt_kml", "st_fmt_geojson",
            // Technical terms that cs/sk use as is
            "dinfo_k_hw_usb", "dinfo_k_link_mtu", "dinfo_k_model", "device_model", "dinfo_section_firmware",
            "dinfo_fw_version", "dinfo_return_fw_changed", "dinfo_section_hardware", "device_firmware", "st_firmware",
            "diag_level_info", "map_offline_header", "live_log", "st_chart_log", "sp_chip_log", "cm_stat_min", "sharing_trim_minutes",
            "cm_stat_max", "st_max", "alarms_session_limit", "st_ev_alarm", "st_export", "sp_export", "cm_licence",
            "sound_mode_vario", "rec", "test_alarm_title", "ap_polarity_auto",
            "imp_img_gps", "live_sample_detail_dose_rate",
            "integrations_summary_broadcast", "integrations_summary_mqtt", "integrations_status_mqtt",
            "integrations_mqtt_port", "integrations_mqtt_client_id", "integrations_ha_header", "diag_integrations_mqtt",
            "ft_connect_tab_bluetooth", "ft_connect_tab_usb", "ft_connect_bt_ble_header", "ft_connect_net_port", "guide_cps",
            // "alarm" is the same word in cs/sk (see docs/i18n/GLOSSARY.md); the watch label is the bare word to fit the round screen
            "level_danger",
            // Detector request flow: transport names, the dBm format and the word "firmware" read the same in cs/sk
            "dreq_transport_ble", "dreq_transport_spp", "dreq_transport_usb", "dreq_transport_lan", "dreq_signal", "dreq_label_firmware",
        )

        /** Phrase-table fields that are the same in every language ("sigma", "plus minus"). */
        val SPEECH_SAME_AS_ENGLISH = setOf("plusMinus")
    }
}
