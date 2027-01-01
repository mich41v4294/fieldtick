package app.fieldtick.map.pack

import app.fieldtick.map.LidarProvider
import app.fieldtick.map.MapLayerProvider
import app.fieldtick.map.TileProvider

/** Why a provider is (not) used for offline areas; the UI turns this into a sentence. */
enum class TermsBasis {
    /** The tile service explicitly allows offline downloads within stated limits. */
    EXPLICIT_LIMITS,

    /** Open licence (CC BY / CC0 / OGL / Licence Ouverte / OGD) and the service publishes no ban on caching. */
    OPEN_LICENCE,

    /** The service terms prohibit automatic harvesting or offline use. */
    PROHIBITED,

    /** No published terms; offline caching allowed by the project owner's explicit decision, with courtesy caps (see the note). */
    OWNER_DECISION,

    /** No licence or service terms that allow storing the tiles could be confirmed. */
    UNVERIFIED,
}

/**
 * What a tile provider's published terms say about storing its tiles for offline use, per **endpoint actually
 * requested** (not per data publisher: a CC BY dataset behind a third-party tile host is a different question).
 * [allowsOfflineCaching] is the only gate: it is applied to the offline style ([app.fieldtick.map.StyleComposer]),
 * to the size estimate ([app.fieldtick.map.OfflinePlanner]) and therefore to every offline pack. `false` means
 * "not allowed or not confirmed"; re-check [termsUrl] and flip it, with a new [checked] date, when that changes.
 */
data class OfflineProviderTerms(
    val provider: TileProvider,
    val allowsOfflineCaching: Boolean,
    val basis: TermsBasis,
    val termsUrl: String,
    /** Date the terms were last read (ISO). */
    val checked: String,
    /** Short factual note (English) for docs; the UI uses [basis]. */
    val note: String,
)

object OfflineProviderTermsRegistry {
    private const val D = "2026-12-27"

