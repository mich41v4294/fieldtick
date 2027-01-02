# Terrain and LIDAR map sources

Research checked on **2026-12-25** (original sources) and **2026-12-26** (Western European additions). FieldTick's optional overlay combines national airborne-laser-scanning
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
| Slovakia | **DMR 5.0**, Úrad geodézie, kartografie a katastra SR / GKÚ Bratislava (ZBGIS), **primary**; Freemap Slovakia's copy of the same product, **fallback** | The Slovak open-data catalogue states **whole Slovak Republic** coverage. Archived WMS capabilities give **47.619588–49.718375 N, 16.618586–22.630248 E**. | First-cycle 1 m raster terrain model. Primary: GKÚ WMS `https://zbgisws.skgeodesy.sk/zbgis_dmr_wms/service.svc/get`, layer **0** (shaded relief; layer 1 is the elevation raster), EPSG:3857 PNG requested as 256 px XYZ tiles. **Not verified live** (HTTP 503 during the announced 23–28 Dec 2026 outage); layer name from archived capabilities, CRS list not re-read. Fallback: Freemap's grey DMR 5.0 XYZ hillshade, `https://dmr5-shading.tiles.freemap.sk/{z}/{x}/{y}.jpg`, through zoom 18. | **CC BY 4.0** (WMS page: Licencia "CC BY 4.0", Autor "GKÚ Bratislava"). Primary credit: `LIDAR terrain © GKÚ Bratislava, ÚGKK SR (CC BY 4.0)`. Fallback credit, shown only while it is in use: `LIDAR terrain © ÚGKK SR, 2017-2023 / Freemap Slovakia (CC BY 4.0), national portal unavailable`. Freemap's own terms for bulk/offline use are unpublished, so packs never use it. | Catalogue updates are **irregular**. First scanning cycle ran in 2017–2022; nationwide product released May 2023. |
| Poland | **NMT shaded relief**, Główny Urząd Geodezji i Kartografii (GUGiK) / Geoportal | The `Raster` layer capabilities give **48.880529–54.950005 N, 13.753705–24.774761 E**. | WMS 1.3.0 layer **`Raster`**, 1 m grid shaded relief. The service advertises **CRS:84**, not EPSG:3857; FieldTick uses longitude/latitude bbox order and PNG. | Service `AccessConstraints` exclude automatic image harvesting; no CC licence is claimed here. Credit: `LIDAR terrain © GUGiK / Geoportal.gov.pl`. **Offline-region harvesting is disabled.** | No fixed service refresh interval is asserted. |
| Germany | **basemap.de Web Raster Hillshade**, GeoBasis-DE / Bundesamt für Kartographie und Geodäsie (BKG) | Capabilities give **45.2375427360256–56.84787345153813 N, 0.10594674240568917–20.448891294525627 E**. The rectangle includes border spillover, not a populated-coverage claim. | Nationwide DGM5-based hillshade, WMS 1.3.0 layer **`de_basemapde_web_raster_hillshade`**; EPSG:3857 and PNG are advertised. The NRW-only `wms_nw_dgm-schummerung` service was verified as an alternative but is not used. | **CC BY 4.0**. Provider credit pattern: `© GeoBasis-DE / BKG (year of last data reference) CC BY 4.0`; FieldTick credits `LIDAR terrain © GeoBasis-DE / BKG, 2021 (CC BY 4.0)`. | The product page reports the 2021 data reference; no fixed WMS refresh interval is asserted. |
| Austria | **Geoland Basemap Gelände**, basemap.at / Austrian provincial geodata partners | WMTS `bmapgelaende` WGS84BoundingBox gives **46.358770–49.037872 N, 8.782379–17.5 E**. | WMTS JPEG hillshade, `bmapgelaende`, style `grau`, Google3857 tile matrix through **17**. The resource template is `.../{z}/{TileRow}/{TileCol}.jpeg`; FieldTick therefore uses `{z}/{y}/{x}` order. | **Open Government Data License Austria / CC BY 4.0**. Required credit: `Data source: basemap.at (CC BY 4.0)`. | The basemap.at product page labels shading updates **annual**; no service-level refresh interval is asserted. |
| Hungary | **DEM25**, Lechner Knowledge Center | WMS capabilities give **45.67055052968132–48.60925345186255 N, 16.012113988914162–22.94866944371534 E**. The metadata's slightly tighter extent is not used for pruning. | National **25 m digital elevation model**, WMS layer **`EL.DEM25`**, EPSG:3857 and PNG. FieldTick caps this source at zoom 14 rather than inventing detail at higher zooms. Metadata lineage says it is derived from Lechner's national DTM; the original 5 m DEM is a separate **commercial** product. | **CC BY 4.0**. Credit: `Terrain © Lechner Knowledge Center (CC BY 4.0)`. | Dataset publication **2026-09-04**; metadata stamp **2026-12-14**; status `onGoing`. No refresh interval is published. |
| Slovenia | **LIDAR analytical hillshade (PAS)**, Geodetska uprava Republike Slovenije (GURS), via e-prostor | The WMS **service-root** capabilities give **45.38489900207312–47.0122049982773 N, 13.156452347013044–16.70686132830782 E**. The LIDAR layer's own bbox in the capabilities is a broken single-tile box (~250 × 290 m) and is not used. Live probes show **partial coverage with stable gaps** (see below) — the box prunes requests, it is not a populated-coverage claim. | WMS 1.3.0 layer **`SI.GURS.ZPDZ:LIDAR`** ("Podoba analitičnega senčenja" — analytical shading image), PNG. The layer advertises **EPSG:3794 and CRS:84**; FieldTick uses **CRS:84** (longitude/latitude bbox order). The product is GURS's LiDAR-derived hillshade; the underlying national relief model (DMR) is documented as a **0.5 m** grid. No scale denominators are published; z18 over Ljubljana returns real PNGs, so the range is 5–18 like the other national WMS sources. | **CC BY 4.0** under the GURS general terms. Required credit: source, data type and the time the data refers to **or** the dataset status date. FieldTick credits `LIDAR terrain © Geodetska uprava Republike Slovenije, 2026-12-25 (CC BY 4.0)`; the date is the **verified dataset status date**, because GURS publishes no per-sheet acquisition date through the WMS. | GURS's current nationwide programme is **Ciklično lasersko skeniranje Slovenije 2023–2025** (2023 central, 2024 eastern, 2025 western phases; announced complete in the clss.si viewer on 2026-06-03). The served mosaic's gap pattern is **consistent with** that phase order, but this is an inference, not per-sheet verification. The first nationwide cycle (2011–2015) is served by ARSO, whose portal returned **503** throughout verification. |
| Switzerland | **swissALTI3D relief shading** (`ch.swisstopo.swissalti3d-reliefschattierung`), Federal Office of Topography swisstopo | Not read from capabilities (the 1.8 MB capabilities document was not parsed). FieldTick uses a conservative country box **45.80–47.90 N, 5.90–10.60 E**; a Munich tile outside Switzerland returned a **334-byte blank** PNG. | Hillshade of the 0.5 m swissALTI3D terrain model (LiDAR-derived below ~2000 m, photogrammetry above). WMTS REST `https://wmts.geo.admin.ch/1.0.0/{layer}/default/current/3857/{z}/{x}/{y}.png`, PNG, tile pyramid verified to **z18**. | swisstopo **free geodata (OGD)** terms: free use incl. commercial, source credit required. Credit: `Terrain © swisstopo, swissALTI3D (OGD)`. The terms warn that excessive use of the geoservices infrastructure may be restricted. | `current` time dimension; no refresh interval is asserted. |
| France | **LiDAR HD MNT hillshade** (`IGNF_LIDAR-HD_MNT_ELEVATION.ELEVATIONGRIDCOVERAGE.SHADOW`), IGN Géoplateforme (cartes.gouv.fr) | Layer bbox not read (the 3 MB capabilities document was not parsed). FieldTick uses metropolitan France **41.30–51.15 N, 5.20 W–9.65 E**. **LiDAR HD coverage is still incomplete**: uncovered areas return blank tiles. A tile outside France (Munich) returned **404**. | IGN's LiDAR HD ground model (about 10 pts/m² survey; 1 m MNT) shaded. WMTS KVP, layer style `normal`, tile matrix set `PM` (EPSG:3857), PNG; **z8–z18 returned tiles, z19 404**. | **Licence Ouverte 2.0** (Etalab) for the data; service governed by the cartes.gouv.fr CGU (`https://cartes.gouv.fr/cgu`). Credit: `LIDAR terrain © IGN, LiDAR HD (Licence Ouverte 2.0)`. | IGN is still flying and publishing LiDAR HD blocks; no fixed refresh interval is asserted. |
| Spain | **Mapa LiDAR** (`EL.GridCoverageDSM`), IGN-CNIG, PNOA-LiDAR first coverage | IDEE MDT WMTS WGS84BoundingBox **27.634–43.944 N, 18.211 W–4.779 E** (includes the Canary Islands). Tiles over Toulouse and Lisbon returned blank 1.6 KB PNGs. | **2.5 m digital SURFACE model** (not a terrain model), shaded, with coloured building and vegetation-height overlays and hydrography; WMTS KVP, tile matrix set `GoogleMapsCompatible`, PNG, pre-generated to **z17**. Spain's terrain-only hillshade (`Relieve` on `servicios.idee.es/wmts/mdt`) is a 25 m global DEM blend and was **not used**. | **CC BY 4.0 scne.es**, no fees. Credit: `LIDAR surface © IGN-CNIG, PNOA-LiDAR (CC BY 4.0 scne.es)`. | First PNOA-LiDAR coverage (2008–2015); the second coverage is not in this service. |
| Belgium - Flanders | **DHMV II multidirectional hillshade 25 cm** (`DHMV_II_HILL_25cm`), Digitaal Vlaanderen | WMS EX_GeographicBoundingBox **50.64–51.51 N, 2.52–5.94 E**. A tile over Namur (Wallonia) returned an **888-byte blank** PNG. | WMS 1.3.0 `https://geo.api.vlaanderen.be/DHMV/wms`, EPSG:3857, PNG. Hillshade computed in 8 directions, 35° sun, 2x vertical exaggeration. | Flemish "gebruiksrecht geografische webdiensten": free, no public-access restriction; the "Gebruiksrecht geografische webdiensten" page (2026-12-26) says the service can be used by everyone and defers to the dataset metadata, which carries no attribution wording and no CC licence name; a source credit is shown anyway. Credit: `LIDAR terrain © Digitaal Vlaanderen, DHMV II`. | DHMV II was flown 2013-2015; DHMV III is in preparation. |
| Belgium - Wallonia | **MNT 2021-2022 hillshade** (layer `0` of `WALLONIE_MNT_2021_2022_HILLSHADE`), Service public de Wallonie (SPW) | WMS EX_GeographicBoundingBox **49.4836–50.8224 N, 2.8383–6.4332 E**. A tile over Antwerp returned an **888-byte blank** PNG. | WMS 1.3.0 on `geoservices.wallonie.be` ArcGIS, EPSG:3857, PNG. Hillshade of the **0.5 m** LiDAR terrain model (flights January-March 2022 and 2021). | The metawal catalogue record (`cf45d050-6f83-4b60-b2a3-614d220f1c44`, checked 2026-12-26) says the service is governed by the SPW **access and use conditions for geographic view services** (`LicServicesSPW.pdf`, which could not be retrieved from the verification network) and gives the credit `© SPW 2021-2022`. No CC licence is named for the service, so FieldTick shows `LIDAR terrain © SPW (Service public de Wallonie), 2021-2022`, links the conditions PDF and does not claim CC BY. **Read the PDF before release.** | Acquired 2021-2022. |
| England | **LIDAR Composite DTM 1 m 2022 hillshade** (`Lidar_Composite_Hillshade_DTM_1m`), Environment Agency | WMS EX_GeographicBoundingBox **49.8506–55.8771 N, 7.1048 W–2.0843 E**. A tile over Cardiff showed data only in the English part of the box (rest transparent). | WMS 1.3.0 `https://environment.data.gov.uk/spatialdata/lidar-composite-digital-terrain-model-dtm-1m-2022/wms`; the layer advertises **EPSG:27700 and CRS:84 only**, so FieldTick uses CRS:84. PNG. 1 m composite covers most of England. | **Open Government Licence v3.0**; credit `Contains Environment Agency information © Environment Agency (OGL v3.0)`. | 2022 composite; the dataset is superseded periodically. |
| Netherlands | **AHN4 DTM 0.5 m, raster function "AHN - Hillshade (statisch)"**, Actueel Hoogtebestand Nederland (AHN), served by Esri Nederland (`ahn.arcgisonline.nl`) | ImageServer full extent RD New 10000-280000 / 306250-618750 (approx. **50.7-53.6 N, 3.3-7.25 E**). A tile over Antwerp returned a **778-byte blank** PNG. | ArcGIS ImageServer `Hoogtebestand/AHN4_DTM_50cm`, `exportImage` in EPSG:3857 (FieldTick substitutes the tile extent into `bbox`), PNG, 256 px. 0.5 m LiDAR terrain model, static (fixed-sun) grey hillshade. | AHN data are **CC0 1.0** (the PDOK AHN WMS metadata states CC0); the service copyright text is "Esri Nederland, AHN", and no separate service terms were found. Credit: `LIDAR terrain © AHN (CC0) / Esri Nederland`. | AHN4 is the complete national dataset (2020-2022); AHN5/AHN6 exist as partial services and are not used. |
| Italy – South Tyrol | **DTM 0.5 m hillshade** (`p_bz-Elevation:DigitalTerrainModel-0.5m-Hillshade`, "Schummerung (DGM 0,5m)"), Autonome Provinz Bozen – Südtirol (`geoservices.buergernetz.bz.it/mapproxy`) | WMS EX_GeographicBoundingBox **46.1792–47.1703 N, 10.3486–12.5861 E**; transparent RGBA outside coverage. | WMS 1.3.0 GetMap, EPSG:3857, `image/png` with `TRANSPARENT=true`. | Service `<Fees>none</Fees>` and `<AccessConstraints>none</AccessConstraints>`. The province's 2.5 m DTM record is CC0, but the **0.5 m dataset licence could not be confirmed**, so no CC claim is made; credit: `LIDAR terrain © Autonome Provinz Bozen – Südtirol`. Re-check on the province open-data portal before release. | Hillshade of the 0.5 m DTM; masked to Italy (blank outside the province). |

