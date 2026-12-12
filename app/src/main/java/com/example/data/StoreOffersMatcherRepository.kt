package com.example.data

import android.util.Log
import com.example.model.GroceryCategory
import com.example.model.LiveStorePromotion
import com.example.model.NearbyPlace
import com.example.model.ShoppingItem
import com.example.model.StoreMatchedProduct
import com.example.model.StoreProductGroup
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "StoreOffersMatcher"
private const val PRIMARY_TIMEOUT_MS = 15_000L
private const val FALLBACK_TIMEOUT_MS = 20_000L
private const val MATCH_CACHE_TTL_MS = 10 * 60 * 1000L
private const val PROMOS_CACHE_TTL_MS = 15 * 60 * 1000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

private val STOP_WORDS = setOf(
    "con", "per", "dal", "dalla", "del", "della", "dei", "degli", "nel", "nella",
    "sul", "sulla", "una", "uno", "gli", "che", "bio", "fresco", "fresca", "classico"
)

class StoreOffersMatcherRepository(
    private val websiteScraper: StoreWebsiteScraper = StoreWebsiteScraper()
) {

    private data class CachedMatch(val groups: List<StoreProductGroup>, val cachedAtMillis: Long)
    private data class CachedPromos(val promos: List<LiveStorePromotion>, val cachedAtMillis: Long)
    private val matchCache = ConcurrentHashMap<String, CachedMatch>()
    private val promosCache = ConcurrentHashMap<String, CachedPromos>()

    private fun isFirebaseReady(): Boolean = runCatching {
        FirebaseApp.getInstance()
        true
    }.getOrDefault(false)

    private val storeMatchSchema = Schema.obj(
        properties = mapOf(
            "storeMatches" to Schema.array(
                description = "Elenco dei negozi vicini con i prodotti disponibili della lista, offerte dai siti web e stima della spesa.",
                items = Schema.obj(
                    properties = mapOf(
                        "osmId" to Schema.string(description = "ID esatto osmId del negozio ricevuto in input."),
                        "storeSummaryNote" to Schema.string(description = "Breve nota utile su assortimento, offerte rilevate o convenienza del negozio in italiano."),
                        "estimatedTotalMinEuro" to Schema.double(description = "Stima minima realistica del costo totale in euro per gli articoli abbinati in questo negozio.", nullable = true),
                        "estimatedTotalMaxEuro" to Schema.double(description = "Stima massima realistica del costo totale in euro per gli articoli abbinati in questo negozio.", nullable = true),
                        "estimatedCostNote" to Schema.string(description = "Breve nota in italiano sulla fascia di prezzo del negozio o sui prezzi rilevati dal sito.", nullable = true),
                        "products" to Schema.array(
                            description = "Prodotti della lista della spesa reperibili in questo negozio.",
                            items = Schema.obj(
                                properties = mapOf(
                                    "itemName" to Schema.string(description = "Nome esatto dell'articolo dalla lista."),
                                    "requestedQuantity" to Schema.string(description = "Quantità e unità richieste, es. '2 L'."),
                                    "department" to Schema.string(description = "Reparto del negozio dove trovarlo."),
                                    "estimatedPriceEuro" to Schema.double(description = "Prezzo in euro per la quantità richiesta (priorità ai prezzi reali letti dal sito web del negozio).", nullable = true),
                                    "hasOffer" to Schema.boolean(description = "True se è presente un'offerta o promozione sul sito del negozio o tipica per questa insegna."),
                                    "offerBadge" to Schema.string(description = "Etichetta breve offerta, es. '-20%', '2x1', 'Volantino'", nullable = true),
                                    "offerDetails" to Schema.string(description = "Descrizione sintetica dell'offerta rilevata dal sito o consiglio risparmio.", nullable = true)
                                ),
                                optionalProperties = listOf("estimatedPriceEuro", "offerBadge", "offerDetails")
                            )
                        )
                    ),
                    optionalProperties = listOf("storeSummaryNote", "estimatedTotalMinEuro", "estimatedTotalMaxEuro", "estimatedCostNote")
                )
            )
        )
    )

    private val sharedSystemInstruction = content {
        text(
            """
            Sei un assistente esperto per organizzare la spesa nel modo più efficiente possibile.
            Ricevi una lista reale di negozi trovati tramite OpenStreetMap nelle vicinanze (con osmId, nome, insegna, tipologia shopType, websiteOffers rilevate automaticamente dai siti ufficiali dei negozi) e l'elenco degli articoli diversi da acquistare dalla lista della spesa familiare.
            Il tuo obiettivo è aiutare l'utente a capire QUANTI ARTICOLI DIVERSI DELLA LISTA può comprare in ciascun negozio per fare meno fermate e viaggi più efficienti, oltre a fornire PREZZI E OFFERTE REALI (quando presenti in websiteOffers) o una STIMA INDICATIVA DEL COSTO in euro.
            Per ciascun negozio fornito (fino ai primi 15 più rilevanti):
            1. Determina con precisione realistica quali articoli diversi della lista sono normalmente acquistabili in quel negozio in base alla sua tipologia e insegna:
               - supermarket / department_store / wholesale: coprono quasi tutti gli articoli alimentari, bevande e casa/igiene (viaggio unico).
               - convenience / alimentari: alimentari di base, latticini, pane, bevande, dispensa essenziale.
               - bakery / panificio: solo pane, focacce, brioche, prodotti da forno, farina/lievito.
               - greengrocer / ortofrutta: solo frutta, verdura, legumi freschi, erbe aromatiche.
               - butcher / macelleria: solo carne, salumi, preparati di carne.
               - seafood / pescheria: solo pesce fresco, molluschi, crostacei.
               - cheese / dairy: solo formaggi, latte, yogurt, burro, uova.
               - chemist: solo prodotti casa, detersivi, igiene personale.
            2. Inserisci ciascun articolo della lista al massimo una volta per negozio, mantenendo esattamente l'osmId originale.
            3. Se in websiteOffers o websiteSnippet ci sono prezzi o promozioni reali per l'articolo o prodotti equivalenti, usa quei prezzi esatti in euro, imposta hasOffer = true se in promo e cita brevemente il prodotto trovato sul sito in offerDetails. Altrimenti stima un prezzo realistico in euro in base a insegna e quantità.
            4. Calcola estimatedTotalMinEuro e estimatedTotalMaxEuro come forchetta realistica del totale per i prodotti abbinati in quel negozio, e aggiungi estimatedCostNote in italiano (specificando se parte dei prezzi deriva dal sito ufficiale del negozio).
            5. Rispondi esclusivamente in italiano seguendo lo schema JSON richiesto.
            """.trimIndent()
        )
    }

    private fun createConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = storeMatchSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = createConfig(ThinkingLevel.LOW),
            systemInstruction = sharedSystemInstruction
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = createConfig(ThinkingLevel.MINIMAL),
            systemInstruction = sharedSystemInstruction
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    suspend fun matchItemsToNearbyStores(
        stores: List<NearbyPlace>,
        pendingItems: List<ShoppingItem>
    ): List<StoreProductGroup> {
        if (stores.isEmpty() || pendingItems.isEmpty()) return emptyList()

        val candidateStores = stores.take(100)
        val cacheKey = buildString {
            append(candidateStores.joinToString(",") { it.osmId })
            append("|")
            append(pendingItems.sortedBy { it.name.lowercase() }.joinToString(",") { "${it.name}:${it.quantity}${it.unit}" })
        }
        val now = System.currentTimeMillis()
        matchCache[cacheKey]?.let { cached ->
            if (now - cached.cachedAtMillis < MATCH_CACHE_TTL_MS) {
                return cached.groups
            }
        }

        // Automatically connect to store websites in parallel to fetch promo offers & base catalog prices
        val itemQueries = pendingItems.map { it.name.trim() }.filter { it.isNotBlank() }.distinct().take(4)
        val scrapedByDomain = runCatching {
            websiteScraper.fetchOffersForStores(candidateStores, itemQueries)
        }.getOrDefault(emptyMap())

        val groups = if (isFirebaseReady()) {
            val aiPriorityStores = candidateStores.take(15)
            val aiGroups = try {
                matchItemsViaFirebaseAi(aiPriorityStores, pendingItems, scrapedByDomain)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Firebase AI matching unavailable (${e.message}); using website-backed matcher", e)
                buildWebsiteBackedStoreGroups(aiPriorityStores, pendingItems, scrapedByDomain)
            }
            val aiMatchedIds = aiGroups.map { it.store.osmId }.toSet()
            val remainingStores = candidateStores.filter { it.osmId !in aiMatchedIds }
            val remainingGroups = if (remainingStores.isNotEmpty()) {
                buildWebsiteBackedStoreGroups(remainingStores, pendingItems, scrapedByDomain)
            } else {
                emptyList()
            }
            aiGroups + remainingGroups
        } else {
            Log.i(TAG, "Default FirebaseApp not initialized; using website-backed store matcher")
            buildWebsiteBackedStoreGroups(candidateStores, pendingItems, scrapedByDomain)
        }

        val sorted = groups.sortedWith(
            compareByDescending<StoreProductGroup> { it.matchedProducts.size }
                .thenByDescending { it.offersCount }
                .thenBy { it.store.distanceMeters }
        )
        matchCache[cacheKey] = CachedMatch(sorted, System.currentTimeMillis())
        return sorted
    }

    private suspend fun matchItemsViaFirebaseAi(
        candidateStores: List<NearbyPlace>,
        pendingItems: List<ShoppingItem>,
        scrapedByDomain: Map<String, StoreWebsiteSnapshot>
    ): List<StoreProductGroup> {
        val storesById = candidateStores.associateBy { it.osmId }
        val itemsByLower = pendingItems.associateBy { it.name.trim().lowercase(Locale.ROOT) }

        val promptJson = JSONObject().apply {
            put(
                "shoppingList",
                JSONArray().apply {
                    pendingItems.forEach { item ->
                        put(
                            JSONObject().apply {
                                put("name", item.name)
                                put("quantity", "${item.quantity} ${item.unit}")
                                put("category", item.category)
                                if (!item.note.isNullOrBlank()) put("note", item.note)
                            }
                        )
                    }
                }
            )
            put(
                "nearbyStores",
                JSONArray().apply {
                    candidateStores.forEach { store ->
                        val domainKey = StoreWebsiteResolver.resolveDomainKey(store)
                        val snap = scrapedByDomain[domainKey]
                        put(
                            JSONObject().apply {
                                put("osmId", store.osmId)
                                put("name", store.name)
                                put("brand", store.brand)
                                put("shopType", store.shopType)
                                put("shopTypeLabel", store.shopTypeLabel)
                                put("distanceMeters", store.distanceMeters)
                                val siteUrl = snap?.sourceUrl ?: StoreWebsiteResolver.resolvePrimaryWebsiteUrl(store)
                                if (!siteUrl.isNullOrBlank()) put("websiteUrl", siteUrl)
                                put("websiteConnected", snap?.connected == true)
                                if (snap != null && snap.offers.isNotEmpty()) {
                                    put(
                                        "websiteOffers",
                                        JSONArray().apply {
                                            snap.offers.take(12).forEach { offer ->
                                                put(
                                                    JSONObject().apply {
                                                        put("title", offer.productTitle)
                                                        put("price", offer.priceLabel)
                                                        offer.promoBadge?.let { put("badge", it) }
                                                    }
                                                )
                                            }
                                        }
                                    )
                                }
                                if (snap != null && snap.textSnippet.isNotBlank()) {
                                    put("websiteSnippet", snap.textSnippet.take(400))
                                }
                            }
                        )
                    }
                }
            )
        }

        val prompt = """
            Analizza la lista della spesa e abbina ogni articolo ai negozi vicini dove può essere acquistato, sfruttando i dati e i prezzi letti dai siti web dei negozi quando disponibili.
            Dati:
            $promptJson
        """.trimIndent()

        val jsonString = runWithFallback { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            buffer.toString()
        }

        val cleanedJson = jsonString.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (!cleanedJson.startsWith("{")) {
            throw IllegalStateException("Risposta non valida durante l'abbinamento prodotti e negozi.")
        }

        val root = JSONObject(cleanedJson)
        val matchesArray = root.optJSONArray("storeMatches") ?: JSONArray()
        val groups = mutableListOf<StoreProductGroup>()

        for (i in 0 until matchesArray.length()) {
            val matchObj = matchesArray.optJSONObject(i) ?: continue
            val osmId = matchObj.optString("osmId", "")
            val store = storesById[osmId] ?: continue
            val snap = scrapedByDomain[StoreWebsiteResolver.resolveDomainKey(store)]
            val storeSiteUrl = snap?.sourceUrl ?: store.websiteUrl ?: StoreWebsiteResolver.resolvePrimaryWebsiteUrl(store)
            val summaryNote = matchObj.optString("storeSummaryNote", "")
            val productsArr = matchObj.optJSONArray("products") ?: JSONArray()

            val matchedProducts = mutableListOf<StoreMatchedProduct>()
            val seenItemNames = mutableSetOf<String>()
            for (j in 0 until productsArr.length()) {
                val prodObj = productsArr.optJSONObject(j) ?: continue
                val itemName = prodObj.optString("itemName", "").trim()
                if (itemName.isEmpty() || !seenItemNames.add(itemName.lowercase())) continue
                val reqQty = prodObj.optString("requestedQuantity", "1 pz")
                val dept = prodObj.optString("department", store.shopTypeLabel)
                val scrapedOffer = findMatchingScrapedOffer(itemName, snap)
                val hasOffer = (scrapedOffer?.isPromoOffer == true) ||
                    (scrapedOffer == null && prodObj.optBoolean("hasOffer", false))
                val offerBadge = when {
                    scrapedOffer?.isPromoOffer == true -> scrapedOffer.promoBadge?.takeIf { it.isNotBlank() } ?: "Offerta"
                    scrapedOffer != null -> null
                    hasOffer -> prodObj.optString("offerBadge", "").takeIf { it.isNotBlank() && it != "null" } ?: "Offerta"
                    else -> null
                }
                val offerDetails = when {
                    scrapedOffer?.isPromoOffer == true -> scrapedOffer.productTitle
                    scrapedOffer != null -> "Prezzo base dal sito: ${scrapedOffer.productTitle}"
                    hasOffer -> prodObj.optString("offerDetails", "").takeIf { it.isNotBlank() && it != "null" }
                    else -> null
                }
                val estPrice = scrapedOffer?.priceEuro
                    ?: prodObj.optDouble("estimatedPriceEuro", Double.NaN)
                        .takeIf { !it.isNaN() && it > 0.0 && it < 5000.0 }
                    ?: itemsByLower[itemName.lowercase(Locale.ROOT)]?.let { estimateItemPriceEuro(it, store) }

                matchedProducts.add(
                    StoreMatchedProduct(
                        itemName = itemName,
                        requestedQuantity = reqQty,
                        department = dept,
                        hasOffer = hasOffer,
                        offerBadge = offerBadge,
                        offerDetails = offerDetails,
                        estimatedPriceEuro = estPrice,
                        sourceUrl = scrapedOffer?.sourceUrl ?: storeSiteUrl,
                        isVerifiedFromWebsite = scrapedOffer != null
                    )
                )
            }

            if (matchedProducts.isNotEmpty()) {
                val matchedLower = matchedProducts.map { it.itemName.lowercase() }.toSet()
                val missingNames = pendingItems
                    .filter { it.name.trim().lowercase() !in matchedLower }
                    .map { it.name }

                val rawMin = matchObj.optDouble("estimatedTotalMinEuro", Double.NaN)
                    .takeIf { !it.isNaN() && it > 0.0 }
                val rawMax = matchObj.optDouble("estimatedTotalMaxEuro", Double.NaN)
                    .takeIf { !it.isNaN() && it > 0.0 }
                val itemSum = matchedProducts.mapNotNull { it.estimatedPriceEuro }.sum()
                    .takeIf { it > 0.0 }
                val fallbackBaseline = estimateFallbackCost(store, matchedProducts.size)

                val minEuro = (rawMin ?: itemSum?.times(0.90) ?: fallbackBaseline.first)
                val maxEuro = (rawMax ?: itemSum?.times(1.12) ?: fallbackBaseline.second)
                    .coerceAtLeast(minEuro)
                val verifiedCount = matchedProducts.count { it.isVerifiedFromWebsite }
                val costNote = matchObj.optString("estimatedCostNote", "")
                    .takeIf { it.isNotBlank() && it != "null" }
                    ?: if (verifiedCount > 0) {
                        "Include $verifiedCount ${if (verifiedCount == 1) "prezzo rilevato" else "prezzi rilevati"} dal sito web"
                    } else {
                        "Stima indicativa per ${matchedProducts.size} ${if (matchedProducts.size == 1) "articolo" else "articoli"} presso ${store.brand}"
                    }

                groups.add(
                    StoreProductGroup(
                        store = store,
                        matchedProducts = matchedProducts,
                        missingItemNames = missingNames,
                        totalRequestedItems = pendingItems.size,
                        offersCount = matchedProducts.count { it.hasOffer },
                        storeSummaryNote = summaryNote,
                        estimatedCostMinEuro = minEuro,
                        estimatedCostMaxEuro = maxEuro,
                        estimatedCostNote = costNote,
                        websiteUrl = storeSiteUrl,
                        scrapedFromWebsite = snap?.connected == true
                    )
                )
            }
        }

        return if (groups.isNotEmpty()) groups else buildWebsiteBackedStoreGroups(candidateStores, pendingItems, scrapedByDomain)
    }

    internal fun buildWebsiteBackedStoreGroups(
        stores: List<NearbyPlace>,
        pendingItems: List<ShoppingItem>,
        scrapedByDomain: Map<String, StoreWebsiteSnapshot>
    ): List<StoreProductGroup> {
        return stores.mapNotNull { store ->
            val domainKey = StoreWebsiteResolver.resolveDomainKey(store)
            val snap = scrapedByDomain[domainKey]
            val storeSiteUrl = snap?.sourceUrl ?: store.websiteUrl ?: StoreWebsiteResolver.resolvePrimaryWebsiteUrl(store)

            val compatibleItems = pendingItems.filter { item -> isItemAvailableInStore(item, store) }
            if (compatibleItems.isEmpty()) return@mapNotNull null

            val matchedProducts = compatibleItems.map { item ->
                val scrapedOffer = findMatchingScrapedOffer(item.name, snap)
                val estimatedPrice = scrapedOffer?.priceEuro ?: estimateItemPriceEuro(item, store)
                val hasOffer = scrapedOffer?.isPromoOffer == true
                val details = when {
                    scrapedOffer == null -> null
                    scrapedOffer.isPromoOffer -> scrapedOffer.productTitle
                    else -> "Prezzo base dal sito: ${scrapedOffer.productTitle}"
                }
                StoreMatchedProduct(
                    itemName = item.name,
                    requestedQuantity = "${item.quantity} ${item.unit}",
                    department = item.category.ifBlank { store.shopTypeLabel },
                    hasOffer = hasOffer,
                    offerBadge = if (hasOffer) (scrapedOffer.promoBadge ?: "Dal sito") else null,
                    offerDetails = details,
                    estimatedPriceEuro = estimatedPrice,
                    sourceUrl = scrapedOffer?.sourceUrl ?: storeSiteUrl,
                    isVerifiedFromWebsite = scrapedOffer != null
                )
            }

            val matchedLower = matchedProducts.map { it.itemName.trim().lowercase(Locale.ROOT) }.toSet()
            val missingNames = pendingItems
                .filter { it.name.trim().lowercase(Locale.ROOT) !in matchedLower }
                .map { it.name }

            val itemSum = matchedProducts.mapNotNull { it.estimatedPriceEuro }.sum()
            val verifiedCount = matchedProducts.count { it.isVerifiedFromWebsite }
            val promoHits = matchedProducts.count { it.isVerifiedFromWebsite && it.hasOffer }
            val basePriceHits = matchedProducts.count { it.isVerifiedFromWebsite && !it.hasOffer }
            val minEuro = (itemSum * 0.92).coerceAtLeast(0.50)
            val maxEuro = (itemSum * 1.10).coerceAtLeast(minEuro)

            val summaryNote = when {
                snap?.connected == true && snap.offers.isNotEmpty() -> {
                    val webPromoCount = snap.offers.count { it.isPromoOffer }
                    val webBaseCount = snap.offers.count { !it.isPromoOffer }
                    "Sito online collegato: $webPromoCount offerte e $webBaseCount prezzi base rilevati."
                }
                snap?.connected == true && storeSiteUrl != null ->
                    "Collegato al sito ufficiale ($storeSiteUrl); prezzi stimati su listino ${store.brand}."
                storeSiteUrl != null ->
                    "Assortimento ${store.shopTypeLabel} • sito disponibile per verificare listino e volantino."
                else ->
                    "Assortimento ${store.shopTypeLabel} • stima indicativa su insegna ${store.brand}."
            }

            val costNote = when {
                promoHits > 0 && basePriceHits > 0 ->
                    "$promoHits in offerta e $basePriceHits prezzi base dal sito; altri stimati su ${store.brand}."
                promoHits > 0 ->
                    "$promoHits ${if (promoHits == 1) "articolo in offerta" else "articoli in offerta"} dal sito web; altri su ${store.brand}."
                basePriceHits > 0 ->
                    "$basePriceHits ${if (basePriceHits == 1) "prezzo base verificato" else "prezzi base verificati"} dal sito; altri su ${store.brand}."
                snap?.connected == true ->
                    "Sito consultato • stima basata su quantità e listino medio ${store.brand}."
                else ->
                    "Stima indicativa per ${matchedProducts.size} ${if (matchedProducts.size == 1) "articolo" else "articoli"} (${store.brand})."
            }

            StoreProductGroup(
                store = store,
                matchedProducts = matchedProducts,
                missingItemNames = missingNames,
                totalRequestedItems = pendingItems.size,
                offersCount = matchedProducts.count { it.hasOffer },
                storeSummaryNote = summaryNote,
                estimatedCostMinEuro = minEuro,
                estimatedCostMaxEuro = maxEuro,
                estimatedCostNote = costNote,
                websiteUrl = storeSiteUrl,
                scrapedFromWebsite = snap?.connected == true
            )
        }
    }

    private val livePromosSchema = Schema.obj(
        properties = mapOf(
            "promotions" to Schema.array(
                description = "Promozioni attive nei negozi vicini reali.",
                items = Schema.obj(
                    properties = mapOf(
                        "osmId" to Schema.string(description = "ID esatto osmId del negozio."),
                        "productTitle" to Schema.string(description = "Nome del prodotto o reparto in promozione (es. 'Olio Extra Vergine 1 L')."),
                        "category" to Schema.string(description = "Categoria breve: Ortofrutta, Latticini, Panetteria, Carne & Pesce, Dispensa, Bevande, Casa & Igiene."),
                        "promoBadge" to Schema.string(description = "Etichetta breve promozione: es. '-30%', '2x1', 'Sottocosto', 'Volantino'."),
                        "promoPriceLabel" to Schema.string(description = "Prezzo promozionale in euro, es. '€2,49'."),
                        "regularPriceLabel" to Schema.string(description = "Prezzo pieno indicativo barrato, es. '€3,59'", nullable = true),
                        "validityNote" to Schema.string(description = "Periodo di validità o fonte in italiano (es. 'Dal sito ufficiale' o 'Volantino attivo questa settimana')."),
                        "matchesShoppingList" to Schema.boolean(description = "True se il prodotto corrisponde o è molto affine a un articolo nella lista della spesa.")
                    ),
                    optionalProperties = listOf("regularPriceLabel")
                )
            )
        )
    )

    private val livePromosInstruction = content {
        text(
            """
            Sei un esperto di offerte e volantini della grande distribuzione italiana.
            Ricevi l'elenco dei negozi REALI trovati intorno all'utente (con eventuali offerte reali già estratte dai siti ufficiali in websiteOffers) e la lista della spesa corrente (se presente).
            Genera una panoramica delle promozioni attive in questi negozi vicini:
            1. Dai priorità assoluta alle offerte reali presenti in websiteOffers e ai prodotti nella lista della spesa (marcando matchesShoppingList = true).
            2. Abbina ogni promozione a un osmId reale ricevuto in input (2-3 offerte per i negozi più rilevanti, max 20 promozioni totali).
            3. Usa prezzi e formule promozionali coerenti con il sito del negozio o con la stagione corrente e l'insegna.
            4. Rispondi esclusivamente in italiano seguendo lo schema JSON richiesto.
            """.trimIndent()
        )
    }

    private fun createPromosConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = livePromosSchema
        maxOutputTokens = 6144
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val livePromosPrimaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = createPromosConfig(ThinkingLevel.LOW),
            systemInstruction = livePromosInstruction
        )
    }

    private val livePromosFallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = createPromosConfig(ThinkingLevel.MINIMAL),
            systemInstruction = livePromosInstruction
        )
    }

    suspend fun fetchLiveNearbyPromotions(
        locationLabel: String,
        stores: List<NearbyPlace>,
        pendingItems: List<ShoppingItem>
    ): List<LiveStorePromotion> {
        if (stores.isEmpty()) return emptyList()

        val candidateStores = stores.take(24)
        val todayTag = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val cacheKey = buildString {
            append(todayTag)
            append("|")
            append(candidateStores.joinToString(",") { it.osmId })
            append("|")
            append(pendingItems.sortedBy { it.name.lowercase() }.joinToString(",") { it.name.lowercase() })
        }
        val now = System.currentTimeMillis()
        promosCache[cacheKey]?.let { cached ->
            if (now - cached.cachedAtMillis < PROMOS_CACHE_TTL_MS) {
                return cached.promos
            }
        }

        // Automatically connect to each store's website to extract real offers & base catalog prices
        val itemQueries = pendingItems.map { it.name.trim() }.filter { it.isNotBlank() }.distinct().take(4)
        val scrapedByDomain = runCatching {
            websiteScraper.fetchOffersForStores(candidateStores, itemQueries)
        }.getOrDefault(emptyMap())

        val directWebsitePromos = buildDirectWebsitePromotions(candidateStores, pendingItems, scrapedByDomain)

        val mergedPromos = if (isFirebaseReady()) {
            val aiPromos = try {
                fetchPromosViaFirebaseAi(todayTag, locationLabel, candidateStores, pendingItems, scrapedByDomain)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Firebase AI promos unavailable (${e.message}); using website offers", e)
                emptyList()
            }
            mergePromotions(directWebsitePromos, aiPromos, candidateStores)
        } else {
            Log.i(TAG, "Default FirebaseApp not initialized; returning direct website promotions")
            mergePromotions(directWebsitePromos, emptyList(), candidateStores)
        }

        val sorted = mergedPromos.sortedWith(
            compareByDescending<LiveStorePromotion> { it.isFromStoreWebsite && it.matchesShoppingList }
                .thenByDescending { it.matchesShoppingList }
                .thenByDescending { it.isFromStoreWebsite }
                .thenBy { it.store.distanceMeters }
        )
        promosCache[cacheKey] = CachedPromos(sorted, System.currentTimeMillis())
        return sorted
    }

    private suspend fun fetchPromosViaFirebaseAi(
        todayTag: String,
        locationLabel: String,
        candidateStores: List<NearbyPlace>,
        pendingItems: List<ShoppingItem>,
        scrapedByDomain: Map<String, StoreWebsiteSnapshot>
    ): List<LiveStorePromotion> {
        val storesById = candidateStores.associateBy { it.osmId }
        val payload = JSONObject().apply {
            put("date", todayTag)
            put("area", locationLabel)
            put("shoppingListItems", JSONArray(pendingItems.map { "${it.name} (${it.quantity} ${it.unit})" }))
            put(
                "nearbyStores",
                JSONArray().apply {
                    candidateStores.forEach { store ->
                        val snap = scrapedByDomain[StoreWebsiteResolver.resolveDomainKey(store)]
                        put(
                            JSONObject().apply {
                                put("osmId", store.osmId)
                                put("name", store.name)
                                put("brand", store.brand)
                                put("shopType", store.shopType)
                                put("shopTypeLabel", store.shopTypeLabel)
                                put("distanceMeters", store.distanceMeters)
                                val siteUrl = snap?.sourceUrl ?: StoreWebsiteResolver.resolvePrimaryWebsiteUrl(store)
                                if (!siteUrl.isNullOrBlank()) put("websiteUrl", siteUrl)
                                if (snap != null && snap.offers.isNotEmpty()) {
                                    put(
                                        "websiteOffers",
                                        JSONArray().apply {
                                            snap.offers.take(10).forEach { offer ->
                                                put(
                                                    JSONObject().apply {
                                                        put("title", offer.productTitle)
                                                        put("price", offer.priceLabel)
                                                        offer.promoBadge?.let { put("badge", it) }
                                                    }
                                                )
                                            }
                                        }
                                    )
                                }
                                if (snap != null && snap.textSnippet.isNotBlank()) {
                                    put("websiteSnippet", snap.textSnippet.take(350))
                                }
                            }
                        )
                    }
                }
            )
        }

        val prompt = """
            Elenca le promozioni attive in corso oggi ($todayTag) nei negozi vicini indicati, dando priorità ai prezzi e offerte estratti dai siti web ufficiali.
            Dati:
            $payload
        """.trimIndent()

        val jsonString = try {
            withTimeout(PRIMARY_TIMEOUT_MS) {
                val buf = StringBuilder()
                livePromosPrimaryModel.generateContentStream(prompt).collect { chunk ->
                    chunk.text?.let { buf.append(it) }
                }
                buf.toString()
            }
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                withTimeout(FALLBACK_TIMEOUT_MS) {
                    val buf = StringBuilder()
                    livePromosFallbackModel.generateContentStream(prompt).collect { chunk ->
                        chunk.text?.let { buf.append(it) }
                    }
                    buf.toString()
                }
            } else {
                throw e
            }
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            withTimeout(FALLBACK_TIMEOUT_MS) {
                val buf = StringBuilder()
                livePromosFallbackModel.generateContentStream(prompt).collect { chunk ->
                    chunk.text?.let { buf.append(it) }
                }
                buf.toString()
            }
        }

        val cleaned = jsonString.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (!cleaned.startsWith("{")) return emptyList()

        val root = JSONObject(cleaned)
        val arr = root.optJSONArray("promotions") ?: JSONArray()
        val listLower = pendingItems.map { it.name.trim().lowercase() }
        val parsed = mutableListOf<LiveStorePromotion>()

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val osmId = obj.optString("osmId", "")
            val store = storesById[osmId] ?: continue
            val productTitle = obj.optString("productTitle", "").trim()
            if (productTitle.isEmpty()) continue
            val snap = scrapedByDomain[StoreWebsiteResolver.resolveDomainKey(store)]
            val siteUrl = snap?.sourceUrl ?: store.websiteUrl ?: StoreWebsiteResolver.resolvePrimaryWebsiteUrl(store)
            val category = obj.optString("category", "Dispensa").trim().ifBlank { "Dispensa" }
            val promoBadge = obj.optString("promoBadge", "Volantino").trim().ifBlank { "Offerta" }
            val promoPrice = obj.optString("promoPriceLabel", "").trim().ifBlank { "Offerta" }
            val regularPrice = obj.optString("regularPriceLabel", "").takeIf { it.isNotBlank() && it != "null" }
            val validity = obj.optString("validityNote", "Promozione attiva questa settimana").trim()
                .ifBlank { "Promozione attiva questa settimana" }
            val aiMatches = obj.optBoolean("matchesShoppingList", false)
            val heuristicMatch = listLower.any { matchesQueryTokens(it, productTitle) }

            parsed.add(
                LiveStorePromotion(
                    id = "${store.osmId}_ai_promo_$i",
                    store = store,
                    productTitle = productTitle,
                    category = category,
                    promoBadge = promoBadge,
                    promoPriceLabel = promoPrice,
                    regularPriceLabel = regularPrice,
                    validityNote = validity,
                    matchesShoppingList = aiMatches || heuristicMatch,
                    sourceUrl = siteUrl,
                    isFromStoreWebsite = false
                )
            )
        }
        return parsed
    }

    internal fun buildDirectWebsitePromotions(
        stores: List<NearbyPlace>,
        pendingItems: List<ShoppingItem>,
        scrapedByDomain: Map<String, StoreWebsiteSnapshot>
    ): List<LiveStorePromotion> {
        val listLower = pendingItems.map { it.name.trim().lowercase(Locale.ROOT) }.filter { it.isNotBlank() }
        val directPromos = mutableListOf<LiveStorePromotion>()
        val usedDomainOffers = mutableSetOf<String>()

        for (store in stores) {
            val domainKey = StoreWebsiteResolver.resolveDomainKey(store)
            val snap = scrapedByDomain[domainKey] ?: continue
            if (!snap.connected || snap.offers.isEmpty()) continue
            if (!usedDomainOffers.add(domainKey)) continue

            // Prioritize promo offers matching the user's shopping list first
            val promoCandidates = snap.offers.filter { it.isPromoOffer }
                .ifEmpty { snap.offers }
            val orderedOffers = promoCandidates.sortedByDescending { offer ->
                listLower.any { itemQuery -> matchesQueryTokens(itemQuery, offer.productTitle) }
            }.take(4)

            orderedOffers.forEachIndexed { idx, offer ->
                val matchesList = listLower.any { itemQuery -> matchesQueryTokens(itemQuery, offer.productTitle) }
                directPromos.add(
                    LiveStorePromotion(
                        id = "${store.osmId}_web_$idx",
                        store = store,
                        productTitle = offer.productTitle,
                        category = inferCategoryFromTitle(offer.productTitle),
                        promoBadge = offer.promoBadge?.takeIf { it.isNotBlank() } ?: "Sito",
                        promoPriceLabel = offer.priceLabel,
                        regularPriceLabel = offer.regularPriceLabel,
                        validityNote = "Rilevato automaticamente dal sito ufficiale",
                        matchesShoppingList = matchesList,
                        sourceUrl = offer.sourceUrl,
                        isFromStoreWebsite = true
                    )
                )
            }
        }
        return directPromos
    }

    private fun mergePromotions(
        directWebsitePromos: List<LiveStorePromotion>,
        aiPromos: List<LiveStorePromotion>,
        stores: List<NearbyPlace>
    ): List<LiveStorePromotion> {
        val merged = mutableListOf<LiveStorePromotion>()
        val seenKeys = mutableSetOf<String>()

        (directWebsitePromos + aiPromos).forEach { promo ->
            val key = "${promo.store.osmId}_${promo.productTitle.lowercase(Locale.ROOT)}"
            if (seenKeys.add(key) && merged.size < 24) {
                merged.add(promo)
            }
        }

        // If store websites were JS-rendered and Gemini wasn't initialized, provide direct portal links per store
        if (merged.isEmpty()) {
            val seenBrands = mutableSetOf<String>()
            stores.take(8).forEachIndexed { idx, store ->
                val siteUrl = store.websiteUrl ?: StoreWebsiteResolver.resolvePrimaryWebsiteUrl(store)
                if (siteUrl != null && seenBrands.add(StoreWebsiteResolver.resolveDomainKey(store))) {
                    merged.add(
                        LiveStorePromotion(
                            id = "${store.osmId}_portal_$idx",
                            store = store,
                            productTitle = "Volantino e offerte online ${store.brand}",
                            category = "Dispensa",
                            promoBadge = "Volantino",
                            promoPriceLabel = "Online",
                            regularPriceLabel = null,
                            validityNote = "Apri il sito ufficiale per sfogliare i prezzi dinamici",
                            matchesShoppingList = false,
                            sourceUrl = siteUrl,
                            isFromStoreWebsite = true
                        )
                    )
                }
            }
        }
        return merged
    }

    private fun findMatchingScrapedOffer(
        itemName: String,
        snapshot: StoreWebsiteSnapshot?
    ): ScrapedWebsiteOffer? {
        if (snapshot == null || !snapshot.connected || snapshot.offers.isEmpty()) return null
        val query = itemName.trim().lowercase(Locale.ROOT)
        val matching = snapshot.offers.filter { offer ->
            matchesQueryTokens(query, offer.productTitle)
        }
        if (matching.isEmpty()) return null
        return matching.sortedWith(
            compareByDescending<ScrapedWebsiteOffer> { it.isPromoOffer }
                .thenBy { it.priceEuro ?: Double.MAX_VALUE }
        ).firstOrNull()
    }

    private fun normalizeItalianText(input: String): String =
        input.lowercase(Locale.ROOT)
            .replace("à", "a")
            .replace("è", "e")
            .replace("é", "e")
            .replace("ì", "i")
            .replace("ò", "o")
            .replace("ù", "u")

    private fun stemItalianToken(token: String): String {
        val clean = normalizeItalianText(token).replace(Regex("[^a-z0-9]"), "")
        return if (clean.length >= 4 && clean.last() in "aeio") clean.dropLast(1) else clean
    }

    private fun matchesQueryTokens(itemNameLower: String, productTitle: String): Boolean {
        val normalizedQuery = normalizeItalianText(itemNameLower).trim()
        val normalizedTitle = normalizeItalianText(productTitle)
        if (normalizedQuery.length >= 3 && normalizedQuery in normalizedTitle) return true

        val queryStems = normalizedQuery
            .split(Regex("[\\s,./-]+"))
            .map(::stemItalianToken)
            .filter { it.length >= 3 && it !in STOP_WORDS }
        if (queryStems.isEmpty()) return false

        val titleStems = normalizedTitle
            .split(Regex("[\\s,./-]+"))
            .map(::stemItalianToken)
            .filter { it.length >= 3 }

        fun matchesStem(stem: String): Boolean =
            stem in normalizedTitle || titleStems.any { tStem ->
                tStem == stem ||
                    (stem.length >= 4 && (tStem.startsWith(stem) || stem.startsWith(tStem)))
            }

        return queryStems.all(::matchesStem) ||
            (queryStems.size >= 2 && queryStems.count(::matchesStem) >= 2)
    }

    private fun isItemAvailableInStore(item: ShoppingItem, store: NearbyPlace): Boolean {
        val type = store.shopType.lowercase(Locale.ROOT)
        val cat = GroceryCategory.fromRaw(item.category)
        val nameLower = item.name.lowercase(Locale.ROOT)
        return when (type) {
            "supermarket", "hypermarket", "mall", "department_store", "wholesale", "discount", "general", "variety_store", "marketplace" -> true
            "convenience", "organic" -> cat != GroceryCategory.CASA_IGIENE || "sapone" in nameLower || "carta" in nameLower
            "bakery" -> cat == GroceryCategory.PANETTERIA ||
                listOf("pane", "farina", "focaccia", "pizza", "brioche", "biscott", "grissin", "lievito")
                    .any { it in nameLower }
            "greengrocer", "farm" -> cat == GroceryCategory.ORTOFRUTTA ||
                listOf("mel", "per", "banan", "pomodor", "insalat", "patat", "cipoll", "carot", "zucchin", "aranc", "limon", "frutt", "verdur")
                    .any { it in nameLower }
            "butcher", "deli" -> cat == GroceryCategory.CARNE_PESCE ||
                listOf("pollo", "manzo", "maiale", "carne", "prosciutto", "salame", "bresaola", "tacchino", "salsicc")
                    .any { it in nameLower }
            "seafood" -> listOf("pesce", "salmone", "tonno", "merluzzo", "gamber", "cozze", "vongole", "orata", "branzino")
                .any { it in nameLower }
            "cheese", "dairy" -> cat == GroceryCategory.LATTICINI ||
                listOf("latte", "formagg", "mozzarell", "parmigian", "yogurt", "burro", "uova", "ricotta")
                    .any { it in nameLower }
            "chemist" -> cat == GroceryCategory.CASA_IGIENE ||
                listOf("detersiv", "sapone", "shampoo", "carta", "dentifric", "spugna", "candeggina", "ammorbidente")
                    .any { it in nameLower }
            "beverages" -> cat == GroceryCategory.BEVANDE ||
                listOf("acqua", "vino", "birra", "succo", "bibit", "spremuta", "caffè", "thè")
                    .any { it in nameLower }
            else -> true
        }
    }

    private fun chainPriceFactor(store: NearbyPlace): Double {
        val brandLower = "${store.brand} ${store.name}".lowercase(Locale.ROOT)
        return when {
            "eurospin" in brandLower || "aldi" in brandLower -> 0.78
            "lidl" in brandLower || "dpiù" in brandLower || "dpiu" in brandLower ||
                "d-più" in brandLower || "in's" in brandLower || "ins mercato" in brandLower -> 0.81
            Regex("\\bmd\\b").containsMatchIn(brandLower) || "penny" in brandLower ||
                "todis" in brandLower || "ekom" in brandLower -> 0.85
            "esselunga" in brandLower || "iperal" in brandLower ||
                "famila" in brandLower || "galassia" in brandLower -> 0.92
            "iper" in brandLower || "bennet" in brandLower ||
                "tigros" in brandLower || "gigante" in brandLower -> 0.95
            "coop" in brandLower || "conad" in brandLower ||
                "despar" in brandLower || "eurospar" in brandLower ||
                "interspar" in brandLower || "gulliver" in brandLower -> 1.00
            "unes" in brandLower || Regex("\\bu2\\b").containsMatchIn(brandLower) ||
                "basko" in brandLower || "oasi" in brandLower || "tigre" in brandLower ||
                "sigma" in brandLower || "decò" in brandLower || "deco" in brandLower -> 1.03
            "carrefour" in brandLower || "pam" in brandLower ||
                "panorama" in brandLower || "crai" in brandLower -> 1.06
            "naturasi" in brandLower || "natura sì" in brandLower -> 1.24
            store.shopType in setOf("butcher", "seafood", "bakery", "greengrocer") -> 1.14
            store.shopType == "convenience" -> 1.10
            else -> {
                val hashOffset = ((store.brand.ifBlank { store.name }.hashCode() and 0x7FFFFFFF) % 9) - 4
                (1.00 + hashOffset * 0.015).coerceIn(0.94, 1.07)
            }
        }
    }

    private fun estimateBaseUnitPriceEuro(item: ShoppingItem): Double {
        val nameLower = normalizeItalianText(item.name)
        return when {
            "olio" in nameLower && ("semi" in nameLower || "girasole" in nameLower) -> 2.55
            "olio" in nameLower -> 7.90
            "caffe" in nameLower -> 4.65
            "parmigian" in nameLower || "grana" in nameLower -> 4.90
            "salmone" in nameLower -> 5.90
            "pesce" in nameLower || "orata" in nameLower || "branzino" in nameLower || "gamber" in nameLower -> 6.40
            "manzo" in nameLower || "bistecc" in nameLower || "vitello" in nameLower -> 6.80
            "prosciutto" in nameLower || "bresaola" in nameLower -> 3.80
            "pollo" in nameLower || "tacchino" in nameLower -> 4.40
            "tonno" in nameLower -> 3.45
            "detersiv" in nameLower -> 4.25
            "ammorbidente" in nameLower -> 3.15
            "carta" in nameLower || "scottex" in nameLower -> 3.60
            "shampoo" in nameLower || "bagnoschiuma" in nameLower -> 2.75
            "vino" in nameLower -> 4.80
            "acqua" in nameLower -> 0.55
            "birra" in nameLower -> 1.65
            "succo" in nameLower || "spremuta" in nameLower -> 1.95
            "latte" in nameLower -> 1.45
            "uova" in nameLower -> 2.35
            "burro" in nameLower -> 2.45
            "mozzarell" in nameLower -> 1.85
            "yogurt" in nameLower -> 1.75
            "pane" in nameLower -> 2.35
            "farina" in nameLower -> 1.05
            "zucchero" in nameLower -> 1.35
            "pasta" in nameLower -> 1.15
            "riso" in nameLower -> 2.30
            "passata" in nameLower || "polpa" in nameLower -> 1.25
            "biscott" in nameLower || "fette" in nameLower -> 2.20
            "pomodor" in nameLower -> 2.45
            "patat" in nameLower -> 1.65
            "insalat" in nameLower -> 1.45
            "mel" in nameLower || "per" in nameLower || "banan" in nameLower || "aranc" in nameLower -> 1.95
            else -> when (GroceryCategory.fromRaw(item.category)) {
                GroceryCategory.CARNE_PESCE -> 5.40
                GroceryCategory.CASA_IGIENE -> 3.30
                GroceryCategory.LATTICINI -> 2.30
                GroceryCategory.ORTOFRUTTA -> 2.10
                GroceryCategory.PANETTERIA -> 2.15
                GroceryCategory.BEVANDE -> 1.85
                GroceryCategory.DISPENSA -> 2.05
                GroceryCategory.ALTRO -> 2.45
            }
        }
    }

    private fun estimateItemPriceEuro(item: ShoppingItem, store: NearbyPlace): Double {
        val baseUnitPrice = estimateBaseUnitPriceEuro(item)
        val brandFactor = chainPriceFactor(store)
        val qtyMultiplier = when (item.unit.lowercase(Locale.ROOT)) {
            "g", "ml" -> (item.quantity.coerceAtLeast(100L) / 500.0).coerceIn(0.5, 4.0)
            else -> item.quantity.coerceIn(1L, 8L).toDouble()
        }
        val raw = baseUnitPrice * brandFactor * qtyMultiplier
        return (Math.round(raw * 100.0) / 100.0).coerceIn(0.45, 120.0)
    }

    private fun inferCategoryFromTitle(title: String): String {
        val lower = title.lowercase(Locale.ROOT)
        return when {
            listOf("latte", "yogurt", "mozzarell", "parmigian", "formagg", "uova", "burro").any { it in lower } ->
                GroceryCategory.LATTICINI.label
            listOf("mel", "per", "pomodor", "banan", "insalat", "patat", "aranc", "fragol", "zucchin").any { it in lower } ->
                GroceryCategory.ORTOFRUTTA.label
            listOf("pane", "focaccia", "croissant", "brioche", "farina", "fette biscottate").any { it in lower } ->
                GroceryCategory.PANETTERIA.label
            listOf("pollo", "manzo", "prosciutto", "salame", "pesce", "salmone", "tonno", "bresaola").any { it in lower } ->
                GroceryCategory.CARNE_PESCE.label
            listOf("acqua", "vino", "birra", "succo", "caffè", "thè", "bibit").any { it in lower } ->
                GroceryCategory.BEVANDE.label
            listOf("detersiv", "carta", "sapone", "shampoo", "ammorbidente").any { it in lower } ->
                GroceryCategory.CASA_IGIENE.label
            else -> GroceryCategory.DISPENSA.label
        }
    }

    private fun estimateFallbackCost(store: NearbyPlace, itemCount: Int): Pair<Double, Double> {
        val factor = chainPriceFactor(store)
        val unitBase = when {
            store.shopType in setOf("butcher", "seafood") -> 5.20 * factor
            store.shopType in setOf("bakery", "greengrocer") -> 2.30 * factor
            else -> 2.65 * factor
        }
        val mid = (itemCount.coerceAtLeast(1) * unitBase)
        return (mid * 0.88) to (mid * 1.15)
    }
}
