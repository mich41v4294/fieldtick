package app.fieldtick.map.geology

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/** What a source said about a point. */
sealed interface GeologyAnswer {
    data class Found(val unit: GeologyUnit) : GeologyAnswer

    /** A valid answer with no unit at the point (sea, outside the map). */
    data object NoUnit : GeologyAnswer
}

/** The answer could not be read (HTML error page, changed API); never cached. */
class GeologyFormatException(message: String) : Exception(message)

private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }
    ?.content?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

private fun JsonElement?.obj(): JsonObject? = this as? JsonObject

private fun httpUrl(raw: String?): String? = raw?.takeIf { it.startsWith("https://") || it.startsWith("http://") }

/**
 * Macrostrat `mobile/map_query` (CC BY 4.0): `{"success":{"data":{"burwell":[...],"macrostrat":{...},"lines":{...}}}}`.
 * An empty `burwell` list means "no unit here". Lithology names come from `macrostrat.lith` when present (the `liths`
 * field of a polygon is only a list of ids), else from the polygon's own `lith` text.
 */
object MacrostratParser {
    fun parse(body: String): GeologyAnswer {
        val root = try {
            lenient.parseToJsonElement(body).jsonObject
        } catch (e: Exception) {
            throw GeologyFormatException("not JSON")
        }
        val data = root["success"].obj()?.get("data").obj()
            ?: throw GeologyFormatException(root["error"].obj()?.get("message").text() ?: "no success.data")
        val polygon = (data["burwell"] as? JsonArray)?.firstOrNull().obj() ?: return GeologyAnswer.NoUnit
        val macro = data["macrostrat"].obj()

        val name = polygon["name"].text() ?: polygon["strat_name"].text() ?: return GeologyAnswer.NoUnit
        val liths = macro?.get("lith").let { it as? JsonArray }
            ?.mapNotNull { it.obj() }
            ?.sortedByDescending { it["prop"]?.let { p -> (p as? JsonPrimitive)?.doubleOrNull } ?: 0.0 }
            ?.mapNotNull { it["name"].text() }
            .orEmpty()
            .ifEmpty { polygon["lith"].text()?.split(';', ',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty() }

        val ref = polygon["ref"].obj()
        val credit = ref?.let { r ->
            listOfNotNull(r["authors"].text(), r["ref_year"].text(), r["ref_title"].text() ?: r["name"].text())
                .joinToString(", ").takeIf { it.isNotEmpty() }
        }
        return GeologyAnswer.Found(
            GeologyUnit(
                name = name,
                lithology = liths.distinct().take(6),
                topAgeMa = polygon["t_int_age"].number(),
                baseAgeMa = polygon["b_int_age"].number(),
                topInterval = polygon["t_int_name"].text(),
                baseInterval = polygon["b_int_name"].text(),
                description = polygon["descrip"].text()?.take(DESCRIPTION_MAX),
                sourceCredit = credit,
                sourceUrl = httpUrl(ref?.get("url").text()),
                provider = GeologyUnit.PROVIDER_MACROSTRAT,
            ),
        )
    }

    private fun JsonElement?.number(): Double? = (this as? JsonPrimitive)?.doubleOrNull

    const val DESCRIPTION_MAX = 600
}

/**
 * ArcGIS REST `identify` JSON (`{"results":[{"layerName":..,"attributes":{..}}]}`), used by the Czech and Slovak national
 * geological map services. Attribute names differ per service, so the common Czech, Slovak and English field names are tried
 * in turn. Only used once a national source is cleared for shipping (see docs/MAP_LAYER_SOURCES.md).
 */
object ArcGisIdentifyParser {
    private val nameKeys = listOf("nazev", "n\u00e1zev", "jednotka", "unit", "name", "litostratigrafia", "litostratigraficka_jednotka")
    private val lithKeys = listOf("litologie", "hornina", "petrografie", "litologia", "lithology", "horniny")
    private val ageKeys = listOf("stratigrafie", "vek", "v\u011bk", "age", "geologicky_vek", "geologicky_vek_")
    private val descKeys = listOf("popis", "description", "poznamka")

    fun parse(body: String, provider: String, sourceCredit: String, sourceUrl: String?): GeologyAnswer {
        val root = try {
            lenient.parseToJsonElement(body).jsonObject
        } catch (e: Exception) {
            throw GeologyFormatException("not JSON")
        }
        if (root["error"] != null) throw GeologyFormatException(root["error"].obj()?.get("message").text() ?: "service error")
        val results = root["results"] as? JsonArray ?: throw GeologyFormatException("no results")
        val attrs = results.firstNotNullOfOrNull { it.obj()?.get("attributes").obj() } ?: return GeologyAnswer.NoUnit
        val lower = attrs.entries.associate { it.key.lowercase() to it.value.text() }
        fun pick(keys: List<String>) = keys.firstNotNullOfOrNull { lower[it] }
        val name = pick(nameKeys) ?: return GeologyAnswer.NoUnit
        return GeologyAnswer.Found(
            GeologyUnit(
                name = name,
                lithology = pick(lithKeys)?.split(';', ',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
                baseInterval = pick(ageKeys),
                description = pick(descKeys)?.take(MacrostratParser.DESCRIPTION_MAX),
                sourceCredit = sourceCredit,
                sourceUrl = httpUrl(sourceUrl),
                provider = provider,
            ),
        )
    }
}
