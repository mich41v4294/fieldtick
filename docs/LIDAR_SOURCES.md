# Terrain and LIDAR map sources

Research checked on **2026-12-25**. FieldTick's optional overlay combines national airborne-laser-scanning
products with national terrain/DEM hillshades. It does not use the generic AWS terrain hillshade already
used by the Topo base map. No API key or account is needed for these services. Uncached tiles require
network access; MapLibre's cache and downloaded offline regions can serve them later where the provider
permits offline use.

The coverage values below are request-pruning bounding boxes, not claims that every border pixel contains
data. Hungary's source is explicitly a **25 m DEM derivative**, not a LIDAR product; its lower detail is
part of the overlay's behaviour and is documented here rather than hidden.

## Sources and terms

| Country / area | Product and publisher | Verified coverage | Product / service format | Licence and credit | Update information |
|---|---|---|---|---|---|
| Czechia | **DMR 5G**, Český úřad zeměměřický a katastrální (ČÚZK) | ČÚZK WMS capabilities give **48.231993–51.355160 N, 11.935918–18.957139 E**. | TIN/height model from airborne laser scanning (2009–2013). WMS 1.3.0 publishes `dmr5g:GrayscaleHillshade`; PNG is supported. FieldTick requests it as 256 px XYZ tiles. | **CC BY 4.0**. Credit: `LIDAR terrain © ČÚZK (CC BY 4.0)`. | The national open-data catalogue marks the dataset **continuously updated**. No fixed WMS refresh interval is asserted. |
| Slovakia | **DMR 5.0**, Úrad geodézie, kartografie a katastra SR / GKÚ, served by Freemap Slovakia | The Slovak open-data catalogue states **whole Slovak Republic** coverage. Archived WMS capabilities give **47.619588–49.718375 N, 16.618586–22.630248 E**. | First-cycle 1 m raster terrain model. Original WMS layer **0** is shaded relief; during the outage FieldTick uses Freemap's grey DMR 5.0 XYZ hillshade, `https://dmr5-shading.tiles.freemap.sk/{z}/{x}/{y}.jpg`, through zoom 18. | **CC BY 4.0**. Credit: `LIDAR terrain © ÚGKK SR, 2017-2023 / Freemap Slovakia (CC BY 4.0)`. | Catalogue updates are **irregular**. First scanning cycle ran in 2017–2022; nationwide product released May 2023. |
| Poland | **NMT shaded relief**, Główny Urząd Geodezji i Kartografii (GUGiK) / Geoportal | The `Raster` layer capabilities give **48.880529–54.950005 N, 13.753705–24.774761 E**. | WMS 1.3.0 layer **`Raster`**, 1 m grid shaded relief. The service advertises **CRS:84**, not EPSG:3857; FieldTick uses longitude/latitude bbox order and PNG. | Service `AccessConstraints` exclude automatic image harvesting; no CC licence is claimed here. Credit: `LIDAR terrain © GUGiK / Geoportal.gov.pl`. **Offline-region harvesting is disabled.** | No fixed service refresh interval is asserted. |
| Germany | **basemap.de Web Raster Hillshade**, GeoBasis-DE / Bundesamt für Kartographie und Geodäsie (BKG) | Capabilities give **45.2375427360256–56.84787345153813 N, 0.10594674240568917–20.448891294525627 E**. The rectangle includes border spillover, not a populated-coverage claim. | Nationwide DGM5-based hillshade, WMS 1.3.0 layer **`de_basemapde_web_raster_hillshade`**; EPSG:3857 and PNG are advertised. The NRW-only `wms_nw_dgm-schummerung` service was verified as an alternative but is not used. | **CC BY 4.0**. Provider credit pattern: `© GeoBasis-DE / BKG (year of last data reference) CC BY 4.0`; FieldTick credits `LIDAR terrain © GeoBasis-DE / BKG, 2021 (CC BY 4.0)`. | The product page reports the 2021 data reference; no fixed WMS refresh interval is asserted. |
| Austria | **Geoland Basemap Gelände**, basemap.at / Austrian provincial geodata partners | WMTS `bmapgelaende` WGS84BoundingBox gives **46.358770–49.037872 N, 8.782379–17.5 E**. | WMTS JPEG hillshade, `bmapgelaende`, style `grau`, Google3857 tile matrix through **17**. The resource template is `.../{z}/{TileRow}/{TileCol}.jpeg`; FieldTick therefore uses `{z}/{y}/{x}` order. | **Open Government Data License Austria / CC BY 4.0**. Required credit: `Data source: basemap.at (CC BY 4.0)`. | The basemap.at product page labels shading updates **annual**; no service-level refresh interval is asserted. |
| Hungary | **DEM25**, Lechner Knowledge Center | WMS capabilities give **45.67055052968132–48.60925345186255 N, 16.012113988914162–22.94866944371534 E**. The metadata's slightly tighter extent is not used for pruning. | National **25 m digital elevation model**, WMS layer **`EL.DEM25`**, EPSG:3857 and PNG. FieldTick caps this source at zoom 14 rather than inventing detail at higher zooms. Metadata lineage says it is derived from Lechner's national DTM; the original 5 m DEM is a separate **commercial** product. | **CC BY 4.0**. Credit: `Terrain © Lechner Knowledge Center (CC BY 4.0)`. | Dataset publication **2026-09-04**; metadata stamp **2026-12-14**; status `onGoing`. No refresh interval is published. |

