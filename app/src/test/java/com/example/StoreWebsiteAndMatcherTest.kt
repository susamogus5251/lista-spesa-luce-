package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.NearbyStoresService
import com.example.data.StoreOffersMatcherRepository
import com.example.data.StoreWebsiteResolver
import com.example.data.StoreWebsiteScraper
import com.example.data.StoreWebsiteSnapshot
import com.example.data.ScrapedWebsiteOffer
import com.example.model.GroceryCategory
import com.example.model.NearbyPlace
import com.example.model.ShoppingItem
import com.example.ui.components.OsmTileCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StoreWebsiteAndMatcherTest {

    private fun storeSample(
        osmId: String = "node_1",
        name: String = "Lidl Voghera",
        brand: String = "Lidl",
        shopType: String = "supermarket",
        websiteUrl: String? = null
    ) = NearbyPlace(
        osmId = osmId,
        name = name,
        brand = brand,
        shopType = shopType,
        shopTypeLabel = "Supermercato",
        address = "Via Emilia 10, Voghera",
        latitude = 45.0,
        longitude = 9.0,
        distanceMeters = 1200,
        websiteUrl = websiteUrl
    )

    @Test
    fun resolveCandidateUrls_mapsItalianChainsAndNormalizesOsmWebsite() {
        val lidlUrls = StoreWebsiteResolver.resolveCandidateUrls(storeSample())
        assertTrue(lidlUrls.any { it.contains("lidl.it") })

        val customStore = storeSample(
            osmId = "node_99",
            name = "Market Centrale",
            brand = "Market Centrale",
            websiteUrl = "marketcentrale.it"
        )
        val customUrls = StoreWebsiteResolver.resolveCandidateUrls(customStore)
        assertTrue(customUrls.contains("https://marketcentrale.it"))
        assertTrue(customUrls.contains("https://marketcentrale.it/offerte"))
    }

    @Test
    fun parseWebsiteHtml_extractsJsonLdAndHtmlOffersWithPrices() {
        val html = """
            <html>
              <head>
                <title>Offerte Settimana - Lidl Italia</title>
                <meta name="description" content="Scopri le offerte settimanali su alimentari e fresco." />
                <script type="application/ld+json">
                  {
                    "@context": "https://schema.org",
                    "@type": "Product",
                    "name": "Olio Extra Vergine 1 L",
                    "offers": { "@type": "Offer", "price": "5.99" }
                  }
                </script>
              </head>
              <body>
                <div class="card"><span>Latte Intero Fresco 1 L</span><span>€1,29 -20%</span></div>
                <div class="card"><span>Pasta di Semola 500 g</span><span>0,89 € Volantino</span></div>
              </body>
            </html>
        """.trimIndent()

        val snap = StoreWebsiteScraper().parseWebsiteHtml("lidl", "https://www.lidl.it/c/offerte", html)
        assertTrue(snap.connected)
        assertEquals("Offerte Settimana - Lidl Italia", snap.pageTitle)
        assertTrue(snap.offers.any { it.productTitle.contains("Olio Extra Vergine") && it.priceEuro == 5.99 })
        assertTrue(snap.offers.any { it.productTitle.contains("Latte Intero") && it.priceEuro == 1.29 && it.promoBadge == "-20%" })
        assertTrue(snap.offers.any { it.productTitle.contains("Pasta di Semola") && it.priceEuro == 0.89 })
    }

    @Test
    fun parseOverpassJson_preservesOsmWebsiteTag() {
        val service = NearbyStoresService(ApplicationProvider.getApplicationContext<Context>())
        val json = """
            {
              "elements": [
                {
                  "type": "node",
                  "id": 444,
                  "lat": 45.086,
                  "lon": 9.075,
                  "tags": {
                    "shop": "supermarket",
                    "name": "Coop Lungavilla",
                    "website": "http://www.coop.it/offerte-test"
                  }
                }
              ]
            }
        """.trimIndent()

        val places = service.parseOverpassResponseBody(json, 45.085, 9.074)
        assertEquals(1, places.size)
        assertEquals("https://www.coop.it/offerte-test", places.first().websiteUrl)
    }

    @Test
    fun websiteBackedMatcher_worksSafelyWithoutFirebaseAndAppliesScrapedPrices() {
        val repo = StoreOffersMatcherRepository()
        val store = storeSample(websiteUrl = "https://www.lidl.it/offerte")
        val items = listOf(
            ShoppingItem(
                id = "i1",
                familyId = "f1",
                name = "Latte Intero",
                quantity = 1,
                unit = "L",
                category = GroceryCategory.LATTICINI.label,
                addedByProfileId = "p1",
                addedByName = "Luca"
            ),
            ShoppingItem(
                id = "i2",
                familyId = "f1",
                name = "Mele Golden",
                quantity = 1,
                unit = "kg",
                category = GroceryCategory.ORTOFRUTTA.label,
                addedByProfileId = "p1",
                addedByName = "Luca"
            )
        )
        val snapshot = StoreWebsiteSnapshot(
            domainKey = "lidl",
            sourceUrl = "https://www.lidl.it/offerte",
            connected = true,
            pageTitle = "Offerte Lidl",
            offers = listOf(
                ScrapedWebsiteOffer(
                    productTitle = "Latte Intero Fresco 1L",
                    priceEuro = 1.19,
                    priceLabel = "€1,19",
                    regularPriceLabel = null,
                    promoBadge = "-25%",
                    sourceUrl = "https://www.lidl.it/offerte"
                )
            ),
            textSnippet = "Offerte Lidl Latte Intero Fresco €1,19 -25%"
        )

        val groups = repo.buildWebsiteBackedStoreGroups(
            stores = listOf(store),
            pendingItems = items,
            scrapedByDomain = mapOf("lidl" to snapshot)
        )

        assertEquals(1, groups.size)
        val group = groups.first()
        assertTrue(group.scrapedFromWebsite)
        assertEquals("https://www.lidl.it/offerte", group.websiteUrl)
        val milk = group.matchedProducts.first { it.itemName == "Latte Intero" }
        assertTrue(milk.isVerifiedFromWebsite)
        assertEquals(1.19, milk.estimatedPriceEuro ?: 0.0, 0.001)
        assertEquals("-25%", milk.offerBadge)

        val directPromos = repo.buildDirectWebsitePromotions(
            stores = listOf(store),
            pendingItems = items,
            scrapedByDomain = mapOf("lidl" to snapshot)
        )
        assertEquals(1, directPromos.size)
        assertTrue(directPromos.first().isFromStoreWebsite)
        assertTrue(directPromos.first().matchesShoppingList)
        assertEquals("https://www.lidl.it/offerte", directPromos.first().sourceUrl)
    }

    @Test
    fun repositoryPublicMethods_doNotCrashWhenFirebaseIsUninitialized() = runBlocking {
        // Test empty & non-Firebase-ready path on bespoke local-only store without external HTTP wait
        val customStore = NearbyPlace(
            osmId = "node_local_1",
            name = "Bottega di Quartiere",
            brand = "Bottega di Quartiere",
            shopType = "convenience",
            shopTypeLabel = "Alimentari",
            address = "Via Roma 1",
            latitude = 45.085,
            longitude = 9.074,
            distanceMeters = 300,
            websiteUrl = null
        )
        val items = listOf(
            ShoppingItem(
                id = "i1",
                familyId = "f1",
                name = "Pane fresco",
                quantity = 1,
                unit = "kg",
                category = GroceryCategory.PANETTERIA.label,
                addedByProfileId = "p1",
                addedByName = "Anna"
            )
        )
        val repo = StoreOffersMatcherRepository()
        val matched = repo.matchItemsToNearbyStores(listOf(customStore), items)
        assertNotNull(matched)
        assertFalse(matched.isEmpty())
        assertEquals(1, matched.first().matchedProducts.size)

        val promos = repo.fetchLiveNearbyPromotions("Lungavilla", listOf(customStore), items)
        assertNotNull(promos)
    }

    @Test
    fun osmTileCache_usesKeylessOsmProvidersWithoutCartoApiKeyWatermark() {
        val urls = OsmTileCache.buildTileUrls(z = 12, x = 2150, y = 1465)
        assertTrue(urls.isNotEmpty())
        assertTrue(urls.none { "carto" in it.lowercase() })
        assertTrue(urls.first().startsWith("https://tile.openstreetmap.org/12/2150/1465"))
    }

    @Test
    fun matchItemsToNearbyStores_returnsAllDiscoveredStoresBeyond15() = runBlocking {
        val stores = (1..25).map { idx ->
            storeSample(
                osmId = "node_local_$idx",
                name = "Negozio Vicino $idx",
                brand = "Bottega $idx",
                shopType = "supermarket",
                websiteUrl = null
            ).copy(distanceMeters = idx * 300)
        }
        val items = listOf(
            ShoppingItem(
                id = "i1",
                familyId = "f1",
                name = "Pane",
                quantity = 1,
                unit = "kg",
                category = GroceryCategory.PANETTERIA.label,
                addedByProfileId = "p1",
                addedByName = "Luca"
            )
        )
        val matched = StoreOffersMatcherRepository().matchItemsToNearbyStores(stores, items)
        assertEquals(25, matched.size)
        assertTrue(matched.all { (it.estimatedCostMinEuro ?: 0.0) > 0.0 && (it.estimatedCostMaxEuro ?: 0.0) >= (it.estimatedCostMinEuro ?: 0.0) })
    }

    @Test
    fun parseWebsiteHtml_extractsSplitTagPricesAndDistinguishesBaseCatalogVsPromo() {
        val catalogHtml = """
            <html>
              <head><title>Spesa Online Esselunga</title></head>
              <body>
                <div class="product">
                  <img alt="Mela Golden Val Venosta 1kg" src="/mela.jpg" />
                  <div class="price"><span>1</span><span>,</span><span>89</span> <span>€</span></div>
                </div>
                <script>
                  window.__DATA__ = {"productName":"Passata di Pomodoro 700g","currentPrice":"1.19"};
                </script>
              </body>
            </html>
        """.trimIndent()

        val catalogSnap = StoreWebsiteScraper().parseWebsiteHtml(
            domainKey = "esselunga",
            sourceUrl = "https://spesaonline.esselunga.it/commerce/nav/superstore/store/home",
            rawHtml = catalogHtml,
            defaultAsPromo = false
        )
        assertTrue(catalogSnap.connected)
        val apple = catalogSnap.offers.firstOrNull { it.productTitle.contains("Mela Golden") }
        assertNotNull(apple)
        assertEquals(1.89, apple?.priceEuro ?: 0.0, 0.001)
        assertFalse(apple?.isPromoOffer ?: true)

        val passata = catalogSnap.offers.firstOrNull { it.productTitle.contains("Passata di Pomodoro") }
        assertNotNull(passata)
        assertEquals(1.19, passata?.priceEuro ?: 0.0, 0.001)
        assertFalse(passata?.isPromoOffer ?: true)
    }

    @Test
    fun matcher_matchesItalianPluralsToBaseCatalogAndDifferentiatesChainPrices() {
        val repo = StoreOffersMatcherRepository()
        val esselunga = storeSample(osmId = "node_ess", name = "Esselunga Voghera", brand = "Esselunga")
        val carrefour = storeSample(osmId = "node_car", name = "Carrefour Express", brand = "Carrefour")
        val eurospin = storeSample(osmId = "node_eur", name = "Eurospin Montebello", brand = "Eurospin")

        val items = listOf(
            ShoppingItem(
                id = "i1",
                familyId = "f1",
                name = "Mele",
                quantity = 1,
                unit = "kg",
                category = GroceryCategory.ORTOFRUTTA.label,
                addedByProfileId = "p1",
                addedByName = "Luca"
            ),
            ShoppingItem(
                id = "i2",
                familyId = "f1",
                name = "Olio Extra Vergine",
                quantity = 1,
                unit = "L",
                category = GroceryCategory.DISPENSA.label,
                addedByProfileId = "p1",
                addedByName = "Luca"
            )
        )

        val esselungaSnap = StoreWebsiteSnapshot(
            domainKey = "esselunga",
            sourceUrl = "https://spesaonline.esselunga.it/",
            connected = true,
            pageTitle = "Spesa Online Esselunga",
            offers = listOf(
                ScrapedWebsiteOffer(
                    productTitle = "Mela Golden 1kg",
                    priceEuro = 1.79,
                    priceLabel = "€1,79",
                    regularPriceLabel = null,
                    promoBadge = "Listino sito",
                    sourceUrl = "https://spesaonline.esselunga.it/",
                    isPromoOffer = false
                )
            ),
            textSnippet = "Mela Golden 1kg €1,79"
        )

        val groups = repo.buildWebsiteBackedStoreGroups(
            stores = listOf(esselunga, carrefour, eurospin),
            pendingItems = items,
            scrapedByDomain = mapOf("esselunga" to esselungaSnap)
        )

        val essGroup = groups.first { it.store.osmId == "node_ess" }
        val meleMatched = essGroup.matchedProducts.first { it.itemName == "Mele" }
        assertTrue(meleMatched.isVerifiedFromWebsite)
        assertFalse(meleMatched.hasOffer)
        assertEquals(1.79, meleMatched.estimatedPriceEuro ?: 0.0, 0.001)
        assertTrue(meleMatched.offerDetails.orEmpty().contains("Prezzo base dal sito"))

        val carGroup = groups.first { it.store.osmId == "node_car" }
        val eurGroup = groups.first { it.store.osmId == "node_eur" }
        val carOilPrice = carGroup.matchedProducts.first { it.itemName == "Olio Extra Vergine" }.estimatedPriceEuro!!
        val eurOilPrice = eurGroup.matchedProducts.first { it.itemName == "Olio Extra Vergine" }.estimatedPriceEuro!!
        assertTrue("Eurospin oil ($eurOilPrice) should be cheaper than Carrefour ($carOilPrice)", eurOilPrice < carOilPrice)
        assertTrue(StoreWebsiteResolver.resolveItemSearchUrls(carrefour, listOf("Latte Intero")).any { it.contains("carrefour.it/ricerca") })
    }
}
