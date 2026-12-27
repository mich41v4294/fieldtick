package app.fieldtick.export.layerindex

import java.io.File
import java.util.Random

/** Streams synthetic OsmAnd-style GPX to disk (never builds the document in memory). Test/benchmark only. */
internal object SyntheticGpx {
    class Spec(
        val waypoints: Int,
        val seed: Long = 1,
        /** Waypoints are drawn around this many random "ore district" centres (Gaussian), plus a uniform tail. */
        val centres: Int = 60,
        val trackPoints: Int = 0,
        val tracks: Int = 0,
        val withDescriptions: Boolean = true,
        /** Also place some waypoints around the antimeridian. */
        val antimeridian: Boolean = true,
    )

    /** Waypoint coordinates (as written, 6 decimals) are returned only when [keep] is set, for assertions. */
    class Written(val lat: DoubleArray?, val lon: DoubleArray?, val names: Array<String>?)

    fun write(file: File, spec: Spec, keep: Boolean = false): Written {
        val rnd = Random(spec.seed)
        val cLat = DoubleArray(spec.centres) { 35 + rnd.nextDouble() * 35 }
        val cLon = DoubleArray(spec.centres) { -10 + rnd.nextDouble() * 50 }
        val keepLat = if (keep) DoubleArray(spec.waypoints) else null
        val keepLon = if (keep) DoubleArray(spec.waypoints) else null
        val keepName = if (keep) arrayOfNulls<String>(spec.waypoints) else null
        file.bufferedWriter(Charsets.UTF_8, 1 shl 16).use { w ->
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            w.write("<gpx version=\"1.1\" creator=\"synthetic\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:osmand=\"https://osmand.net\">\n")
            w.write("<metadata><name>synthetic</name></metadata>\n")
            val types = arrayOf("Pb-Zn", "Cu", "Au", "U", "Sn-W", "Fe")
            val sb = StringBuilder(256)
            for (i in 0 until spec.waypoints) {
                var lat: Double
                var lon: Double
                val r = rnd.nextInt(100)
                if (spec.antimeridian && r < 2) {
                    lat = -20 + rnd.nextDouble() * 10
                    lon = if (rnd.nextBoolean()) 179.0 + rnd.nextDouble() else -180.0 + rnd.nextDouble()
                } else if (r < 10) {
                    lat = -80 + rnd.nextDouble() * 160
                    lon = -180 + rnd.nextDouble() * 360
                } else {
                    val c = rnd.nextInt(spec.centres)
                    lat = (cLat[c] + rnd.nextGaussian() * 0.6).coerceIn(-85.0, 85.0)
                    lon = (cLon[c] + rnd.nextGaussian() * 0.9).coerceIn(-179.99, 179.99)
                }
                lat = Math.round(lat * 1e6) / 1e6
                lon = Math.round(lon * 1e6) / 1e6
                val name = "Occurrence ${i + 1} " + types[i % types.size]
                keepLat?.set(i, lat); keepLon?.set(i, lon); keepName?.set(i, name)
                sb.setLength(0)
                sb.append("<wpt lat=\"").append(lat).append("\" lon=\"").append(lon).append("\">")
                sb.append("<name>").append(name).append("</name>")
                if (spec.withDescriptions) sb.append("<desc>Mineral occurrence in district ").append(i % 977).append("; host rock gneiss, sampled 1974.</desc>")
                sb.append("<type>").append(types[i % types.size]).append("</type>")
                sb.append("</wpt>\n")
                w.write(sb.toString())
            }
            for (t in 0 until spec.tracks) {
                w.write("<trk><name>track $t</name><trkseg>\n")
                var lat = 45.0 + rnd.nextDouble() * 5
                var lon = 10.0 + rnd.nextDouble() * 5
                var heading = rnd.nextDouble() * 6.28
                for (p in 0 until spec.trackPoints) {
                    heading += rnd.nextGaussian() * 0.15
                    lat += Math.sin(heading) * 0.0002
                    lon += Math.cos(heading) * 0.0002
                    sb.setLength(0)
                    sb.append("<trkpt lat=\"").append(Math.round(lat * 1e6) / 1e6).append("\" lon=\"").append(Math.round(lon * 1e6) / 1e6).append("\"><ele>400</ele></trkpt>\n")
                    w.write(sb.toString())
                }
                w.write("</trkseg></trk>\n")
            }
            w.write("</gpx>\n")
        }
        @Suppress("UNCHECKED_CAST")
        return Written(keepLat, keepLon, keepName as Array<String>?)
    }
}
