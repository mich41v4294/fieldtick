package app.fieldtick.settings.ui

import androidx.annotation.StringRes
import app.fieldtick.settings.R

/** One open-source component or data source that requires a notice. */
data class LicenseNotice(
    val name: String,
    val holder: String,
    /** SPDX-style licence name, or a localised phrase via [licenseRes] when [license] is null. */
    val license: String?,
    @StringRes val usage: Int,
    val url: String,
    @StringRes val licenseRes: Int = 0,
)

/**
 * Hand-curated credits that no dependency report can produce: protocol knowledge, ported code, bundled data and
 * data/tile services FieldTick reads at run time. Libraries (Maven artifacts) are NOT listed here: they come from the
 * resolved dependency graph (assets/licenses/libraries.tsv, generated per build variant by licensee, see
 * [LibraryNotice]). Keep in sync with NOTICE and with the
 * map attributions in :feature:map (BaseMaps.kt for the tile providers, MapLayer.kt for the
 * optional satellite/terrain/tourist layers, LidarLayer.kt for the national LIDAR/terrain
 * sources) and with the community sources (:feature:zhava, :feature:safecast, :feature:bfs).
 * AboutNoticesTest enforces the required entries and the registry coverage.
 */
internal val CuratedNotices: List<LicenseNotice> = listOf(
    LicenseNotice("cdump/radiacode", "© cdump", "MIT", R.string.about_use_protocol, "https://github.com/cdump/radiacode"),
    LicenseNotice("ha-radiacode", "© 2025 Bryan Fleming", "MIT", R.string.about_use_fw415, "https://github.com/303Bryan/ha-radiacode"),
    LicenseNotice("ScintiCore", "© 2024–2026 ok1gal (ScintiCore Project)", "MIT", R.string.about_use_scinticore, "https://github.com/OK1GAL/ScintiCore_V1"),
    LicenseNotice("OpenFreeMap", "OpenFreeMap, © OpenMapTiles", null, R.string.about_use_tiles, "https://openfreemap.org", licenseRes = R.string.about_license_attribution_free),
    LicenseNotice("OpenStreetMap", "© OpenStreetMap contributors", "ODbL 1.0", R.string.about_use_map_data, "https://www.openstreetmap.org/copyright"),
    LicenseNotice("GeoNames", "Places © GeoNames (geonames.org)", "CC BY 4.0", R.string.about_use_geonames, "https://www.geonames.org/about.html"),
    LicenseNotice("Photon / Nominatim", "Place search by Photon (komoot) and Nominatim; data © OpenStreetMap contributors", "ODbL 1.0", R.string.about_use_photon, "https://photon.komoot.io"),
    LicenseNotice("Žhavá místa", "Data © Žhavá místa (zhavamista.cz) contributors", "CC BY-NC", R.string.about_use_community_zhava, "https://www.zhavamista.cz"),
    LicenseNotice("BfS ODL", "© Bundesamt für Strahlenschutz (BfS)", "Datenlizenz Deutschland – Namensnennung – Version 2.0", R.string.about_use_community_bfs, "https://odlinfo.bfs.de"),
    LicenseNotice("Safecast", "Radiation data © Safecast contributors", "CC0 1.0", R.string.about_use_community_safecast, "https://safecast.org/data/"),
    LicenseNotice("EOX Sentinel-2 cloudless", "Sentinel-2 cloudless – https://s2maps.eu by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2016 & 2017)", "CC BY 4.0", R.string.about_use_satellite_global, "https://s2maps.eu/#license"),
    LicenseNotice("OpenTopoMap", "Map style © OpenTopoMap; map data © OpenStreetMap contributors, SRTM", "CC BY-SA 3.0", R.string.about_use_tourist, "https://opentopomap.org/about"),
    LicenseNotice("ČÚZK", "Ortofoto © ČÚZK – on-line", "CC BY 4.0", R.string.about_use_cz_imagery, "https://www.cuzk.gov.cz/Predpisy/Podminky-poskytovani-prostor-dat-a-sitovych-sluzeb.aspx"),
    LicenseNotice("ČÚZK DMR 5G", "LIDAR terrain © ČÚZK", "CC BY 4.0", R.string.about_use_cz_lidar, "https://cuzk.gov.cz/Uvod/Produkty-a-sluzby/Otevrena-data/Otevrena-data-zakladni-informace.aspx"),
    LicenseNotice("GKÚ Bratislava / ÚGKK SR", "Ortofotomozaika © GKÚ Bratislava, ÚGKK SR", "CC BY 4.0", R.string.about_use_sk_imagery, "https://www.skgeodesy.sk/geoportal-en/zbgis/orthophotomosaic"),
    LicenseNotice("GKÚ Bratislava / ZBGIS DMR 5.0", "LIDAR terrain © GKÚ Bratislava, ÚGKK SR", "CC BY 4.0", R.string.about_use_sk_dmr, "https://www.gku.sk/gku/produkty-sluzby/zbgis/wms.html"),
    LicenseNotice("Freemap Slovakia / ÚGKK SR DMR 5.0", "LIDAR terrain © ÚGKK SR, 2017-2023 / Freemap Slovakia", "CC BY 4.0", R.string.about_use_sk_lidar, "https://wiki.openstreetmap.org/wiki/WikiProject_Slovakia/Sources#ÚGKK_SR_DMR_5.0"),
    LicenseNotice("GUGiK / Geoportal Poland", "LIDAR terrain © GUGiK / Geoportal.gov.pl", null, R.string.about_use_pl_lidar, "https://www.geoportal.gov.pl/en/data/digital-elevation-model-dem/", licenseRes = R.string.about_license_attribution_required),
    LicenseNotice("GeoBasis-DE / BKG", "LIDAR terrain © GeoBasis-DE / BKG, 2021", "CC BY 4.0", R.string.about_use_de_lidar, "https://creativecommons.org/licenses/by/4.0/"),
    LicenseNotice("basemap.at / Geoland", "Data source: basemap.at", "CC BY 4.0", R.string.about_use_at_lidar, "https://basemap.at/"),
    LicenseNotice("Lechner Knowledge Center", "Terrain © Lechner Knowledge Center", "CC BY 4.0", R.string.about_use_hu_lidar, "https://creativecommons.org/licenses/by/4.0/"),
    LicenseNotice("GURS / e-prostor Slovenia", "LIDAR terrain © Geodetska uprava Republike Slovenije, 2026-12-25", "CC BY 4.0", R.string.about_use_si_lidar, "https://www.e-prostor.gov.si/dostopi/javni-dostop/"),
    LicenseNotice("swisstopo / swissALTI3D", "Terrain © swisstopo, swissALTI3D", null, R.string.about_use_ch_lidar, "https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices", licenseRes = R.string.about_license_attribution_required),
    LicenseNotice("IGN Géoplateforme / LiDAR HD", "LIDAR terrain © IGN, LiDAR HD", "Licence Ouverte 2.0", R.string.about_use_fr_lidar, "https://geoservices.ign.fr/lidarhd"),
    LicenseNotice("IGN-CNIG / PNOA-LiDAR", "LIDAR surface © IGN-CNIG, PNOA-LiDAR", "CC BY 4.0", R.string.about_use_es_lidar, "https://datos.gob.es/es/catalogo/e00125901-spaign-mapa-lidar"),
    LicenseNotice("IGN-CNIG / MDT05", "Terrain © Instituto Geográfico Nacional de España, MDT05", "CC BY 4.0", R.string.about_use_es_mdt, "https://centrodedescargas.cnig.es/"),
    LicenseNotice("Digitaal Vlaanderen / DHMV II", "LIDAR terrain © Digitaal Vlaanderen, DHMV II", null, R.string.about_use_be_fl_lidar, "https://www.vlaanderen.be/digitaal-vlaanderen/onze-oplossingen/geografische-webdiensten/gebruiksrecht-en-privacyverklaring-geografische-webdiensten", licenseRes = R.string.about_license_attribution_free),
    LicenseNotice("SPW Wallonie / MNT LiDAR", "LIDAR terrain © SPW (Service public de Wallonie), 2021-2022", null, R.string.about_use_be_wa_lidar, "https://geoportail.wallonie.be/files/documents/ConditionsSPW/LicServicesSPW.pdf", licenseRes = R.string.about_license_attribution_required),
    LicenseNotice("Environment Agency / LIDAR composite", "Contains Environment Agency information © Environment Agency", "OGL v3.0", R.string.about_use_gb_lidar, "https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/"),
    LicenseNotice("AHN / Esri Nederland", "LIDAR terrain © AHN / Esri Nederland", "CC0 1.0", R.string.about_use_nl_lidar, "https://www.ahn.nl/"),
    LicenseNotice("Autonome Provinz Bozen – Südtirol", "LIDAR terrain © Autonome Provinz Bozen – Südtirol", null, R.string.about_use_it_bz_lidar, "https://geokatalog.buergernetz.bz.it/", licenseRes = R.string.about_license_attribution_required),
    LicenseNotice("Terrain Tiles (AWS Open Data)", "Mapzen; EU-DEM © Copernicus, SRTM © USGS", null, R.string.about_use_relief, "https://github.com/tilezen/joerd/blob/master/docs/attribution.md", licenseRes = R.string.about_license_attribution_required),
    LicenseNotice("LuRaCs RaysidClient", "© 2026 EBELU", "BSD 3-Clause", R.string.about_use_raysid_port, "https://github.com/EBELU/LuRaCs/tree/main/luracs/clients/RaysidClient"),
    LicenseNotice("Natural Earth", "Made with Natural Earth", null, R.string.about_use_natural_earth, "https://www.naturalearthdata.com", licenseRes = R.string.about_license_public_domain),
    LicenseNotice("Google Sans Flex", "© 2015 The Google Sans Flex Authors", "OFL 1.1", R.string.about_use_flex_font, "https://github.com/googlefonts/googlesans-flex"),
    LicenseNotice("Public Suffix List", "© Public Suffix List contributors", "MPL 2.0", R.string.about_use_publicsuffix, "https://publicsuffix.org"),
)
