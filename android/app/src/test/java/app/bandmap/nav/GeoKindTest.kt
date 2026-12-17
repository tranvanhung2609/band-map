package app.bandmap.nav

import org.junit.Assert.assertEquals
import org.junit.Test

class GeoKindTest {
    @Test fun mapsOsmTagsToIconKinds() {
        assertEquals("fuel", Geo.kindOf("amenity", "fuel"))
        assertEquals("health", Geo.kindOf("amenity", "pharmacy"))
        assertEquals("shop", Geo.kindOf("shop", "supermarket"))
        assertEquals("hotel", Geo.kindOf("tourism", "hotel"))
        assertEquals("sight", Geo.kindOf("tourism", "museum"))
        assertEquals("bus", Geo.kindOf("highway", "bus_stop"))
        assertEquals("road", Geo.kindOf("highway", "residential"))
        assertEquals("", Geo.kindOf("building", "yes"))
        assertEquals("", Geo.kindOf("", ""))
    }
}