### Slovakia: national source with Freemap fallback

`LidarFailover` / `UpstreamBreaker` (feature/map) decide per request. Closed: every tile goes to the national WMS. A tile that fails there (5xx, 429, network error, or a 200 that is an XML/HTML error page; 404 is "no data", not a failure) is served from Freemap for that tile. After **3 consecutive failures** the breaker opens: the national server is not contacted for **10 minutes** (longer if it sent `Retry-After`, capped at 1 hour), every tile comes from Freemap. After the cooldown exactly **one** request probes the national service; success switches back, a failed probe doubles the cooldown (20, 40, then 60 minutes max). Cancelled requests do not count. While an offline pack downloads the fallback is never used (a down primary fails the tile instead), so packs contain only national tiles. Both sources are masked by the same Slovak border polygon. The attribution line and the LiDAR row of the layers sheet ("Using ÚGKK SR DMR 5.0 via Freemap (national portal unavailable)") show when the fallback is active.

Look: the national WMS layer 0 is GKÚ's own shading (not rendered during the outage, so the visual match could not be compared); Freemap's tiles are a grey JPEG hillshade, so colour and sun angle may differ slightly when the source changes. To verify after the outage: GetCapabilities layers/CRS, one tile at z10/572/352 against the Freemap tile.

Slovak **DMR 6.0** is not used for this layer: the catalogue describes it as covering selected locations
from the second scanning cycle, so it does not provide the same nationwide coverage as DMR 5.0. Raw LAZ
point clouds are also available from the Slovak provider, but FieldTick displays the provider's derived
raster hillshade rather than redistributing or parsing a point cloud.

