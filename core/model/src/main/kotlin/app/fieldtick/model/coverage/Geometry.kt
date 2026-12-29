package app.fieldtick.model.coverage

/** A WGS84 position. The canonical type lives in `:core:geo`; this alias keeps the coverage and sweep code unchanged. */
typealias GeoPoint = app.fieldtick.geo.GeoPoint

/** A polygon with holes; the type and its maths (`Geo.contains`, `Geo.areaM2`) live in `:core:geo`. */
typealias GeoPolygon = app.fieldtick.geo.GeoPolygon
