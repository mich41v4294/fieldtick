# Optional map layer sources

Research checked on **2026-12-24**. FieldTick uses public, keyless endpoints and keeps every upstream
URL behind the stable virtual URLs in `MapProxy`. The optional layers are off by default and are
independent of the base-map choice.

## Sources, coverage and terms

| Layer | Provider and coverage used by FieldTick | Licence / required credit | Online and offline behavior |
|---|---|---|---|
| Satellite — Czechia | **ČÚZK orthophoto**. The existing conservative request-pruning box is 48.50–51.10 N, 12.00–18.90 E; it is not a country polygon and border tiles can be empty. ArcGIS `ORTOFOTO_WM`, z7–20. | **CC BY 4.0**. Credit `Ortofoto © ČÚZK – on-line (CC BY 4.0)`. | National open-data terms permit use with attribution. FieldTick applies its existing courtesy cap of 3,000 tiles per country per download. Downloaded regions and MapLibre's cache can serve these tiles offline. |
| Satellite — Slovakia | **GKÚ Bratislava / ÚGKK SR orthophotomosaic**. The existing conservative request-pruning box is 47.70–49.65 N, 16.80–22.60 E. WMS layer 1, z7–19. | **CC BY 4.0**. Credit `Ortofotomozaika © GKÚ Bratislava, ÚGKK SR (CC BY 4.0)`. | The provider declares CC BY 4.0 and no fees for the service. FieldTick applies its existing courtesy cap of 3,000 tiles per download. Cached/downloaded tiles can be used offline; a live outage is reported rather than replaced with invented imagery. |
| Satellite — global fallback | **EOxCloudless 2016 / Sentinel-2 cloudless**, EOX IT Services GmbH. The public WMTS layer `s2cloudless_3857` is a global mosaic; FieldTick uses the Web Mercator bounds −85.0511–85.0511 N, −180–180 E and caps native tiles at z18. Higher map zooms are over-zoomed by MapLibre. | **CC BY 4.0** for the 2016 vintage. Required credit: `Sentinel-2 cloudless – https://s2maps.eu by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2016 & 2017)`. | The public endpoint has no uptime SLA and EOX asks for reasonable traffic. FieldTick uses a self-imposed 3,000-tile courtesy cap per download; this is not presented as an EOX numeric limit. CC BY 4.0 permits embedded use and caching; raw tiles are not redistributed as a standalone dataset. Newer mosaics are not silently substituted because their non-commercial/commercial terms differ. |
| Terrain | **AWS Terrain Tiles / Mapzen (Tilezen) Terrarium**. AWS describes a global bare-earth elevation dataset on S3. FieldTick uses the existing global DEM source, z0–12, and renders a hillshade below labels and user content. | Attribution and source-specific terms are listed at <https://github.com/tilezen/joerd/blob/master/docs/attribution.md>. Credit includes Mapzen Terrain Tiles, EU-DEM © Copernicus and SRTM © USGS. | Open S3 access needs no AWS account or API key. The existing offline planner includes the DEM when the layer is enabled; cached/downloaded tiles can be used offline. Source-specific attribution remains required. |
| Tourist | **OpenTopoMap**, worldwide topographic raster tiles, native zoom capped at z17. The style includes OSM roads/paths, contours and points of interest. | **CC BY-SA 3.0** for the map style; OSM data is **ODbL**, with SRTM credit. Required credit: `Map data © OpenStreetMap contributors, SRTM | Map style © OpenTopoMap (CC BY-SA 3.0)`. | The public service asks applications not to make bulk downloads. FieldTick therefore allows interactive requests and MapLibre's ambient cache, but **does not include OpenTopoMap in offline-region downloads or estimates**. The offline style omits this source and the layers sheet explains the limitation. |

No provider coverage is inferred from a successful HTTP response alone. National boxes only prune
requests; a provider can still return 404/no-data, an HTML error page, or a network failure. The layer
controller exposes loading, ready, HTTP/network error, invalid-response, no-data and outside-coverage
states. MapLibre remains responsible for cached-tile fallback; FieldTick does not draw synthetic terrain
or satellite imagery when a provider is unavailable.