Hungary's DEM is intentionally labelled **Terrain** in its attribution, not LIDAR. It is useful for
orientation but has visibly less detail than the higher-resolution laser-scanning layers. No vertical-datum
conversion or engineering-grade elevation claim is made.

Slovenia is the one source whose **advertised box and live coverage disagree**: the service-root box
reaches into Austria, Hungary, Croatia and Italy, the layer's own metadata bbox is a broken single-tile
box, and a 2026-12-25 probe grid (0.25° cells across the box) found real hillshade in roughly **half**
of the cells, with gaps that repeated identically on re-probe — south-eastern Slovenia east of
≈16.0°E below ≈46.3°N, the north-west at ≈46.6°N (≈13.6°E–14.9°E) and a strip along the southern
(Croatian) border at ≈45.4°N. FieldTick keeps the advertised box for request pruning — like every other
source here, border tiles can be empty and the proxy reports them as unavailable — and credits the
dataset **status date** rather than guessing an acquisition cycle. The gap pattern matches the published
CLSS 2023–2025 phase order (central → eastern → western), and the Hungarian service returns an **empty**
tile over Prekmurje where the Slovenian service returns real data, which is why Slovenia is drawn above
Hungary in the layer stack.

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
- Slovak WMS page (licence "CC BY 4.0", author "GKÚ Bratislava"): <https://www.gku.sk/gku/produkty-sluzby/zbgis/wms.html>
- Freemap Slovakia tile sets and request to contact the team for high-traffic use: <https://wiki.openstreetmap.org/wiki/Freemap_Slovakia>
- ÚGKK SR permission for DMR 5.0 (author "ÚGKK SR"): <https://wiki.openstreetmap.org/wiki/WikiProject_Slovakia/Sources>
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
- Slovenian WMS capabilities (service root and `SI.GURS.ZPDZ:LIDAR` layer): <https://ipi.eprostor.gov.si/wms-si-gurs-dts/ows?SERVICE=WMS&REQUEST=GetCapabilities>
- GURS general terms, licence and required credit wording: <https://www.e-prostor.gov.si/dostopi/javni-dostop/>
- Slovenian LiDAR product descriptions (PAS/DMR, 0.5 m DMR grid, CLSS products): <https://www.e-prostor.gov.si/podrocja/drzavni-topografski-sistem/daljinsko-zaznavanje/>
- CLSS 2023–2025 announcement (viewer complete for all of Slovenia): <https://www.gov.si/novice/2026-06-03-lidarski-podatki-za-celotno-slovenijo-dostopni-v-pregledovalniku-3d-podatkov/>
- CLSS 3D data viewer (per-sheet acquisition dates and downloads): <https://clss.si/>
- GURS public web-services metadata record (returned **503** during verification): <https://eprostor.gov.si/imps/srv/api/records/6b84ac7e-39e6-483c-af03-3c5e97ca5d2e>
- swisstopo WMTS capabilities: <https://wmts.geo.admin.ch/EPSG/3857/1.0.0/WMTSCapabilities.xml>; free geodata terms: <https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices>
- swisstopo tile used: <https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.swissalti3d-reliefschattierung/default/current/3857/{z}/{x}/{y}.png>
- IGN Géoplateforme WMTS capabilities (3 MB): <https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetCapabilities&VERSION=1.0.0>; CGU: <https://cartes.gouv.fr/cgu>; LiDAR HD product page: <https://geoservices.ign.fr/lidarhd>
- IDEE Mapa LiDAR WMTS capabilities: <https://wmts-mapa-lidar.idee.es/lidar?request=GetCapabilities&service=WMTS>; MDT WMTS (not used, `Relieve`): <https://servicios.idee.es/wmts/mdt?request=GetCapabilities&service=WMTS>; catalogue record: <https://datos.gob.es/es/catalogo/e00125901-spaign-mapa-lidar>
- Flemish DHMV WMS capabilities: <https://geo.api.vlaanderen.be/DHMV/wms?request=GetCapabilities&service=WMS&version=1.3.0>; catalogue entry: <https://www.vlaanderen.be/datavindplaats/catalogus/wmts-digitaal-hoogtemodel-vlaanderen>
- Walloon hillshade WMS capabilities: <https://geoservices.wallonie.be/arcgis/services/RELIEF/WALLONIE_MNT_2021_2022_HILLSHADE/MapServer/WMSServer?request=GetCapabilities&service=WMS>; service metadata: <https://geoservices.wallonie.be/arcgis/rest/services/RELIEF/WALLONIE_MNT_2021_2022_HILLSHADE/MapServer/info/iteminfo>
- AHN4 DTM 0.5 m ImageServer (rendering rules listed in `?f=pjson`): <https://ahn.arcgisonline.nl/arcgis/rest/services/Hoogtebestand/AHN4_DTM_50cm/ImageServer>; AHN open-data (CC0) record: <https://data.overheid.nl/dataset/47567-actueel-hoogtebestand-nederland--ahn--dtm>; PDOK AHN WMS (CC0, no hillshade): <https://service.pdok.nl/rws/ahn/wms/v1_0?request=GetCapabilities&service=WMS>
- SPW access and use conditions for view services: <https://geoportail.wallonie.be/files/documents/ConditionsSPW/LicServicesSPW.pdf>; Flemish web-service usage right: <https://www.vlaanderen.be/digitaal-vlaanderen/onze-oplossingen/geografische-webdiensten/gebruiksrecht-en-privacyverklaring-geografische-webdiensten>
- Environment Agency DTM 1 m 2022 WMS capabilities: <https://environment.data.gov.uk/spatialdata/lidar-composite-digital-terrain-model-dtm-1m-2022/wms?request=GetCapabilities&service=WMS&version=1.3.0>; OGL v3.0: <https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/>
- Slovenian LiDAR WMTS sibling, EPSG:3794 only, **not used** (not Web Mercator; its WMS binding returned 400): <https://geohub.gov.si/ags/rest/services/TEMELJNE_KARTE/LIDAR202325CVAT/MapServer/WMTS/1.0.0/WMTSCapabilities.xml>

