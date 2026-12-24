# LIDAR map sources (CZ and SK)

Research checked on **2026-12-24**. FieldTick uses the national airborne-laser-scanning products below,
not the generic AWS terrain hillshade already used by the Topo base map. No API key or account is needed
for either WMS endpoint. Uncached tiles require network access; MapLibre's cache and downloaded offline
regions can serve them later.

## Sources and terms

| Country | Product and publisher | Verified coverage | Product / service format | Licence and credit | Update information |
|---|---|---|---|---|---|
| Czechia | **DMR 5G**, Český úřad zeměměřický a katastrální (ČÚZK) | ČÚZK WMS capabilities give **48.231993–51.355160 N, 11.935918–18.957139 E**. This is a bounding box, not a claim that every border pixel is populated. | The source is a TIN/height model from airborne laser scanning (2009–2013). WMS 1.3.0 publishes raster products including `dmr5g:GrayscaleHillshade`; PNG is supported. FieldTick requests that hillshade layer as 256 px XYZ tiles. | **CC BY 4.0**. Credit: `LIDAR terrain © ČÚZK (CC BY 4.0)`. | The national open-data catalogue marks the dataset **continuously updated**. The checked WMS capabilities did not publish a fixed refresh interval, so none is asserted here. |
| Slovakia | **DMR 5.0**, Úrad geodézie, kartografie a katastra SR / Geodetický a kartografický ústav Bratislava (GKÚ) | The Slovak open-data catalogue states **whole Slovak Republic** coverage. An archived WMS capabilities document (2026-02-10) gives **47.619588–49.718375 N, 16.618586–22.630248 E**, used for conservative request pruning. | The first laser-scanning cycle produced a 1 m raster terrain model (TIFF+TFW, also ESRI GRID/ASC downloads). The WMS service exposes raster hillshade; layer **0** is the shaded relief and layer 1 is the DMR raster. FieldTick requests layer 0 as PNG tiles. | **CC BY 4.0**. Credit: `LIDAR terrain © GKÚ Bratislava, ÚGKK SR (CC BY 4.0)`. | The national catalogue says **irregular** updates. The first scanning cycle ran in 2017–2022 and the nationwide product was released in May 2023. No fixed WMS refresh interval is asserted. |

Slovak **DMR 6.0** is not used for this layer: the catalogue describes it as covering selected locations
from the second scanning cycle, so it does not provide the same nationwide coverage as DMR 5.0. Raw LAZ
point clouds are also available from the Slovak provider, but FieldTick displays the provider's derived
raster hillshade rather than redistributing or parsing a point cloud.

## Endpoints and verification

- ČÚZK capabilities: <https://ags.cuzk.gov.cz/arcgis2/services/dmr5g/ImageServer/WMSServer?request=GetCapabilities&service=WMS>
- ČÚZK image-service metadata: <https://ags.cuzk.gov.cz/arcgis2/rest/services/dmr5g/ImageServer?f=pjson>
- ČÚZK open-data terms: <https://cuzk.gov.cz/Uvod/Produkty-a-sluzby/Otevrena-data/Otevrena-data-zakladni-informace.aspx>
- ČÚZK DMR 5G catalogue record: <https://data.gov.cz/datov%C3%A1-sada?iri=https%3A%2F%2Fdata.gov.cz%2Fzdroj%2Fdatov%C3%A9-sady%2F00025712%2Fa460213d6abb2ac5d5aabbccb3d7ba96>
- Slovak WMS catalogue/terms: <https://www.gku.sk/gku/produkty-sluzby/zbgis/wms.html>
- Archived Slovak WMS capabilities (2026-02-10): <https://web.archive.org/web/20260210104847id_/https://zbgisws.skgeodesy.sk/zbgis_dmr_wms/service.svc/get?request=GetCapabilities&service=WMS>
- Slovak DMR 5.0 open-data record: <https://data.slovensko.sk/datasety/cdfebbf0-d324-43fb-abc2-e04505b293f0>
- Slovak national geoportal record: <https://geoportal.gov.sk/gallery/datasets/detail/c310bf1e-68a0-43b9-9955-c7dad13a93aa>
- Slovak provider background: <https://www.skgeodesy.sk/sk/geodezia-kartografia/zb-gis-reg/letecke-laserove-skenovanie-dmr>

On the research date, a Czech `GetMap` request for `dmr5g:GrayscaleHillshade` in EPSG:3857 returned
**HTTP 200, image/png, 256 × 256**. The Slovak WMS `GetCapabilities` and a Slovak `GetMap` request both
returned **HTTP 503** at that time; the provider's site also announced an outage for 23–28 December 2026.
This is a live-service condition, not a reason to invent a fallback dataset. FieldTick retains the real
Slovak provider and reports loading, HTTP/network error, no-data, and outside-coverage states.

The archived Slovak capabilities document explicitly lists `EPSG:3857`, layer `0` titled
`DMR 5.0 - Tieňovaný reliéf`, and PNG output, so the requests use a verified layer and CRS rather than a
guessed one. The current capabilities document could not be downloaded during the outage. A
hardware/network check after the outage remains necessary to confirm the live Slovak response.

## FieldTick behaviour

- The **Map → Layers → LIDAR terrain (CZ + SK)** switch is off by default. Enabling it loads a style
  variant containing both national raster sources; disabling it restores the previous base style.
- `MapProxy` converts each virtual tile URL to the appropriate WMS `GetMap` request, checks zoom and
  bounding-box coverage locally, and reports provider responses to the layer state holder.
- The layers sheet shows loading, ready, error, no-data, and outside-coverage states. The attribution
  dialog credits only the enabled LIDAR providers, with localized labels and licence links.
- Offline-region estimates and downloads include the LIDAR sources only when the switch is enabled.
  Existing base-map sources and controls are unchanged. MapLibre remains responsible for cached-tile
  fallback; a provider outage never causes synthetic terrain to be drawn.
- Coverage boxes are request-pruning bounds. Border tiles can be empty and are treated as unavailable
  rather than filled with invented data.

See `docs/i18n/GLOSSARY.md` for the localized terminology used by the new strings.
