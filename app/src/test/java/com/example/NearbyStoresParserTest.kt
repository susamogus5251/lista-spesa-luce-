package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.NearbyStoresService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NearbyStoresParserTest {

    private fun service(): NearbyStoresService =
        NearbyStoresService(ApplicationProvider.getApplicationContext<Context>())

    @Test
    fun parseOverpassJson_returnsSortedStores() {
        val json = """
            {
              "elements": [
                {
                  "type": "node",
                  "id": 101,
                  "lat": 45.086,
                  "lon": 9.075,
                  "tags": {
                    "shop": "supermarket",
                    "name": "Esselunga Lungavilla",
                    "addr:street": "Via Roma",
                    "addr:housenumber": "12"
                  }
                }
              ]
            }
        """.trimIndent()

        val places = service().parseOverpassResponseBody(json, 45.085, 9.074)
        assertEquals(1, places.size)
        assertEquals("Esselunga Lungavilla", places.first().name)
        assertEquals("Via Roma 12", places.first().address)
        assertEquals("Supermercato", places.first().shopTypeLabel)
    }

    @Test
    fun parseOverpassXmlRemark_throwsCleanMessageWithoutJsonException() {
        val xmlError = """
            <?xml version="1.0" encoding="UTF-8"?>
            <osm version="0.6" generator="Overpass API">
              <remark>runtime error: Query timed out in "query" at line 2 after 15 seconds.</remark>
            </osm>
        """.trimIndent()

        val result = runCatching {
            service().parseOverpassResponseBody(xmlError, 45.085, 9.074)
        }
        assertTrue(result.isFailure)
        val msg = result.exceptionOrNull()?.message.orEmpty()
        assertFalse(msg.contains("JSONObject"))
        assertTrue(msg.contains("runtime error"))
    }

    @Test
    fun parseOverpassXmlElements_parsesValidOsmXml() {
        val xmlOsm = """
            <?xml version="1.0" encoding="UTF-8"?>
            <osm version="0.6">
              <node id="202" lat="45.086" lon="9.075">
                <tag k="shop" v="bakery"/>
                <tag k="name" v="Panificio Centrale"/>
                <tag k="addr:street" v="Via Cavour"/>
              </node>
              <way id="303">
                <center lat="45.087" lon="9.076"/>
                <tag k="shop" v="supermarket"/>
                <tag k="name" v="Coop Vicino"/>
              </way>
            </osm>
        """.trimIndent()

        val places = service().parseOverpassResponseBody(xmlOsm, 45.085, 9.074)
        assertEquals(2, places.size)
        assertEquals("Panificio Centrale", places[0].name)
        assertEquals("Coop Vicino", places[1].name)
    }

    @Test
    fun parsePhotonStoresJson_filtersByRadiusAndShopKey() {
        val photonJson = """
            {
              "features": [
                {
                  "geometry": { "coordinates": [9.075, 45.086] },
                  "properties": {
                    "osm_type": "N",
                    "osm_id": 55,
                    "osm_key": "shop",
                    "osm_value": "supermarket",
                    "name": "Conad City",
                    "street": "Via Garibaldi",
                    "city": "Lungavilla"
                  }
                },
                {
                  "geometry": { "coordinates": [9.075, 45.086] },
                  "properties": {
                    "osm_type": "N",
                    "osm_id": 56,
                    "osm_key": "highway",
                    "osm_value": "bus_stop",
                    "name": "Fermata Bus"
                  }
                }
              ]
            }
        """.trimIndent()

        val places = service().parsePhotonStoresJson(photonJson, 45.085, 9.074, 2500)
        assertEquals(1, places.size)
        assertEquals("Conad City", places.first().name)
        assertEquals("Via Garibaldi, Lungavilla", places.first().address)
    }

    @Test
    fun buildOverpassQuery_includesRelationsMallsHypermarketsAndAroundFilter() {
        val query = service().buildOverpassQuery(45.085, 9.074, 40_000, includeSmallShops = true)
        assertTrue(query.contains("nwr[\"shop\""))
        assertTrue(query.contains("hypermarket"))
        assertTrue(query.contains("mall"))
        assertTrue(query.contains("\"landuse\"=\"retail\""))
        assertTrue(query.contains("(around:40000,45.08500,9.07400)"))
    }

    @Test
    fun parseOverpassJson_findsMallsHypermarketsAndKeepsStoresAtSameDistanceOppositeDirections() {
        val json = """
            {
              "elements": [
                {
                  "type": "relation",
                  "id": 9001,
                  "center": { "lat": 45.012, "lon": 9.104 },
                  "tags": {
                    "shop": "supermarket",
                    "name": "Iper Montebello",
                    "brand": "Iper La grande i"
                  }
                },
                {
                  "type": "way",
                  "id": 9002,
                  "center": { "lat": 44.992, "lon": 9.035 },
                  "tags": {
                    "landuse": "retail",
                    "name": "Centro Commerciale Voghera Est"
                  }
                },
                {
                  "type": "node",
                  "id": 9003,
                  "lat": 45.085,
                  "lon": 9.134,
                  "tags": {
                    "shop": "supermarket",
                    "name": "Lidl"
                  }
                },
                {
                  "type": "node",
                  "id": 9004,
                  "lat": 45.085,
                  "lon": 9.014,
                  "tags": {
                    "shop": "supermarket",
                    "name": "Lidl"
                  }
                }
              ]
            }
        """.trimIndent()

        val places = service().parseOverpassResponseBody(json, 45.085, 9.074)
        assertEquals(4, places.size)
        assertTrue(places.any { it.name == "Iper Montebello" && it.shopTypeLabel == "Ipermercato" })
        assertTrue(places.any { it.name == "Centro Commerciale Voghera Est" && it.shopTypeLabel == "Centro Commerciale" })
        assertEquals(2, places.count { it.name == "Lidl" })
    }

    @Test
    fun parsePhotonStoresJson_acceptsShoppingCentersTaggedAsLanduseRetail() {
        val photonJson = """
            {
              "features": [
                {
                  "geometry": { "coordinates": [9.035, 44.992] },
                  "properties": {
                    "osm_type": "W",
                    "osm_id": 778,
                    "osm_key": "landuse",
                    "osm_value": "retail",
                    "name": "Centro Commerciale Voghera Est",
                    "city": "Voghera"
                  }
                }
              ]
            }
        """.trimIndent()

        val places = service().parsePhotonStoresJson(photonJson, 45.085, 9.074, 20_000)
        assertEquals(1, places.size)
        assertEquals("Centro Commerciale Voghera Est", places.first().name)
        assertEquals("mall", places.first().shopType)
        assertEquals("Centro Commerciale", places.first().shopTypeLabel)
    }
}