On the research date, real requests returned images as follows:

- Czech `dmr5g:GrayscaleHillshade` in EPSG:3857: **HTTP 200, image/png, 256 × 256**.
- Polish `Raster` at z14/x9148/y5394 using CRS:84: **HTTP 200, image/png**.
- BKG `de_basemapde_web_raster_hillshade` at z10/x544/y355 (Munich): **HTTP 200, image/png**.
- Hungarian `EL.DEM25` at z14/x9058/y5729: **HTTP 200, image/png**.
- Austrian `bmapgelaende` at z10/TileRow355/TileCol558: **HTTP 200, image/jpeg**. The equivalent
  x/y-ordered URL returned 404, confirming the provider's row/column convention.
- The Freemap XYZ source was checked with a real tile containing eastern Slovakia at **z10/x572/y352**:
  **HTTP 200, image/jpeg**. The TMS-flipped y coordinate (**671**) returned **HTTP 404**.
- Slovenian `SI.GURS.ZPDZ:LIDAR` in CRS:84: **HTTP 200, image/png** at z5 (whole advertised box),
  z10–z14 and z18 over Ljubljana (real 34–70 KB tiles). The raw-colon layer name
  (`LAYERS=SI.GURS.ZPDZ:LIDAR`) and the `%3A`-encoded form returned byte-identical images, so the
  app's unencoded WMS builder is safe. EPSG:3857 is also accepted by the server although the layer
  does not advertise it; FieldTick still uses the advertised CRS:84.
