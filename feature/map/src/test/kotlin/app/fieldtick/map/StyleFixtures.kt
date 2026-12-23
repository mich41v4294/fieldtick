package app.fieldtick.map

/** Trimmed copy of the structure of https://tiles.openfreemap.org/styles/liberty (2026-12-23). */
internal object StyleFixtures {
    const val LIBERTY = """{
 "version": 8, "name": "Liberty",
 "sources": {
  "ne2_shaded": {"maxzoom": 6, "tileSize": 256, "tiles": ["https://tiles.openfreemap.org/natural_earth/ne2sr/{z}/{x}/{y}.png"], "type": "raster"},
  "openmaptiles": {"type": "vector", "url": "https://tiles.openfreemap.org/planet"}
 },
 "sprite": "https://tiles.openfreemap.org/sprites/ofm_f384/ofm",
 "glyphs": "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
 "layers": [
  {"id": "background", "type": "background", "paint": {"background-color": "#f8f4f0"}},
  {"id": "natural_earth", "type": "raster", "source": "ne2_shaded", "maxzoom": 6},
  {"id": "park", "type": "fill", "source": "openmaptiles", "source-layer": "park"},
  {"id": "waterway_tunnel", "type": "line", "source": "openmaptiles", "source-layer": "waterway"},
  {"id": "water", "type": "fill", "source": "openmaptiles", "source-layer": "water"},
  {"id": "place_label", "type": "symbol", "source": "openmaptiles", "source-layer": "place", "layout": {"text-font": ["Noto Sans Regular"]}}
 ]
}"""

    const val TILEJSON = """{"tilejson":"3.0.0","tiles":["https://tiles.openfreemap.org/planet/20261220_080001_pt/{z}/{x}/{y}.pbf"],"maxzoom":14,"minzoom":0}"""
    const val TILEJSON_NEXT = """{"tilejson":"3.0.0","tiles":["https://tiles.openfreemap.org/planet/20261227_080001_pt/{z}/{x}/{y}.pbf"],"maxzoom":14,"minzoom":0}"""
}
