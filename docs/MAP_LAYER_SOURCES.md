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