- Slovenian coverage probes (256 px, repeated three times for stability): real hillshade over the
  Ljubljana basin, the 2023 central and 2024 eastern CLSS areas and parts of the west; stable empty
  tiles (~1 KB) in Prekmurje south of ≈46.3°N, the far north-west (≈46.6°N north of ≈13.6°E–14.6°E)
  and the southern border strip. Out-of-country control boxes returned the same empty tiles.
- Hungarian `EL.DEM25` over Prekmurje (z14, ≈16.2°E/46.6°N): **HTTP 200 but a 334-byte empty PNG**,
  while the Slovenian service returned a real 34 KB tile at the same location — the basis for
  drawing Slovenia above Hungary.

Western European additions, 2026-12-26 (single test tiles, viewed):

- swisstopo `swissalti3d-reliefschattierung` at z14/x8530/y5766 (Bern) and z17/z18: **HTTP 200, image/png** (grey hillshade; z18 35 KB). Munich z10: 334-byte blank PNG.
- IGN `IGNF_LIDAR-HD_MNT_ELEVATION.ELEVATIONGRIDCOVERAGE.SHADOW` at z14/x8510/y5661 (Alsace), z8 and z18: **200, image/png** (clear terrain hillshade); z19: **404**; Munich z10: **404**.
- IDEE `EL.GridCoverageDSM` at z15/x15787/y12674 (Madrid): **200, image/png**, 172 KB shaded surface with red building overlay; Toulouse/Lisbon z10: 1.6 KB blank. IDEE `Relieve` at z17 (Rio Tinto) was a 1.7 KB blocky 25 m grey tile and was rejected.
- Flanders `DHMV_II_HILL_25cm` z14 over Antwerp: **200, image/png** (39 KB). Wallonia hillshade z14 over Namur: **200, image/png** (45 KB). England `Lidar_Composite_Hillshade_DTM_1m` z14 near Sheffield (CRS:84): **200, image/png** (46 KB, clear terrain).

- AHN `exportImage` (rule `AHN - Hillshade (statisch)`, EPSG:3857) at z15 over Utrecht and z14 over Amsterdam: **200, image/png** (34 / 32 KB, clear 0.5 m terrain); z14 over Antwerp: 778-byte blank PNG.

The Slovak WMS `GetCapabilities` and a Slovak `GetMap` request both returned **HTTP 503** during the
provider's announced **23–28 December 2026** outage. The original WMS is therefore not used as the live
Slovak data path in this build. A post-outage check remains useful for future provider validation.

## Raw elevation endpoints for the sweep planner (2026-12-26)

The overlay above shows hillshade pictures. The sweep planner (follow contours, along the slope) needs **heights**, so it
uses a second, separate set of endpoints that return raw elevation values, one request per area, only when the user presses
"Get elevation for this area" (`:core:terrain`, `DemSources`). The request box is the area plus 40 m, at most 2000 x 2000 cells
(coarser than the native resolution when the area is larger; the preview shows the real resolution), 40 s read timeout, no
retries and no tiling of large regions. The answer is kept on the device (`filesDir/terrain`) so a plan made at home works in the
field. All requests are made in EPSG:4326; the answer's own georeference is read when present. One area uses one source (vertical
datums differ between countries) and the source and resolution are shown in the plan preview.