## Bundled data: LiDAR country borders

The only map data shipped inside the app is `feature/map/src/main/resources/fieldtick/borders.bin`: country
polygons derived from OpenStreetMap admin_level=2 boundaries (**ODbL 1.0**, credit `© OpenStreetMap contributors`),
used to make LiDAR tiles transparent outside their provider's country. The file is a derived database offered under
the ODbL (`tools/borders/DATA_LICENCE.md`); the rest of the app is Apache-2.0. Rebuild instructions and the pinned
snapshot are in `docs/LIDAR_SOURCES.md` and `tools/borders/SOURCE.json`. No runtime request is involved.

## Endpoint and licence references

- ČÚZK orthophoto service and terms: <https://ags.cuzk.gov.cz/arcgis1/rest/services/ORTOFOTO_WM/MapServer> and <https://www.cuzk.gov.cz/Predpisy/Podminky-poskytovani-prostor-dat-a-sitovych-sluzeb.aspx>.
- GKÚ orthophoto service/terms: <https://www.skgeodesy.sk/geoportal-en/zbgis/orthophotomosaic> and <https://zbgisws.skgeodesy.sk/zbgis_ortofoto_wms/service.svc/get?request=GetCapabilities&service=WMS>.
- EOX 2016 licence and attribution: <https://eox.at/2017/03/sentinel-2-cloudless-original-tiles-available>, <https://cloudless.eox.at/documentation/faq>, and <https://s2maps.eu/#license>.
- EOX WMTS capabilities: <https://tiles.maps.eox.at/wmts/1.0.0/WMTSCapabilities.xml>.
- AWS Terrain Tiles: <https://registry.opendata.aws/terrain-tiles/> and <https://github.com/tilezen/joerd/blob/master/docs/attribution.md>.
- OpenTopoMap terms and tile URL: <https://opentopomap.org/about>; OSM tile policy background: <https://operations.osmfoundation.org/policies/tiles/>.

On the research date, sample EOX, AWS and OpenTopoMap tile requests returned HTTP 200 with the expected
image content types. These are endpoint checks, not a guarantee of availability or coverage at every
location. Live device/network verification remains part of final integration.

Re-verified on **2026-12-25** after a report that Slovak orthophotos fell back to the global source:
the ČÚZK tile and the EOX global tile both returned HTTP 200 (`image/jpeg`), while every service on
`zbgisws.skgeodesy.sk` (the ortho and DMR WMS) returned **HTTP 503** with the provider's own planned
maintenance page ("prebieha plánovaná údržba", `retry-after: 3600`) — the announced **23–28 December
2026** outage also documented in `docs/LIDAR_SOURCES.md`. The geoportal itself (www.skgeodesy.sk,
reachable) still lists `https://zbgisws.skgeodesy.sk/zbgis_ortofoto_wms/service.svc/get` as the
orthophoto WMS, so the endpoint FieldTick uses is current and no endpoint change is warranted; Slovak
tiles resume from GKÚ when the maintenance window ends. The ZBGIS WMTS variant is on the same host
(and in S-JTSK), so there is no alternate live endpoint for the same imagery. Regression tests pin the
Slovak source selection, the WMS request contract and the style bounds/zoom window
(`MapProxyTest`, `StyleComposerTest`).

## Geology overlay and tap-to-identify

Research checked on **2026-12-29**. The overlay is a separate switch under Layers › Advanced › Geology & radiation (off by default); it is
not a `MapLayerProvider` kind: `GeologyMapPlugin` installs one raster layer, below the terrain hillshade and LiDAR layers when
the style has them, and a tap on the map asks for the unit under the finger. Code: `feature/map/.../geology/`.

