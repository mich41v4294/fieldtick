# Offline packs

An offline pack is everything one area needs in the field, planned at home with one tap (Map › Offline maps › **Offline packs**).

## What a pack holds

| Part | Engine | Stored |
|---|---|---|
| Base map tiles (Topo, Standard or Aerial) at the chosen detail | The existing MapLibre offline region (`OfflineMapManager`) | MapLibre's offline database |
| LiDAR / terrain / aerial overlay tiles | The same region; the offline style declares only providers whose terms allow it (table below) | MapLibre's offline database |
| Elevation for sweep planning | `core:terrain` (`TerrainRepository`), one request per area | `filesDir/terrain` (`DemCache`); never trimmed while a pack owns it |
| Place names | Built into the app (GeoNames list for CZ, SK, PL, DE, AT, HU, UA); not downloaded. The pack screen says when the area lies outside it | in the app |
| Community layers | The cached whole-list / station / route-in-box loaders of the layers you switched on (read-only, never per-item details) | the community response cache |
| Your layers, finds, tracks | already local | in the app |

Pack metadata (the list, progress per step, region id, dates) is one JSON file, `filesDir/offline_packs.json`; it is not part of a backup.

Areas: the current map view, a saved (drawn) area, or a circle around a find (1, 2 or 5 km). The screen shows the plan before anything is sent: tile counts and size per part, providers that are left out and why, and the total.

## Using it without signal

The map reads the MapLibre offline database automatically when there is no connection. The sweep planner looks up elevation for an area first under the area's own key, then in the elevation copies of all packs (`DemTerrainSource`), so any area inside a pack finds it. Community layers are served from their cache even when stale. A pack for a saved area stores its elevation under that area's key; deleting such a pack keeps that copy, it goes with the area.

## Polite downloads

- Tiles come through MapLibre, whose HTTP client allows at most 4 requests per host and sends a unique User-Agent (`FieldTickMaps`).
- While a pack runs, the proxy's upstream requests to the real tile hosts are additionally paced by `PoliteHostInterceptor`: at least 60 ms between request starts per host, at most 4 in flight, and after a 429 or 503 the following requests to that host wait for `Retry-After` (or 2 s, doubling, capped at 60 s). It does not retry by itself; MapLibre retries failed resources and double retries would multiply the load. Interactive panning is not paced.
- Elevation requests use the same pacing (300 ms, one at a time).
- Provider caps stay: OpenFreeMap 3,000 tiles / 50 MB per download, a courtesy cap of 3,000 tiles for the national services. A pack that exceeds them is refused with the reason, never split into several regions to get around a cap.
- Pause, resume and restart: the runner (`PackRunner`) stores each step's state; a paused or interrupted pack continues with unfinished steps only (MapLibre resumes its own tiles), finished steps never run again. A failing step is retried with exponential back-off (2 s, 4 s, then failed), the other steps still run.
- Nothing is downloaded in the background by itself: only a pack that was running when the app stopped continues.

## Storage, updates, expiry

The pack list shows the stored size per pack and in total. **Update** re-validates the stored tiles (conditional requests; the old copy stays usable until replaced), re-fetches elevation and the community lists. A pack becomes "update due" 90 days after it was completed and shows a reminder chip and a banner 14 days earlier; there is deliberately no notification (it would need a notification permission). **Delete** removes the map region and the pack's elevation copy.

## Provider terms

`allowsOfflineCaching` is stored per tile provider with the terms URL and the date it was read (`OfflineProviderTermsRegistry`). It is applied to the offline style, to the size estimate and therefore to every pack and every offline region; `false` means "forbidden or not confirmed". Rows are keyed by the endpoint that is actually requested, not by the data publisher: a CC BY dataset behind a third-party tile host is a separate question. Checked 2026-12-27; pages that could not be read are marked unverified and excluded until someone confirms them.