| Country | Product / service | Resolution | Licence and credit | Request | Verified |
|---|---|---|---|---|---|
| Czechia | ČÚZK DMR 5G, ArcGIS ImageServer `dmr5g` | 2 m (service cell size 2; F32, 0.18-0.3 m accuracy) | CC BY 4.0, "© ČÚZK, DMR 5G" | `https://ags.cuzk.gov.cz/arcgis2/rest/services/dmr5g/ImageServer/exportImage?bbox=W,S,E,N&bboxSR=4326&imageSR=4326&size=C,R&format=tiff&pixelType=F32&f=image` | yes: service metadata (F32, 2 m, max 15000 x 4100); 4326 request answered; a 50 x 50 TIFF received (uncompressed, tiled, GeoTIFF) |
| Netherlands | AHN4 DTM 0.5 m, Esri Nederland ImageServer `Hoogtebestand/AHN4_DTM_50cm` | 0.5 m (F32) | CC0 1.0 | `https://ahn.arcgisonline.nl/arcgis/rest/services/Hoogtebestand/AHN4_DTM_50cm/ImageServer/exportImage?...` (same parameters) | yes: metadata and a 20 x 20 GeoTIFF received (real fixture in the tests); a 4326 request answered |
| France | IGN LiDAR HD MNT (`IGNF_LIDAR-HD_MNT_ELEVATION.ELEVATIONGRIDCOVERAGE.LAMB93`), then RGE ALTI 1 m (`ELEVATION.ELEVATIONGRIDCOVERAGE.HIGHRES`), Géoplateforme WMS-R | 0.5 m (LiDAR HD, incomplete coverage), 1 m | Licence Ouverte 2.0, "© IGN" | `https://data.geopf.fr/wms-r/wms?SERVICE=WMS&REQUEST=GetMap&VERSION=1.3.0&LAYERS=...&CRS=EPSG:4326&BBOX=S,W,N,E&WIDTH=C&HEIGHT=R&FORMAT=image/x-bil;bits=32` (raw little-endian float32, north row first; no-data -99999) | yes: both layers returned 4 x 4 floats at an Alsace point (175.7 and 175.8 m, real fixtures in the tests); capabilities list `image/x-bil;bits=32`, max 5010 px. Where LiDAR HD has no data the answer is no-data and RGE ALTI is asked |
| Poland | GUGiK NMT 1 m grid, WCS 2.0.1 `DTM_PL-KRON86-NH_TIFF` | 1 m (F32) | "free of charge and can be used for any purpose" (geoportal.gov.pl), credit "© GUGiK / Geoportal.gov.pl"; WCS allows at most 7 km² per request (the planner skips the source above 6.5 km²) | `https://mapy.geoportal.gov.pl/wss/service/PZGIK/NMT/GRID1/WCS/DigitalTerrainModelFormatTIFF?SERVICE=WCS&VERSION=2.0.1&REQUEST=GetCoverage&COVERAGEID=DTM_PL-KRON86-NH_TIFF&FORMAT=image/tiff&SUBSET=Lat,<crs uri>(S,N)&SUBSET=Long,<crs uri>(W,E)&SCALESIZE=Lat(R),Long(C)` | yes: capabilities (CRS 4326, `AccessConstraints none`) and a 10 x 10 float GeoTIFF near Kraków (209-210 m; real fixture). The licence text itself is not machine-readable; the Geoportal page was checked |
| Spain | IGN-CNIG MDT05, WCS 2.0.1 `Elevacion4258_5` | 5 m, **whole-metre heights** (16-bit integers) | CC BY 4.0 (scne.es), "© Instituto Geográfico Nacional de España" | `https://servicios.idee.es/wcs-inspire/mdt?SERVICE=WCS&VERSION=2.0.1&REQUEST=GetCoverage&COVERAGEID=Elevacion4258_5&FORMAT=image/tiff&SUBSET=Lat(S,N)&SUBSET=Long(W,E)&SCALESIZE=Lat(R),Long(C)` | yes: a 10 x 10 int16 GeoTIFF near Madrid (590-593 m; real fixture). The 1 m height steps are too coarse for contours below about 2 m spacing; the planner's smoothing hides most of it |
| Anywhere | AWS Terrain Tiles (Terrarium PNG), `https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png` | about 30 m in Europe (EU-DEM, SRTM); zoom 13, 12 or 11 (at most 25 tiles) | Mapzen; EU-DEM © Copernicus, SRTM © USGS | up to 25 tiles for the area, decoded and resampled | yes: already the map's relief source (see above); the PNG decoder is tested with generated Terrarium tiles. Labelled "coarse" |
| Own walks | none (offline) | the walk's spacing, about 5 m cells | the user's own data | inverse-distance weighting of the recorded altitudes of a boundary walk, 8 samples at least | n/a; labelled "from your walks" |

Not used, with the reason: **Slovakia** (ZBGIS DMR 5.0 / `dmr3_5_10` ImageServer: HTTP 503 during the provider's announced
23-28 December 2026 outage, so nothing could be verified; the planner uses coarse tiles until the endpoint is checked after the
outage), **Switzerland** (swisstopo offers the height API for single points and profiles, and swissALTI3D as tile downloads, but
no bounding-box raster endpoint was found; one point per request is not a suitable pattern), **Germany, Austria, Hungary,
Slovenia, England, Flanders, Wallonia, South Tyrol** (only hillshade or colour-ramp services were verified, not raw heights; Germany's
federal states publish DGM downloads, not a nation-wide WCS), **Denmark and Finland** (need an access token). Each can be
added as one `DemSource` entry once a raw-value endpoint and its licence are verified.

Decoders (`:core:terrain`): single-band GeoTIFF (strips or tiles, uncompressed or deflate, float32 / int16 / uint8), raw BIL
float32, and PNG for the Terrarium tiles (`javax.imageio` does not exist on Android). Values below -1000 m or above 9000 m and
NaN are no-data. An answer is accepted when at least 90 % of the cells inside the area hold a height, otherwise the next source
is tried (the service boxes of neighbouring countries overlap).

## Neighbouring countries considered but not used

- **Ukraine** — no verified public national LiDAR or DEM tile service was found (the TechnicalGIS
  LiDAR/elevation atlas lists "None known" as of 2026-10-18). The state land-cadastral geoportal's
  services are not publicly accessible during the martial-law restriction period, so nothing could be
  verified end to end. Not added.
- **Croatia** — the DGU geoportal's anonymous WMS access covers **orthophoto** products only
  (DOF 2025/26 and the 2022/23 "orthophoto LiDAR" imagery); the digital terrain model / LiDAR raster
  products require registered (and paid) access. The anonymous orthophoto WMS is imagery, not the
  terrain hillshade this overlay needs, and the DGU host did not resolve from the verification
  environment. Not added.