    val ALL: List<OfflineProviderTerms> = listOf(
        OfflineProviderTerms(
            TileProvider.OPENFREEMAP, true, TermsBasis.EXPLICIT_LIMITS, "https://openfreemap.org/quick_start/", D,
            "Offline downloads allowed up to 3,000 tiles / 50 MB per download, at most 4 parallel requests, unique User-Agent.",
        ),
        OfflineProviderTerms(
            TileProvider.AWS_TERRAIN, true, TermsBasis.OPEN_LICENCE, "https://registry.opendata.aws/terrain-tiles/", D,
            "Public open-data bucket; only attribution is required (github.com/tilezen/joerd attribution.md).",
        ),
        OfflineProviderTerms(
            TileProvider.CUZK, true, TermsBasis.OPEN_LICENCE,
            "https://www.cuzk.gov.cz/Predpisy/Podminky-poskytovani-prostor-dat-a-sitovych-sluzeb.aspx", D,
            "CC BY 4.0; network services free if the use does not harm the provider (courtesy cap 3,000 tiles).",
        ),
        OfflineProviderTerms(
            TileProvider.GKU_SK, true, TermsBasis.OPEN_LICENCE, "https://www.skgeodesy.sk/geoportal-en/zbgis/orthophotomosaic", D,
            "WMS AccessConstraints CC BY 4.0, no fees (courtesy cap).",
        ),
        OfflineProviderTerms(
            TileProvider.GKU_DMR_SK, true, TermsBasis.OPEN_LICENCE, "https://www.gku.sk/gku/produkty-sluzby/zbgis/wms.html", D,
            "ZBGIS DMR 5.0 WMS page: licence CC BY 4.0, author GKÚ Bratislava; no caching limit stated (courtesy cap). The service was down (HTTP 503) during the December 2026 outage, so it could not be re-verified live.",
        ),
        OfflineProviderTerms(
            TileProvider.FREEMAP_SK, true, TermsBasis.OWNER_DECISION, "https://wiki.openstreetmap.org/wiki/Freemap_Slovakia", D,
            "Community-run tile host (dmr5-shading.tiles.freemap.sk). OSM wiki: 'The tile sets are free, but please contact the team before using them in larger or high-traffic projects.' No published usage policy or bulk terms. Allowed for small offline packs by the project owner's decision (2026-12-27: caching once offline puts less load on their server than repeated live use), with the courtesy cap and polite rate limits; the national ÚGKK SR source stays preferred for packs and Freemap is used only where the national portal is unavailable. Permission email draft: docs/OFFLINE_PACKS.md.",
        ),
        OfflineProviderTerms(
            TileProvider.GUGIK_PL, false, TermsBasis.PROHIBITED, "https://www.geoportal.gov.pl/en/data/digital-elevation-model-dem/", D,
            "Service AccessConstraints exclude automatic image harvesting.",
        ),
        OfflineProviderTerms(
            TileProvider.BKG_DE, true, TermsBasis.OPEN_LICENCE, "https://creativecommons.org/licenses/by/4.0/", D,
            "basemap.de, CC BY 4.0 (GeoBasis-DE / BKG); no ban on caching published (courtesy cap).",
        ),
        OfflineProviderTerms(
            TileProvider.BASEMAP_AT, true, TermsBasis.OPEN_LICENCE, "https://basemap.at/en/#lizenz", D,
            "CC BY 4.0 / OGD Austria, 'any purpose, even commercially'; basemap.at itself publishes offline products and lists offline downloader tools.",
        ),
        OfflineProviderTerms(
            TileProvider.LECHNER_HU, true, TermsBasis.OPEN_LICENCE, "https://creativecommons.org/licenses/by/4.0/", D,
            "DEM25 CC BY 4.0 (the 5 m model is a separate commercial product and is not used).",
        ),
        OfflineProviderTerms(
            TileProvider.GURS_SI, true, TermsBasis.OPEN_LICENCE, "https://www.e-prostor.gov.si/dostopi/javni-dostop/", D,
            "CC BY 4.0, public services free without registration; no caching limit published on the access page (general terms not read in full).",
        ),
        OfflineProviderTerms(
            TileProvider.SWISSTOPO_CH, true, TermsBasis.OPEN_LICENCE,
            "https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices", D,
            "Free geodata (OGD), commercial use allowed; 'in the event of excessive use access may be restricted' (courtesy cap).",
        ),
        OfflineProviderTerms(
            TileProvider.IGN_FR, true, TermsBasis.OPEN_LICENCE, "https://cartes.gouv.fr/cgu", D,
            "Licence Ouverte 2.0; WMTS 'not subject to a usage limit', users must not hinder the service (courtesy cap).",
        ),
        OfflineProviderTerms(
            TileProvider.IGN_ES, true, TermsBasis.OPEN_LICENCE, "https://datos.gob.es/es/catalogo/e00125901-spaign-mapa-lidar", D,
            "CC BY 4.0 scne.es, no fees; credit IGN-CNIG.",
        ),
        OfflineProviderTerms(
            TileProvider.DIGITAAL_VLAANDEREN_BE, false, TermsBasis.UNVERIFIED,
            "https://www.vlaanderen.be/digitaal-vlaanderen/onze-oplossingen/geografische-webdiensten/gebruiksrecht-en-privacyverklaring-geografische-webdiensten", D,
            "Web services are free for everyone but the terms defer to dataset metadata, which names no licence or caching permission.",
        ),
        OfflineProviderTerms(
            TileProvider.SPW_WALLONIE_BE, false, TermsBasis.UNVERIFIED, "https://geoportail.wallonie.be/files/documents/ConditionsSPW/LicServicesSPW.pdf", D,
            "Governed by the SPW view-service conditions (PDF), which could not be retrieved to confirm that storing tiles is allowed.",
        ),
        OfflineProviderTerms(
            TileProvider.ENVIRONMENT_AGENCY_GB, true, TermsBasis.OPEN_LICENCE,
            "https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/", D,
            "Open Government Licence v3.0 permits copying and adapting; credit required.",
        ),
        OfflineProviderTerms(
            TileProvider.AHN_NL, true, TermsBasis.OPEN_LICENCE, "https://www.ahn.nl/open-data", D,
            "AHN data are open (CC0 per the PDOK metadata); served by Esri Nederland for the AHN programme, no separate service terms found (courtesy cap).",
        ),
        OfflineProviderTerms(
            TileProvider.SOUTH_TYROL_IT, false, TermsBasis.UNVERIFIED, "https://geokatalog.buergernetz.bz.it/", D,
            "Service states no fees or constraints, but the licence of the 0.5 m DTM could not be confirmed.",
        ),
        OfflineProviderTerms(
            TileProvider.EOX_SENTINEL2, true, TermsBasis.OPEN_LICENCE, "https://s2maps.eu/", D,
            "Sentinel-2 cloudless 2016 mosaic, CC BY 4.0 (courtesy cap).",
        ),
        OfflineProviderTerms(
            TileProvider.OPEN_TOPO_MAP, false, TermsBasis.PROHIBITED, "https://opentopomap.org/about", D,
            "Public tile service for interactive use; bulk downloading is only tolerated if the server is not overloaded, no offline permission.",
        ),
        OfflineProviderTerms(
            TileProvider.CENIA, false, TermsBasis.UNVERIFIED, "https://gis.cenia.cz/", D,
            "CENIA MapCache (III. vojenske mapovani); the licence of the service is still being confirmed, so no offline packs and the layer is off by default.",
        ),
    )

    private val byProvider = ALL.associateBy { it.provider }

    fun of(provider: TileProvider): OfflineProviderTerms = byProvider.getValue(provider)

    /** The one gate: may tiles of [provider] be stored for offline use? */
    fun allowsOfflineCaching(provider: TileProvider): Boolean = byProvider[provider]?.allowsOfflineCaching ?: false
}

/** The source-level flag AND the provider's terms: what offline styles and estimates must use. */
val LidarProvider.offlineCachingAllowed: Boolean
    get() = offlineAllowed && OfflineProviderTermsRegistry.allowsOfflineCaching(tileProvider)

val MapLayerProvider.offlineCachingAllowed: Boolean
    get() = offlineAllowed && OfflineProviderTermsRegistry.allowsOfflineCaching(tileProvider)