| Provider | Offline caching | Basis | Terms | Note |
|---|---|---|---|---|
| `OPENFREEMAP` | yes | EXPLICIT_LIMITS | <https://openfreemap.org/quick_start/> | Offline downloads allowed up to 3,000 tiles / 50 MB per download, at most 4 parallel requests, unique User-Agent. |
| `AWS_TERRAIN` | yes | OPEN_LICENCE | <https://registry.opendata.aws/terrain-tiles/> | Public open-data bucket; only attribution is required (github.com/tilezen/joerd attribution.md). |
| `CUZK` | yes | OPEN_LICENCE | <https://www.cuzk.gov.cz/Predpisy/Podminky-poskytovani-prostor-dat-a-sitovych-sluzeb.aspx> | CC BY 4.0; network services free if the use does not harm the provider (courtesy cap 3,000 tiles). |
| `GKU_SK` | yes | OPEN_LICENCE | <https://www.skgeodesy.sk/geoportal-en/zbgis/orthophotomosaic> | WMS AccessConstraints CC BY 4.0, no fees (courtesy cap). |
| `GKU_DMR_SK` | yes | OPEN_LICENCE | <https://www.gku.sk/gku/produkty-sluzby/zbgis/wms.html> | ZBGIS DMR 5.0 WMS page: licence "CC BY 4.0", author "GKÚ Bratislava"; no caching or bulk limit stated (courtesy cap). Not re-verified live: the service answered HTTP 503 (Retry-After 3600) during the announced 23-28 December 2026 outage. |
| `FREEMAP_SK` | **yes** | OWNER_DECISION | <https://wiki.openstreetmap.org/wiki/Freemap_Slovakia> | Fallback for the Slovak LiDAR: used live and for packs only while the national ZBGIS source is unavailable (the national source stays preferred). OSM wiki: "The tile sets are free, but please contact the team before using them in larger or high-traffic projects." No usage policy published; allowed by the project owner's decision (2026-12-27) with the courtesy cap and polite rate limits, because caching once offline puts less load on their server than repeated live use. The permission email below is still recommended. |
| `GUGIK_PL` | **no** | PROHIBITED | <https://www.geoportal.gov.pl/en/data/digital-elevation-model-dem/> | Service AccessConstraints exclude automatic image harvesting. |
| `BKG_DE` | yes | OPEN_LICENCE | <https://creativecommons.org/licenses/by/4.0/> | basemap.de, CC BY 4.0 (GeoBasis-DE / BKG); no ban on caching published (courtesy cap). |
| `BASEMAP_AT` | yes | OPEN_LICENCE | <https://basemap.at/en/#lizenz> | CC BY 4.0 / OGD Austria, 'any purpose, even commercially'; basemap.at itself publishes offline products and lists offline downloader tools. |
| `LECHNER_HU` | yes | OPEN_LICENCE | <https://creativecommons.org/licenses/by/4.0/> | DEM25 CC BY 4.0 (the 5 m model is a separate commercial product and is not used). |
| `GURS_SI` | yes | OPEN_LICENCE | <https://www.e-prostor.gov.si/dostopi/javni-dostop/> | CC BY 4.0, public services free without registration; no caching limit published on the access page (general terms not read in full). |
| `SWISSTOPO_CH` | yes | OPEN_LICENCE | <https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices> | Free geodata (OGD), commercial use allowed; 'in the event of excessive use access may be restricted' (courtesy cap). |
| `IGN_FR` | yes | OPEN_LICENCE | <https://cartes.gouv.fr/cgu> | Licence Ouverte 2.0; WMTS 'not subject to a usage limit', users must not hinder the service (courtesy cap). |
| `IGN_ES` | yes | OPEN_LICENCE | <https://datos.gob.es/es/catalogo/e00125901-spaign-mapa-lidar> | CC BY 4.0 scne.es, no fees; credit IGN-CNIG. |
| `DIGITAAL_VLAANDEREN_BE` | **no** | UNVERIFIED | <https://www.vlaanderen.be/digitaal-vlaanderen/onze-oplossingen/geografische-webdiensten/gebruiksrecht-en-privacyverklaring-geografische-webdiensten> | Web services are free for everyone but the terms defer to dataset metadata, which names no licence or caching permission. |
| `SPW_WALLONIE_BE` | **no** | UNVERIFIED | <https://geoportail.wallonie.be/files/documents/ConditionsSPW/LicServicesSPW.pdf> | Governed by the SPW view-service conditions (PDF), which could not be retrieved to confirm that storing tiles is allowed. |
| `ENVIRONMENT_AGENCY_GB` | yes | OPEN_LICENCE | <https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/> | Open Government Licence v3.0 permits copying and adapting; credit required. |
| `AHN_NL` | yes | OPEN_LICENCE | <https://www.ahn.nl/open-data> | AHN data are open (CC0 per the PDOK metadata); served by Esri Nederland for the AHN programme, no separate service terms found (courtesy cap). |
| `SOUTH_TYROL_IT` | **no** | UNVERIFIED | <https://geokatalog.buergernetz.bz.it/> | Service states no fees or constraints, but the licence of the 0.5 m DTM could not be confirmed. |
| `EOX_SENTINEL2` | yes | OPEN_LICENCE | <https://s2maps.eu/> | Sentinel-2 cloudless 2016 mosaic, CC BY 4.0 (courtesy cap). |
| `OPEN_TOPO_MAP` | **no** | PROHIBITED | <https://opentopomap.org/about> | Public tile service for interactive use; bulk downloading is only tolerated if the server is not overloaded, no offline permission. |