| Source | Status | Licence / terms found | Use in FieldTick |
|---|---|---|---|
| **Macrostrat** global bedrock geology | **Shipped** | Tiles and API are **CC BY 4.0** (<https://tiles.macrostrat.org/>, API answers carry `"license":"CC-BY 4.0"`). The tiles page requires citing Macrostrat **and** the original data providers (`source_id` references); no rate limit or caching rule is published. | Tiles: `https://tiles.macrostrat.org/carto/{z}/{x}/{y}.png`, TileJSON zoom 0–22; FieldTick requests z0–14 and over-zooms (self-imposed limit, the data are compiled from regional maps). The single-scale tilesets (`tiny`…`large`) are currently disabled upstream, so only the blended `carto` set is used. Identify: `https://macrostrat.org/api/v2/mobile/map_query?lat=&lng=&z=` (name, lithology, interval names and ages in Ma, description, reference title/authors/year and link). The card shows the reference as the credit and links to its URL (http/https only). |
| **ČGS** geological map 1:50 000 (`mapy.geology.cz/arcgis/services/Geologie/G50_rastr`) | **Not shipped (unverified)** | Datasets are CC BY 4.0, but <https://cgs.gov.cz/en/copyright> says use or reproduction of website material needs written permission and does not address web services or caching; the metadata record says "no conditions apply" yet also "Copyright (All Rights Reserved)" and "Charges applied: yes, agreement needed". | Kept in `GeologySource.CGS_CZ` with `shipped = false`; no code path requests it. Needs a written answer from ČGS (secretar@geology.cz) before enabling. |
| **ŠGÚDŠ** geological map of Slovakia 1:50 000 (`ags.geology.sk/arcgis`, app.geology.sk/gm50) | **Not shipped (unverified)** | No explicit licence for the GM50 service was found (a citation format is published on <https://www.geology.sk/service-sharing/?lang=en>, which could not be fetched automatically); the related hydrogeochemical service is free to the public with a copyright notice. | Kept in `GeologySource.SGUDS_SK` with `shipped = false`. Ask the institute before enabling. `ArcGisIdentifyParser` (REST `identify` JSON) is ready for both national services. |

Offline: geology tiles are **not** part of offline regions or packs (no stated offline permission and no usage policy, so the
conservative choice); MapLibre's ambient cache keeps viewed tiles. Identify answers are cached per place (coordinates rounded to
about 10 m, four zoom buckets, 30 days fresh, at most 300 files in `cacheDir/geology`); a stale cached answer is shown when the
service cannot be reached, and a tap with no connection and no cached answer says so. Nothing is ever prefetched.

Radiation hint: a keyword match on unit name, lithology and description (granite, pegmatite, black/alum shale, phosphorite,
uranium/thorium minerals, plus Czech/Slovak terms) adds the neutral line "Rock of this kind often has elevated natural
radioactivity. Only a measurement tells." It never states a level.

## Czech WMS overlays (protected areas, cadastre, contour lines)

All three are data-driven entries of `WmsOverlaySource` (`feature/map/.../wms/WmsOverlays.kt`), grouped by `WmsOverlayGroup` (one
switch per group under Layers › Advanced › Nature & land, all off by default), installed by `WmsOverlayMapPlugin` and fetched through the single
proxy route `wms/<id>/{z}/{x}/{y}.png` (zoom window per source, Czech box only, unknown ids refused). Like geology they are not
`MapLayerProvider` kinds and never part of offline regions or packs.

### Protected areas overlay

Research checked on **2027-01-01**. Protected areas sit below relief and FieldTick's own content (`WmsPlacement.BELOW_RELIEF`).

| Source | Service | Licence / credit |
|---|---|---|
| Specially protected areas (national parks, CHKO, small-scale areas) | AOPK ČR WMS `https://gis.nature.cz/arcgis/services/UzemniOchrana/ChranUzemi/MapServer/WMSServer`, layers 1 (large-scale) and 7 (small-scale polygons) | Capabilities: Fees "no fees", AccessConstraints "Licence Creative Commons CC BY 4.0". Credit `© AOPK ČR (CC BY 4.0)`. |
| Natura 2000 (EVL, bird areas) | AOPK ČR WMS `https://gis.nature.cz/arcgis/services/UzemniOchrana/Natura2000/MapServer/WMSServer`, layers 1 (EVL) and 2 (PO) | The capabilities state no constraints; AOPK's open-data service states all its data are CC BY 4.0 (<https://data.nature.cz/>). Same credit. |

The capabilities list EPSG:4326/5514 only, but both services answer EPSG:3857 GetMap (transparent PNG), so tiles use the same
Web Mercator bbox as the other WMS sources. Tiles are requested from z7 (over-zoomed past z17) and only inside the Czech box; they are not
part of offline regions or packs. There is no tap-to-identify (the bespoke geology card is the only such pattern).

### ČÚZK cadastral parcels and ZABAGED contour lines

Research checked on **2027-01-02**. Both draw **above** the base map, the historic imagery and the relief rasters and below FieldTick's
own content (`WmsPlacement.ABOVE_BASE`), so thin lines stay readable over orthophotos.

| Source | Service | Notes |
|---|---|---|
| Cadastral map (parcel boundaries and numbers) | ČÚZK WMS 1.3.0 `https://services.cuzk.cz/wms/local-km-wms.asp`, layers `hranice_parcel,parcelni_cisla` | Capabilities: Fees "none", AccessConstraints "none", max 4096 px, CRS includes EPSG:3857. Empty below about 1:5000, so requested from z16. |
| ZABAGED contour lines | ČÚZK ArcGIS WMS `https://ags.cuzk.gov.cz/arcgis/services/ZABAGED_VRSTEVNICE/MapServer/WMSServer`, layer `0` ("Vrstevnice"), style `default` | CRS includes EPSG:3857. Requested from z14 (the layer is limited to 1:9449, so z14 and z15 tiles are requested as 1024 px and 512 px images). |

Licence (both): ČÚZK open data since 1. 7. 2023, "Zásady užívání dat a služeb ZÚ" §1.2 and §7.3
(<https://geoportal.cuzk.gov.cz/Dokumenty/Podminky.pdf>); network services are free of charge, avoid unreasonable load. Credit `© ČÚZK`.
## BfS ODL dose-rate probes (community layer)

Researched **2027-01-02**. A community source like Žhavá místa and Safecast (`feature/bfs`, registered in `CommunitySources`), off by
default, read-only, points only (no history, routes or search).

| Item | Value |
|---|---|
| Endpoint | WFS 2.0 `https://www.imis.bfs.de/ogc/opendata/ows?service=WFS&version=2.0.0&request=GetFeature&typeNames=opendata:odlinfo_odl_1h_latest&outputFormat=application/json&srsName=EPSG:4326&bbox=S,W,N,E,urn:ogc:def:crs:EPSG::4326` (about 1,700 probes, one GeoJSON feature each) |
| bbox | **Latitude first** (`south,west,north,east`) with the `urn:ogc:def:crs:EPSG::4326` suffix; checked live (a box around Waldsassen returned the three probes inside it). GeoJSON coordinates in the answer are `[lon, lat]`. |
| Properties used | `id` ("DEZ3181"; the digits are the record id), `name`, `plz`, `site_status` (1 = in operation), `height_above_sea`, `start_measure`/`end_measure` (UTC), `value`, `value_cosmic`, `value_terrestrial`, `unit` (µSv/h), `validated` (1 validated, 2 not yet), `duration` |
| Use in FieldTick | Only while the layer is on and the map has settled, zoom 7 and closer, one request per quantised grid box (web-mercator tiles at z5-8, `RequestGate` 1 in flight, 2 s apart, back-off on errors), cached one hour because the values are hourly, never polled in the background. A tap is answered from the loaded feature, no request. |
| Display | Marker colour from the app's own dose palette; probes with `site_status` other than 1 grey; `validated` = 2 flagged "Not yet validated". Footer notes that the BfS changed the dose-rate calculation on 2025-07-01 (slightly higher values). |

**Licence (confirmed at policy level, 2027-01-02).** The BfS geoportal terms of use (<https://www.imis.bfs.de/geoportal/resources/sitepolicy.html>)
state that the BfS publishes its geodata under the "Datenlizenz Deutschland - Namensnennung - Version 2.0" and name the
"Verordnung zur Festlegung der Nutzungsbestimmungen für die Bereitstellung von Geodaten des Bundes" (GeoNutzV): "Sämtliche im
Geoportal verfügbaren Daten des BfS werden dementsprechend unter freien Datenlizenzen veröffentlicht." The ODL data-interface page
(<https://odlinfo.bfs.de/ODL/DE/service/datenschnittstelle/datenschnittstelle_node.html>) points to those terms, states no rate limit,
and announces the calculation change ("Zum 01.07.2025 haben wir die Methode zur Berechnung der ODL-Werte geändert"). The per-dataset
metadata record of `odlinfo_odl_1h_latest` was not opened, and the WFS GetCapabilities carries `AccessConstraints: NONE`, `Fees: NONE` and
no licence text, so the confirmation rests on the site-wide policy; check the dataset's own metadata before a release. Credit shown
in the map attribution bar and the detail sheet: "© Bundesamt für Strahlenschutz (BfS), Datenlizenz Deutschland – Namensnennung – Version 2.0",
linked to <https://odlinfo.bfs.de>. Licence text: <https://www.govdata.de/dl-de/by-2-0>. No BfS logo is used.

## Offline style behavior

`MapProxy.styleUrl` accepts a `MapLayerSelection`. Offline region definitions add `offline=1`; style
composition then omits providers whose `offlineAllowed` flag is false. The planner uses the same
selection, removes sources shared by a base style and an overlay from duplicate estimates, and excludes
online-only providers. Ambient caching is still allowed for OpenTopoMap, so a previously viewed tile can
be shown offline without claiming that the whole region was downloaded.

## Universal user-defined geographic content

Mining shafts and adits are only one example of user-defined geographic content. The layer architecture
and the import flow must remain **universal**, not mining-specific:

- use a generic model for arbitrary **points, areas, routes and tracks**, with user-supplied names,
  properties and geometry rather than a mining-only record type;
- use generic map symbols and labels; do not hardcode mining terminology, mining icons, a Czech/Slovak
  location, or a single import shape;
- preserve full **OSMAND GPX** support, including waypoints, routes, tracks and their extensions, and
  allow the same generic model to consume other user datasets such as GeoJSON;
- keep base-map providers, optional raster layers and user-content overlays separate so any dataset can
  be displayed on any supported base map.

`UserMapContent` and `UserMapContentParser` implement that contract with generic point, area, route and
track features, secure GPX parsing, GeoJSON parsing, and a generic GeoJSON output for the existing
map-overlay plugin contract. The provider registry above contains no user-content or mining-specific
records. Final integration should connect the generic import model and UI to this parser/output path
rather than creating a second mining-only map implementation.

## Historic imagery (timeline layer)

Researched 2027-01-01. The layer is a switch under Layers › Advanced › Background › Historic (off by default) with a timeline of
years; the catalogue is `HistoricSources` (feature/map), tiles go through the map proxy route `historic/<id>/{z}/{x}/{y}`, which
allows only catalogue epochs. Web Mercator services are forwarded; national-CRS WMTS (EPSG:5514) are warped on the device (below).

**Shipped**

| Source | Years | Licence |
|---|---|---|
| ČÚZK archival orthophoto, WMS `geoportal.cuzk.gov.cz/geoserver/wms_ortofoto_archiv/wms`, one layer per year | 1998-2023, each year only over part of Czechia (footprints baked in from GetCapabilities, read 2027-01-02; 1998-2001 black and white). Asked with `TRANSPARENT=TRUE` (PNG): no data is alpha 0 (without it, plain white). The scans have black collars (luminance 0, fringe up to about 11) that touch the no-data area; the proxy makes near-black pixels (<= 12) 8-connected to transparent ones transparent (`TileMasker.keyCollar`). From a distance (map zoom below 11.5: `HistoricPeriods.SWITCH_ZOOM` 12 with the usual 0.5 tolerance; about 13 km of map at zoom 12, the size of a year's patches) the timeline lists periods instead of single years (1998-2002, 2003-2005, 2006-2008, 2009-2011, then pairs; each period together covers Czechia, checked against the footprints) and draws them as one map: colour periods as one server GetMap with comma-separated `LAYERS` (the chosen year last = on top), the grey 1998-2002 years fetched separately through the paced client, each year's collars removed and the years merged on the device (the server draws every year's collars over the other years). The stored choice stays one year. Known limitation: a tile whose edge cuts through a collar band keeps a sliver of it, and in the grey composite that sliver can cover a lower-priority year. The timeline hides years with no imagery in the view: a 32 × 32 px GetMap of the view snapped to a coarse tile grid per year (`HistoricCoverage`, debounced 1 s, at most 3 in flight, cached in memory; errors leave the year listed) | Open data since 2023-07-01 ("Zásady užívání dat a služeb ZÚ", §1.2 and §7.3: network services free, overload may be blocked); attribution "© ČÚZK" |
| ČÚZK Ortofoto ČR, WMTS GoogleMapsCompatible `ags.cuzk.gov.cz/arcgis1/rest/services/ORTOFOTO_WM` | current ("Today") | same |
| CENIA II. vojenské mapování (Second/Franciscan survey), WMTS `gis.cenia.cz/mapcache/II_vojenske_mapovani/wmts`, layer `II_vojenske_mapovani`, EPSG:5514 | 1836-1852, Czech lands, zoom 12-16 | Metadata: access "bez omezení veřejného přístupu", use "žádné podmínky neplatí". Courtesy credit "II. vojenské mapování © CENIA (podklad © VGHMÚř)" |
| CENIA III. vojenské mapování (Third survey, 1:75 000), WMTS `gis.cenia.cz/mapcache/III_vojenske_mapovani/wmts`, layer `III_vojenske_mapovani`, EPSG:5514 | 1876-1880, Czech lands, zoom 12-15 | same; credit "III. vojenské mapování © CENIA (podklad © VGHMÚř)" |
| CENIA Historická ortofotomapa, WMTS `gis.cenia.cz/mapcache/ortofotomapa_historicka/wmts`, layer `orto`, EPSG:5514 | mostly 1952-1954 (fill-ins 1937-1970 and 1996), Czech lands, timeline label "1950s", zoom 12-17 | CC BY 4.0. Mandatory credit, verbatim: "Historická ortofotomapa ©CENIA 2010 a ©GEODIS BRNO, spol. s r.o. 2010; Podkladové letecké snímky poskytl VGHMÚř Dobruška, ©MO ČR 2009." |

The three CENIA services publish only the S-JTSK matrix set `jtsk:epsg:5514` (512 px tiles, levels 0-12, corner -925000/-920000; the
same grid in all three GetCapabilities, `WmtsTileMatrixSet.CENIA_5514`), so they are warped to Web Mercator on the device
(`:core:geo` `SJtsk`, `feature/map/.../reproject/`). They are `HistoricTileSource.ReprojectedWmts` epochs of the same catalogue; the
`historic/<id>/r1/{z}/{x}/{y}.png` proxy route hands them to `ReprojectedTileService` (`r1` is the output version: bump it when the
warp changes, it is part of the MapLibre cache key). The coarse source levels are decimated and show speckle, so they start at
zoom 12 (the timeline offers them only when zoomed in, with a hint below that). Not part of offline packs.

**Not shipped**

- UJEP Laboratoř geoinformatiky old maps (I.-III. military survey, stable cadastre): no public endpoint, permission needed.
- ZBGIS Slovakia historical orthophoto: servers answered 503, unverified; retry later.
- Mapire/Arcanum: paid.