Slovak **DMR 6.0** is not used for this layer: the catalogue describes it as covering selected locations
from the second scanning cycle, so it does not provide the same nationwide coverage as DMR 5.0. Raw LAZ
point clouds are also available from the Slovak provider, but FieldTick displays the provider's derived
raster hillshade rather than redistributing or parsing a point cloud.

Hungary's DEM is intentionally labelled **Terrain** in its attribution, not LIDAR. It is useful for
orientation but has visibly less detail than the higher-resolution laser-scanning layers. No vertical-datum
conversion or engineering-grade elevation claim is made.

## Endpoints and verification

- ČÚZK capabilities: <https://ags.cuzk.gov.cz/arcgis2/services/dmr5g/ImageServer/WMSServer?request=GetCapabilities&service=WMS>
- ČÚZK image-service metadata: <https://ags.cuzk.gov.cz/arcgis2/rest/services/dmr5g/ImageServer?f=pjson>
- ČÚZK open-data terms: <https://cuzk.gov.cz/Uvod/Produkty-a-sluzby/Otevrena-data/Otevrena-data-zakladni-informace.aspx>
- ČÚZK DMR 5G catalogue record: <https://data.gov.cz/datov%C3%A1-sada?iri=https%3A%2F%2Fdata.gov.cz%2Fzdroj%2Fdatov%C3%A9-sady%2F00025712%2Fa460213d6abb2ac5d5aabbccb3d7ba96>
- Slovak WMS catalogue/terms: <https://www.gku.sk/gku/produkty-sluzby/zbgis/wms.html>
- Archived Slovak WMS capabilities (2026-02-10): <https://web.archive.org/web/20260210104847id_/https://zbgisws.skgeodesy.sk/zbgis_dmr_wms/service.svc/get?request=GetCapabilities&service=WMS>
- Slovak DMR 5.0 open-data record: <https://data.slovensko.sk/datasety/cdfebbf0-d324-43fb-abc2-e04505b293f0>
- Slovak national geoportal record: <https://geoportal.gov.sk/gallery/datasets/detail/c310bf1e-68a0-43b9-9955-c7dad13a93aa>
- Freemap/ÚGKK SR DMR 5.0 layer and required attribution: <https://wiki.openstreetmap.org/wiki/WikiProject_Slovakia/Sources#ÚGKK_SR_DMR_5.0>
- Freemap grey hillshade endpoint: <https://dmr5-shading.tiles.freemap.sk/{z}/{x}/{y}.jpg>
- Slovak provider background: <https://www.skgeodesy.sk/sk/geodezia-kartografia/zb-gis-reg/letecke-laserove-skenovanie-dmr>
- Polish capabilities: <https://mapy.geoportal.gov.pl/wss/service/PZGIK/NMT/GRID1/WMS/ShadedRelief?SERVICE=WMS&REQUEST=GetCapabilities>
- Polish DEM information and terms: <https://www.geoportal.gov.pl/en/data/digital-elevation-model-dem/>
- BKG basemap.de hillshade capabilities: <https://sgx.geodatenzentrum.de/wms_basemapde_schummerung?SERVICE=WMS&REQUEST=GetCapabilities>
- BKG licence: <https://creativecommons.org/licenses/by/4.0/>
- NRW alternative DGM hillshade capabilities (not used): <https://www.wms.nrw.de/geobasis/wms_nw_dgm-schummerung?SERVICE=WMS&REQUEST=GetCapabilities>
- Austrian WMTS capabilities: <https://mapsneu.wien.gv.at/basemapneu/1.0.0/WMTSCapabilities.xml>
- basemap.at terms and required credit: <https://basemap.at/en/#lizenz>
- Hungarian capabilities: <https://inspire.lechnerkozpont.hu/geoservices/ddm25/service?SERVICE=WMS&REQUEST=GetCapabilities>
- Hungarian ISO metadata: <https://inspire.lechnerkozpont.hu/geonetwork/srv/eng/csw?service=CSW&request=GetRecordById&version=2.0.2&outputSchema=http%3A%2F%2Fwww.isotc211.org%2F2005%2Fgmd&elementSetName=full&id=ddm25md-8def1182-149f-49fd-b0b0-3ce27cc2601e>
- Hungarian licence: <https://creativecommons.org/licenses/by/4.0/>