Excluded providers are not downloaded for packs; they still work online as before. Compared with the earlier offline-region behaviour, three providers changed from included to excluded: Digitaal Vlaanderen (Flanders), SPW Wallonie and South Tyrol. To include one again, confirm its terms and flip the flag with a new date in `OfflineProviderTerms.kt`.

## Pending permissions

**Freemap Slovakia (`dmr5-shading.tiles.freemap.sk`), contact freemap@freemap.sk.** Not sent yet. Offline use is already enabled by the owner's decision (see the table); sending this keeps the Freemap team informed and lets them set limits — if they ask for different limits or no offline use, change `FREEMAP_SK` accordingly. Slovak packs prefer the national ZBGIS source and use Freemap only when it is down.

English:

> Hello, I develop FieldTick, a free Android app for radiation surveys on foot. In Slovakia it shows your DMR 5.0 LiDAR hillshade tiles (dmr5-shading.tiles.freemap.sk) with attribution "LIDAR terrain © ÚGKK SR, 2017-2023 / Freemap Slovakia (CC BY 4.0)", only as a fallback while the national ZBGIS service is down. Would you allow users to download these tiles for small offline areas (at most 3,000 tiles per download, at most 4 parallel requests, about 15 requests per second at most, a unique User-Agent, started by the user)? If you prefer other limits or no offline use, we will follow that. Thank you for the service.

Slovak:

> Dobrý deň, vyvíjam FieldTick, bezplatnú aplikáciu pre Android na meranie radiácie v teréne. Na Slovensku zobrazuje vaše dlaždice tieňovaného reliéfu DMR 5.0 (dmr5-shading.tiles.freemap.sk) s uvedením autora „LIDAR terrain © ÚGKK SR, 2017-2023 / Freemap Slovakia (CC BY 4.0)“, a to len ako záložný zdroj, keď je národná služba ZBGIS nedostupná. Povolili by ste používateľom sťahovať tieto dlaždice pre malé oblasti offline (najviac 3 000 dlaždíc na jedno stiahnutie, najviac 4 paralelné požiadavky, najviac približne 15 požiadaviek za sekundu, jedinečný User-Agent, spustené používateľom)? Ak preferujete iné limity alebo žiadne offline použitie, budeme ich dodržiavať. Ďakujem za službu.

## Privacy

Starting a pack sends the area's bounding box (as tile requests, an elevation request and a map-area request) to the providers above, only on the user's tap and again only on **Update**. Nothing about the user or their finds is sent. See PRIVACY.md.

## Code

`feature/map/.../map/pack/`: `OfflineProviderTerms`, `PackPlanner`/`PackTiles` (plan, tile enumeration, estimate), `OfflinePack`/`PackStore`, `PackRunner`; the pacing (`PoliteHostInterceptor`, `RequestPacer`) lives in `core/net`. `app/.../ui/offlinepack/`: `OfflinePackController` (engines), `OfflinePacksScreen`.