- **Switzerland** — the earlier DNS failure was on `wmts10.geo.swisstopo.ch`; the supported
  `wmts.geo.admin.ch` host resolves and is **now used** (see the table).
- **Netherlands (PDOK)** — now covered by the AHN ImageServer row above. PDOK's AHN WMS (`service.pdok.nl/rws/ahn/wms/v1_0`, CC0) exposes only `dtm_05m`, a
  **colour-ramped elevation** layer, not a hillshade; the ArcGIS hillshade rendering rules mentioned in
  community forums are not an official service. Not added.
- **Luxembourg** — the open-data WMTS (`wmts1.geoportail.lu/opendata/service`, CC0) and a 2024 LiDAR
  hillshade exist per the catalogue, but the capabilities request timed out three times from the
  verification network, so no layer or tile was verified. Not added.
- **Scotland** — the Remote Sensing Scotland WMS offers LiDAR DTM layers per phase with an elevation-colour
  style and no hillshade layer; coverage is partial by phase. Not added.
- **Wales** — hillshades are published as COG downloads; no verified DTM hillshade WMS. Northern Ireland —
  only coastal-survey tile services (LiDAR 2021/2022 coastal strips). Not added.
- **Portugal** — DGT's national LiDAR (2 m MDT, CC BY 4.0) is delivered as downloads/STAC; the WMS found
  (`geo2.dgterritorio.gov.pt`) is hypsometry/contours. No hillshade tile service. Not added.
- **Italy (other regions)** — South Tyrol is now added (see table). No national LiDAR hillshade service. The MASE PCN publishes per-region WMS (`LIDAR_<REGION>.map`)
  and some regions (Emilia-Romagna DTM 0.5 m, South Tyrol 0.5 m) publish their own, as DTM rather than
  hillshade; they would each need separate verification and licence checks. Second pass (2026-12-26):
  South Tyrol's hillshade was later found on `geoservices.buergernetz.bz.it/mapproxy/wms` and added; Friuli Venezia Giulia's
  0.5 m LiDAR 2017-2020 is download-only with no stated licence; Trentino's LiDAR is download-only; Piemonte's ICE
  LiDAR is a 5 m DSM with unconfirmed licence; Sardinia's DTM 1 m (CC BY 4.0 via MASE) is an elevation-ramp WMS, not
  a hillshade (the PCN host also redirect-looped for the fetch tool); Tuscany's `DSM_Ombre` is a Florence-city 2007
  DSM. Not added.
- **Wales** — `datamap.gov.wales` publishes 1 m LiDAR DSM/DTM hillshade layers (2020-23) under the **OGL**, but the
  GeoServer capabilities timed out and guessed `geonode:` layer names returned `LayerNotDefined`, so no layer could be
  verified. **Scotland** — the Remote Sensing Scotland WMS (`ows.remotesensing.data.gov.scot/geoserver`, redirected
  from `srsp-ows.jncc.gov.uk`) lists per-phase DTM/DSM layers; the 368 KB capabilities could not be read in full and no
  hillshade was found. Not added.
- **Luxembourg** — the geoportail.lu hosts (`wmts1`, `wmts`, `wmts3`, `wms.inspire`) did not answer from the
  verification network on a second attempt; the 2024 hillshade datasets list "licence not specified" on data.gouv.fr.
  Not added.
- **Catalonia (ICGC)** — "Fast WMS/WMTS of shaded relief" is limited to 1:25 000 and its endpoint pages returned 403;
  the national IDEE source already covers Catalonia. **Greece** — the Hellenic Cadastre 5 m DEM (2007-2009) is listed
  as offline download only; no WMS or licence found. **Serbia** — RGZ's 1 m DTM is behind registered access; no open
  WMS found.
- **Moldova** — `geodata.gov.md` serves a 2007 **5 m DTM** shaded layer (`DTM_shadow_detailed`, a non-LiDAR
  derivative) and a tile looked right, but no licence text could be found (AccessConstraints "NONE").
  Not added until the terms are confirmed.
- **Romania, Bulgaria, Greece, Serbia, Bosnia and Herzegovina, Montenegro, North Macedonia, Albania,
  Kosovo** — no open national LiDAR/DTM hillshade WMS/WMTS was found (Romania has a volunteer viewer,
  not an official service). Not added.
- **Slovenia's first LiDAR cycle (2011–2015)** — served by ARSO (`gis.arso.gov.si`), which returned
  **HTTP 503** on every path during verification. The GURS e-prostor WMS above is the live Slovenian
  path instead.

## FieldTick behaviour

- The **Map → Layers → Terrain & LIDAR** switch is off by default. Enabling it loads a style variant
  containing the supported national raster sources; disabling it restores the previous base style.
- `MapProxy` converts each virtual tile URL to the appropriate upstream request: WMS `GetMap` for ČÚZK,
  Poland, Germany, Hungary, Slovenia, Flanders, Wallonia and England, ArcGIS ImageServer `exportImage` for the Netherlands, and direct XYZ/WMTS requests for Slovakia, Austria, Switzerland, France and Spain. It checks zoom and
  bounding-box coverage locally and reports provider responses to the layer state holder.