On the research date, real requests returned images as follows:

- Czech `dmr5g:GrayscaleHillshade` in EPSG:3857: **HTTP 200, image/png, 256 × 256**.
- Polish `Raster` at z14/x9148/y5394 using CRS:84: **HTTP 200, image/png**.
- BKG `de_basemapde_web_raster_hillshade` at z10/x544/y355 (Munich): **HTTP 200, image/png**.
- Hungarian `EL.DEM25` at z14/x9058/y5729: **HTTP 200, image/png**.
- Austrian `bmapgelaende` at z10/TileRow355/TileCol558: **HTTP 200, image/jpeg**. The equivalent
  x/y-ordered URL returned 404, confirming the provider's row/column convention.
- The Freemap XYZ source was checked with a real tile containing eastern Slovakia at **z10/x572/y352**:
  **HTTP 200, image/jpeg**. The TMS-flipped y coordinate (**671**) returned **HTTP 404**.

The Slovak WMS `GetCapabilities` and a Slovak `GetMap` request both returned **HTTP 503** during the
provider's announced **23–28 December 2026** outage. The original WMS is therefore not used as the live
Slovak data path in this build. A post-outage check remains useful for future provider validation.

## FieldTick behaviour

- The **Map → Layers → Terrain & LIDAR** switch is off by default. Enabling it loads a style variant
  containing the supported national raster sources; disabling it restores the previous base style.
- `MapProxy` converts each virtual tile URL to the appropriate upstream request: WMS `GetMap` for ČÚZK,
  Poland, Germany and Hungary, and direct XYZ requests for Slovakia and Austria. It checks zoom and
  bounding-box coverage locally and reports provider responses to the layer state holder.
- The layers sheet shows loading, ready, error, no-data, and outside-coverage states. The attribution
  dialog credits the enabled sources with localized labels and licence links.
- Offline-region estimates and downloads include sources only when the switch is enabled and the
  provider permits offline use. Poland is excluded from offline harvesting because its service terms
  exclude automatic image collection. Existing base-map sources and controls are unchanged.
- MapLibre remains responsible for cached-tile fallback; a provider outage never causes synthetic terrain
  to be drawn. Coverage boxes are request-pruning bounds, and border tiles can be empty.

See `docs/i18n/GLOSSARY.md` for the localized terminology used by the strings.
