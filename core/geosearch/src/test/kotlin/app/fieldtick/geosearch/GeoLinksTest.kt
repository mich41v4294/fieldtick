package app.fieldtick.geosearch

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GeoLinksTest {
    private fun found(s: String): ReceivedLocation = (GeoLinks.parse(s) as? GeoLinkResult.Found)?.location ?: error("not found: $s -> ${GeoLinks.parse(s)}")

    private fun assertAt(l: ReceivedLocation, lat: Double, lon: Double) {
        assertThat(l.lat).isWithin(1e-6).of(lat)
        assertThat(l.lon).isWithin(1e-6).of(lon)
    }

    // ---- geo: ----
    @Test fun geoPlain() {
        val l = found("geo:50.0710792,14.40094")
        assertAt(l, 50.0710792, 14.40094); assertThat(l.source).isEqualTo(LinkSource.GEO_URI); assertThat(l.label).isNull()
    }

    @Test fun geoZoomAndAltitudeAndUncertainty() {
        val l = found("geo:50.1,14.2,350;u=30?z=14")
        assertAt(l, 50.1, 14.2); assertThat(l.zoom).isEqualTo(14.0)
    }

    @Test fun geoQLatLonWithEncodedLabel() {
        val l = found("geo:50.1,14.2?q=50.1,14.2(Nov%C3%BD%20Sm%C3%ADchov)&z=16")
        assertAt(l, 50.1, 14.2); assertThat(l.label).isEqualTo("Nový Smíchov"); assertThat(l.zoom).isEqualTo(16.0)
    }

    @Test fun geoZeroZeroWithCoordinatesInQ() {
        val l = found("geo:0,0?q=-33.86,151.21(Sydney+Opera)")
        assertAt(l, -33.86, 151.21); assertThat(l.label).isEqualTo("Sydney Opera")
    }

    @Test fun geoZeroZeroWithSearchTermIsSearch() {
        assertThat(GeoLinks.parse("geo:0,0?q=bankomaty")).isEqualTo(GeoLinkResult.Search("bankomaty", LinkSource.GEO_URI))
    }

    @Test fun geoWithLabelOnlyQ() {
        val l = found("geo:50.1,14.2?q=Jáchymov")
        assertAt(l, 50.1, 14.2); assertThat(l.label).isEqualTo("Jáchymov")
    }

    @Test fun geoNegativeAndOutOfRange() {
        assertAt(found("geo:-33.5,-70.6"), -33.5, -70.6)
        assertThat(GeoLinks.parse("geo:95.0,14.0")).isEqualTo(GeoLinkResult.None)
    }

    // ---- Google Maps ----
    @Test fun googleViewport() {
        val l = found("https://www.google.com/maps/@50.0755381,14.4378005,15z")
        assertAt(l, 50.0755381, 14.4378005); assertThat(l.zoom).isEqualTo(15.0); assertThat(l.source).isEqualTo(LinkSource.GOOGLE_MAPS)
    }

    @Test fun googlePlacePrefersPinOverViewport() {
        val l = found("https://www.google.com/maps/place/Jáchymov/@50.37,12.9,13z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d50.3729!4d12.9186")
        assertAt(l, 50.3729, 12.9186); assertThat(l.label).isEqualTo("Jáchymov"); assertThat(l.zoom).isEqualTo(13.0)
    }

    @Test fun googlePlaceNameWithPlusesAndPercent() {
        val l = found("https://www.google.com/maps/place/Caf%C3%A9+Louvre,+Praha/@50.08,14.42,17z")
        assertThat(l.label).isEqualTo("Café Louvre, Praha"); assertAt(l, 50.08, 14.42)
    }

    @Test fun googleQueryLatLon() {
        assertAt(found("https://maps.google.com/?q=50.0875,14.4213"), 50.0875, 14.4213)
        assertAt(found("https://www.google.com/maps?q=-33.8568%2C151.2153&z=17"), -33.8568, 151.2153)
        assertAt(found("https://www.google.com/maps/search/?api=1&query=50.1%2C-14.2"), 50.1, -14.2)
    }

    @Test fun googleSearchPathCoordinatesAndDirDestination() {
        assertAt(found("https://www.google.com/maps/search/50.1234,14.5678"), 50.1234, 14.5678)
        assertAt(found("https://www.google.com/maps/dir//50.1234,14.5678/@50.2,14.4,12z"), 50.1234, 14.5678)
    }

    @Test fun googleCountryDomainAndTextQueryIsSearch() {
        assertAt(found("https://www.google.cz/maps/@50.1,14.2,10z"), 50.1, 14.2)
        assertThat(GeoLinks.parse("https://www.google.com/maps?q=Praha")).isEqualTo(GeoLinkResult.Search("Praha", LinkSource.GOOGLE_MAPS))
    }

    @Test fun googleShortLinks() {
        for (u in listOf("https://maps.app.goo.gl/AbC123xyz", "https://goo.gl/maps/AbC123", "https://g.co/kgs/abc")) {
            val r = GeoLinks.parse(u)
            assertThat(r).isInstanceOf(GeoLinkResult.ShortLink::class.java)
            assertThat((r as GeoLinkResult.ShortLink).url).isEqualTo(u)
        }
    }

    @Test fun googleSharedTextUsesLineBeforeLinkAsLabel() {
        val l = found("Pizzeria U Medvídků\nhttps://www.google.com/maps/@50.08,14.42,17z")
        assertThat(l.label).isEqualTo("Pizzeria U Medvídků")
    }

    @Test fun unrelatedGoogleHostIsIgnored() {
        assertThat(GeoLinks.parse("https://www.google.com/search?q=50.1,14.2")).isEqualTo(GeoLinkResult.None)
        assertThat(GeoLinks.parse("https://evil.example/maps/@50.1,14.2,10z")).isEqualTo(GeoLinkResult.None)
    }

    // ---- Mapy.cz ----
    @Test fun mapyXIsLongitudeYIsLatitude() {
        val l = found("https://mapy.cz/zakladni?x=14.4378005&y=50.0755381&z=15")
        assertAt(l, 50.0755381, 14.4378005); assertThat(l.zoom).isEqualTo(15.0); assertThat(l.source).isEqualTo(LinkSource.MAPY)
    }

    @Test fun mapyPlacePinIsLonLat() {
        assertAt(found("https://mapy.cz/turisticka?x=14.40&y=50.07&z=17&source=coor&id=14.4378%2C50.0755"), 50.0755, 14.4378)
        assertAt(found("https://mapy.com/en/zakladni?source=coor&id=-70.6,-33.5&x=-70.6&y=-33.5&z=12"), -33.5, -70.6)
    }

    @Test fun mapyDocumentedShowmapAndRoute() {
        assertAt(found("https://mapy.com/fnc/v1/showmap?mapset=winter&center=14.4203523,50.0313731&zoom=16&marker=true"), 50.0313731, 14.4203523)
        assertAt(found("https://mapy.com/fnc/v1/route?mapset=traffic&start=14.4606,50.0878&end=14.3681,50.0292"), 50.0292, 14.3681)
    }

    @Test fun mapyShortLink() {
        assertThat(GeoLinks.parse("https://mapy.cz/s/abcdefghij")).isInstanceOf(GeoLinkResult.ShortLink::class.java)
        assertThat(GeoLinks.parse("https://mapy.com/en/s/abcdefghij")).isInstanceOf(GeoLinkResult.ShortLink::class.java)
    }

    @Test fun mapyAxisSwapGuard() {
        // y=14 x=50 would be lat 14 lon 50 (valid); an out-of-range y is never silently swapped.
        assertThat(GeoLinks.parse("https://mapy.cz/zakladni?x=50.0&y=140.0")).isEqualTo(GeoLinkResult.None)
    }

    // ---- OpenStreetMap / OsmAnd / others ----
    @Test fun osmFragmentAndMarker() {
        val l = found("https://www.openstreetmap.org/#map=17/50.0755/14.4378")
        assertAt(l, 50.0755, 14.4378); assertThat(l.zoom).isEqualTo(17.0)
        assertAt(found("https://www.openstreetmap.org/?mlat=50.1&mlon=14.2#map=10/50.5/14.5"), 50.1, 14.2)
        assertAt(found("https://osm.org/?mlat=-33.5&mlon=-70.6"), -33.5, -70.6)
    }

    @Test fun osmShortGoLinkNeedsNetwork() {
        assertThat(GeoLinks.parse("https://osm.org/go/0EEQjE--")).isInstanceOf(GeoLinkResult.ShortLink::class.java)
    }

    @Test fun osmAndPin() {
        assertAt(found("https://osmand.net/map?pin=50.1,14.2#15/50.0/14.0"), 50.1, 14.2)
    }

    @Test fun appleAndWaze() {
        assertAt(found("https://maps.apple.com/?ll=50.1,14.2&q=Dropped%20Pin"), 50.1, 14.2)
        assertAt(found("https://waze.com/ul?ll=50.1%2C14.2&navigate=yes"), 50.1, 14.2)
    }

    // ---- text ----
    @Test fun plainCoordinatesAndDms() {
        assertThat(found("50.3729, 12.9186").source).isEqualTo(LinkSource.COORDINATES)
        assertAt(found("50°22'22\"N 12°55'07\"E"), 50.372778, 12.918611)
        assertAt(found("Look here:\n50.3729, 12.9186"), 50.3729, 12.9186)
    }

    @Test fun plusCode() {
        val code = PlusCodes.encode(50.3729, 12.9186)
        val l = found(code)
        assertThat(l.source).isEqualTo(LinkSource.PLUS_CODE)
        assertThat(l.lat).isWithin(0.001).of(50.3729); assertThat(l.lon).isWithin(0.001).of(12.9186)
    }

    @Test fun garbage() {
        assertThat(GeoLinks.parse("")).isEqualTo(GeoLinkResult.None)
        assertThat(GeoLinks.parse("hello world")).isEqualTo(GeoLinkResult.None)
        assertThat(GeoLinks.parse("https://example.com/page")).isEqualTo(GeoLinkResult.None)
    }

    @Test fun trailingPunctuationOfALinkInProse() {
        assertAt(found("See https://www.google.com/maps/@50.1,14.2,10z."), 50.1, 14.2)
    }

    // ---- builders ----
    @Test fun builders() {
        assertThat(LocationLinks.geoUri(50.1, 14.2)).isEqualTo("geo:50.100000,14.200000")
        assertThat(LocationLinks.geoUri(50.1, -14.2, "Café (A)", 16)).isEqualTo("geo:50.100000,-14.200000?q=50.100000,-14.200000(Caf%C3%A9%20%5BA%5D)&z=16")
        assertThat(LocationLinks.googleMapsUrl(50.1, 14.2)).isEqualTo("https://www.google.com/maps/search/?api=1&query=50.100000,14.200000")
        assertThat(LocationLinks.googleNavigationUri(50.1, 14.2)).isEqualTo("google.navigation:q=50.100000,14.200000")
        // Mapy: lon,lat order.
        assertThat(LocationLinks.mapyUrl(50.1, 14.2)).contains("center=14.200000,50.100000")
        assertThat(LocationLinks.mapyRouteUrl(50.1, 14.2)).contains("end=14.200000,50.100000")
    }

    @Test fun builderOutputParsesBack() {
        for (u in listOf(
            LocationLinks.geoUri(-33.5, 151.2, "Label, with comma"), LocationLinks.googleMapsUrl(-33.5, 151.2),
            LocationLinks.mapyUrl(-33.5, 151.2), LocationLinks.mapyRouteUrl(-33.5, 151.2), LocationLinks.openStreetMapUrl(-33.5, 151.2),
        )) assertAt(found(u), -33.5, 151.2)
        assertThat(found(LocationLinks.geoUri(1.0, 2.0, "Label, with comma")).label).isEqualTo("Label, with comma")
    }

    @Test fun coordinateTexts() {
        assertThat(LocationLinks.decimal(50.37290, 12.91860)).isEqualTo("50.37290, 12.91860")
        assertThat(LocationLinks.dms(50.372778, -12.918611)).isEqualTo("50\u00b022\u203222.0\u2033 N, 12\u00b055\u203207.0\u2033 W")
        assertThat(LocationLinks.dms(0.0, 0.0)).isEqualTo("0\u00b000\u203200.0\u2033 N, 0\u00b000\u203200.0\u2033 E")
        val t = LocationLinks.shareText(50.1, 14.2, "Mine", CoordinateStyle.DECIMAL)
        assertThat(t).startsWith("Mine\n50.10000, 14.20000\n")
        assertThat(t).contains("google.com/maps/search"); assertThat(t).contains("mapy.com/fnc/v1/showmap")
    }

    // ---- resolver (the network path is not exercised: hosts are allow-listed, the first hop must be https) ----
    @Test fun resolverRefusesUnlistedHosts() {
        val r = ShortLinkResolver(hostAllowed = { false }).resolve("https://maps.app.goo.gl/abc")
        assertThat(r).isEqualTo(ShortLinkResolver.Result.Failed(false))
        assertThat(ShortLinkResolver.defaultHostAllowed("maps.app.goo.gl")).isTrue()
        assertThat(ShortLinkResolver.defaultHostAllowed("evil.example")).isFalse()
        assertThat(ShortLinkResolver.defaultHostAllowed("google.com.evil.example")).isFalse()
    }
}