- **Border masking (pixel level).** The rectangular coverage boxes spill over neighbouring countries and
  some providers answer there with opaque no-data pixels (basemap.at's grey JPEG hillshade, dark WMS gaps),
  which used to show as big overlapping rectangles. Pruning whole tiles was not enough: at low zoom every tile
  straddles a border. `MapProxy` now masks each proxied tile against the provider's border polygon
  (`CountryBorders`, `TileMasker`):
  - tiles wholly outside the polygon are answered locally and never reach the provider;
  - tiles wholly inside pass through untouched (no decode) unless the provider has configured no-data
    colours (`LidarProvider.noData`, currently Slovenia: opaque black), which are keyed to transparent;
  - border-straddling tiles are decoded (JPEG or PNG), the polygon is rasterised into the tile's Web Mercator
    pixel grid (4 vertical sub-scanlines, exact horizontal coverage, so edges are anti-aliased), alpha is
    multiplied by the coverage and the tile is re-encoded as PNG with alpha. Masks are cached in a small
    LRU (48 entries) keyed by provider/z/x/y. Rasterising costs about 0.4 ms per tile on a desktop JVM;
    the Android PNG encode dominates on a phone.
  The tile URL space is `lidar3/<id>/z/x/y.png` (the old `lidar/` and `lidar2/` paths are still routed), so tiles that
  MapLibre cached unmasked, or as blue squares (the former "empty" PNG decoded to 50 % blue), are never reused. Offline regions downloaded with LiDAR
  before this change reference the old URLs and need re-downloading. Slovakia uses `lidar4/sk/...`: its WMS tiles are requested with
  `TRANSPARENT=false` and any remaining alpha is flattened onto light grey (`flattenOnto`) before masking, because the service's PNGs
  carried transparent holes that showed the base map through the relief.
- **Border data.** The country polygons that mask every provider are stored in the compact binary asset
  `feature/map/src/main/resources/fieldtick/borders.bin` (about 740 KB, format "FTB1": varint deltas at 1e-6
  degrees, see the header of `tools/borders/build_borders.py`). They come from **OpenStreetMap admin_level=2
  boundary relations** (© OpenStreetMap contributors, **ODbL 1.0**): OSM borders are surveyed to the metre and
  neighbouring countries share the same border ways, so two neighbouring masks meet along an identical
  polyline (no gap, no overlap; the Natural Earth 1:50 m asset used before missed the real border by up to
  ~0.5 km). **Licence:** `borders.bin` is a derived database and is offered under the ODbL
  (`tools/borders/DATA_LICENCE.md`); the rest of FieldTick stays Apache-2.0. The attribution is in `NOTICE`,
  the About screen and `third_party_licenses/README.md`.
  Rebuild: `tools/borders/SOURCE.json` holds the Overpass query, the OSM base timestamp of the snapshot and the
  SHA-256 of the 54 MB JSON file, which is **not** committed. Fetch it once with the query in SOURCE.json
  (`curl --data-urlencode "data=<query>" https://overpass-api.de/api/interpreter -o osm-admin2.json`, one
  request; the `[date:]` clause may be ignored by the server, then the data can differ and the pin will
  refuse it: update timestamp and SHA-256 after review), then run
  `python3 -I tools/borders/build_borders.py --input osm-admin2.json`. The script verifies the SHA-256, simplifies
  every way once with a 10 m Douglas-Peucker tolerance (x scaled by cos(lat)), assembles rings, drops rings
  that miss the provider box (overseas pieces), clips the rest to the box padded by 0.1 degree, and fails above
  an 800 KB size guard. Output is deterministic. `tools/borders/regions.json` maps provider ids to OSM relation
  ids and coverage boxes. Regional services (Flanders, Wallonia, South Tyrol, England) use their country
  polygon: they answer transparent tiles outside their region, so only the country is masked.
  `CountryBordersTest` pins the accuracy (tripoints within 15 m, CZ/DE, CZ/AT, CZ/SK and CZ/PL seams with
  exactly one mask per sampled point, size budget).
- **Zoom gating.** National LiDAR is requested only from zoom 8 (`LIDAR_MIN_ZOOM`); below that every tile
  straddles borders and the product is not meaningful. While the LiDAR layer is on, every base style also
  gets the seamless ~30 m terrain hillshade (AWS Terrain Tiles, Terrarium encoding, MapLibre's native
  `hillshade` layer, attribution "Terrain (~30 m, not LiDAR)") from zoom 4, drawn below the national layers,
  so countries without LiDAR and zoomed-out views still show relief without patchwork rectangles.
- **Sources checked again (2026-12-26, no change).** Hungary: only the 25 m DDM25 is open; the 5 m DDM is a
  digitised 1:10 000 product and a commercial one, with no open endpoint found (a guessed `ddm5` service
  returned 404). Croatia: the DMR WMS requires registration and a fee (`geoportal.dgu.hr/services/auth/dmr`).
  Romania: no official ANCPI/military DTM service URL found; the LiDAR survey is not national yet.
  Nothing new was added.
- The layers sheet shows loading, ready, error, no-data, and outside-coverage states. The attribution
  dialog credits the enabled sources with localized labels and licence links.
- Offline-region estimates and downloads include sources only when the switch is enabled and the
  provider permits offline use. The per-provider terms, their source URLs and the
  `allowsOfflineCaching` decision are in [OFFLINE_PACKS.md](OFFLINE_PACKS.md); providers whose offline terms are
  forbidden or unconfirmed (Poland, Freemap Slovakia, Flanders, Wallonia, South Tyrol) are not stored offline. Poland is excluded from offline harvesting because its service terms
  exclude automatic image collection. Existing base-map sources and controls are unchanged.
- MapLibre remains responsible for cached-tile fallback; a provider outage never causes synthetic terrain
  to be drawn. Coverage boxes are request-pruning bounds, and border tiles can be empty.

See `docs/i18n/GLOSSARY.md` for the localized terminology used by the strings.
