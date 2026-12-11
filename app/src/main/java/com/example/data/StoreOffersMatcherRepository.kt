package com.example.data

import android.util.Log
import com.example.model.LiveStorePromotion
import com.example.model.NearbyPlace
import com.example.model.ShoppingItem
import com.example.model.StoreMatchedProduct
import com.example.model.StoreProductGroup
import com.google.firebase.Firebase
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
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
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

class StoreOffersMatcherRepository {

    private data class CachedMatch(val groups: List<StoreProductGroup>, val cachedAtMillis: Long)
    private data class CachedPromos(val promos: List<LiveStorePromotion>, val cachedAtMillis: Long)
    private val matchCache = ConcurrentHashMap<String, CachedMatch>()
    private val promosCache = ConcurrentHashMap<String, CachedPromos>()

    private val storeMatchSchema = Schema.obj(
        properties = mapOf(
            "storeMatches" to Schema.array(
                description = "Elenco dei negozi vicini con i prodotti disponibili della lista e stima indicativa della spesa.",
                items = Schema.obj(
                    properties = mapOf(
                        "osmId" to Schema.string(description = "ID esatto osmId del negozio ricevuto in input."),
                        "storeSummaryNote" to Schema.string(description = "Breve nota utile su assortimento o convenienza del negozio in italiano."),
                        "estimatedTotalMinEuro" to Schema.double(description = "Stima minima realistica del costo totale in euro per gli articoli abbinati in questo negozio.", nullable = true),
                        "estimatedTotalMaxEuro" to Schema.double(description = "Stima massima realistica del costo totale in euro per gli articoli abbinati in questo negozio.", nullable = true),
                        "estimatedCostNote" to Schema.string(description = "Breve nota in italiano sulla fascia di prezzo del negozio (es. 'Fascia discount, prezzi indicativi').", nullable = true),
                        "products" to Schema.array(
                            description = "Prodotti della lista della spesa reperibili in questo negozio.",
                            items = Schema.obj(
                                properties = mapOf(
                                    "itemName" to Schema.string(description = "Nome esatto dell'articolo dalla lista."),
                                    "requestedQuantity" to Schema.string(description = "Quantità e unità richieste, es. '2 L'."),
                                    "department" to Schema.string(description = "Reparto del negozio dove trovarlo."),
                                    "estimatedPriceEuro" to Schema.double(description = "Prezzo indicativo stimato in euro per la quantità richiesta.", nullable = true),
                                    "hasOffer" to Schema.boolean(description = "True se è presente un'offerta o promozione tipica/stagionale probabile per questa insegna."),
                                    "offerBadge" to Schema.string(description = "Etichetta breve offerta, es. '-20%', '2x1', 'Volantino'", nullable = true),
                                    "offerDetails" to Schema.string(description = "Descrizione sintetica dell'eventuale offerta o consiglio risparmio.", nullable = true)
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
            Ricevi una lista reale di negozi trovati tramite OpenStreetMap nelle vicinanze (con osmId, nome, insegna, tipologia shopType) e l'elenco degli articoli diversi da acquistare dalla lista della spesa familiare.
            Il tuo obiettivo è aiutare l'utente a capire QUANTI ARTICOLI DIVERSI DELLA LISTA può comprare in ciascun negozio per fare meno fermate e viaggi più efficienti, oltre a fornire una STIMA INDICATIVA DEL COSTO in euro in base all'insegna e alle quantità richieste.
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
            3. Stima un prezzo realistico in euro (estimatedPriceEuro) per ogni articolo nella quantità richiesta (es. 2 L di latte ~2,40-3,20€, 1 kg pasta ~1,20-1,80€) tenendo conto del posizionamento dell'insegna (discount come Lidl/Eurospin/Aldi/MD/Penny leggermente più bassi; supermercati medi come Esselunga/Coop/Conad/Carrefour; negozi specializzati o express leggermente più alti) e delle eventuali offerte.
            4. Calcola estimatedTotalMinEuro e estimatedTotalMaxEuro come forchetta realistica del totale per i prodotti abbinati in quel negozio (coerente con la somma dei prodotti, es. +/- 10-15%), e aggiungi estimatedCostNote in italiano chiarendo che è una stima indicativa.
            5. Segnala offerte plausibili/ricorrenti di volantino o convenienza stagionale per le insegne note (marcando hasOffer = true solo dove ha senso una promo, indicando chiaramente che sono promozioni indicative da verificare in negozio).
            6. Rispondi esclusivamente in italiano seguendo lo schema JSON richiesto.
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

        val candidateStores = stores.take(15)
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
        val storesById = candidateStores.associateBy { it.osmId }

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
                        put(
                            JSONObject().apply {
                                put("osmId", store.osmId)
                                put("name", store.name)
                                put("brand", store.brand)
                                put("shopType", store.shopType)
                                put("shopTypeLabel", store.shopTypeLabel)
                                put("distanceMeters", store.distanceMeters)
                            }
                        )
                    }
                }
            )
        }

        val prompt = """
            Analizza la lista della spesa e abbina ogni articolo ai negozi vicini dove può essere acquistato.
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
                val hasOffer = prodObj.optBoolean("hasOffer", false)
                val offerBadge = prodObj.optString("offerBadge", "").takeIf { it.isNotBlank() && it != "null" }
                val offerDetails = prodObj.optString("offerDetails", "").takeIf { it.isNotBlank() && it != "null" }
                val estPrice = prodObj.optDouble("estimatedPriceEuro", Double.NaN)
                    .takeIf { !it.isNaN() && it > 0.0 && it < 5000.0 }
                matchedProducts.add(
                    StoreMatchedProduct(
                        itemName = itemName,
                        requestedQuantity = reqQty,
                        department = dept,
                        hasOffer = hasOffer,
                        offerBadge = if (hasOffer) (offerBadge ?: "Offerta") else null,
                        offerDetails = if (hasOffer) offerDetails else null,
                        estimatedPriceEuro = estPrice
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
                val costNote = matchObj.optString("estimatedCostNote", "")
                    .takeIf { it.isNotBlank() && it != "null" }
                    ?: "Stima indicativa per ${matchedProducts.size} ${if (matchedProducts.size == 1) "articolo" else "articoli"} presso ${store.brand}"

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
                        estimatedCostNote = costNote
                    )
                )
            }
        }

        val sorted = groups.sortedWith(
            compareByDescending<StoreProductGroup> { it.matchedProducts.size }
                .thenByDescending { it.offersCount }
                .thenBy { it.store.distanceMeters }
        )
        matchCache[cacheKey] = CachedMatch(sorted, System.currentTimeMillis())
        return sorted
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
                        "promoPriceLabel" to Schema.string(description = "Prezzo promozionale indicativo in euro, es. '€2,49'."),
                        "regularPriceLabel" to Schema.string(description = "Prezzo pieno indicativo barrato, es. '€3,59'", nullable = true),
                        "validityNote" to Schema.string(description = "Periodo di validità indicativo in italiano (es. 'Volantino attivo questa settimana')."),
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
            Ricevi l'elenco dei negozi REALI trovati intorno all'utente (osmId, nome, insegna, tipologia shopType) e la lista della spesa corrente (se presente).
            Genera una panoramica realistica delle promozioni di volantino e offerte stagionali attive ADESSO in questi negozi vicini:
            1. Abbina ogni promozione a un osmId reale ricevuto in input (coprendo i principali supermercati, discount e negozi alimentari della zona, 2-3 offerte per i negozi più rilevanti, max 20 promozioni totali).
            2. Usa prezzi e formule promozionali coerenti con la stagione corrente e con l'insegna (es. Lidl/Eurospin/Aldi/MD/Penny su offerte settimanali e sottocosto; Esselunga/Coop/Conad/Carrefour su Fìdaty/Sociocoop/Volantino; negozi locali su prodotti freschi).
            3. Dai priorità ai prodotti presenti nella lista della spesa (marcando matchesShoppingList = true) e aggiungi anche altre offerte di punta della settimana molto convenienti.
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

        val candidateStores = stores.take(12)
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

        val storesById = candidateStores.associateBy { it.osmId }
        val payload = JSONObject().apply {
            put("date", todayTag)
            put("area", locationLabel)
            put("shoppingListItems", JSONArray(pendingItems.map { "${it.name} (${it.quantity} ${it.unit})" }))
            put(
                "nearbyStores",
                JSONArray().apply {
                    candidateStores.forEach { store ->
                        put(
                            JSONObject().apply {
                                put("osmId", store.osmId)
                                put("name", store.name)
                                put("brand", store.brand)
                                put("shopType", store.shopType)
                                put("shopTypeLabel", store.shopTypeLabel)
                                put("distanceMeters", store.distanceMeters)
                            }
                        )
                    }
                }
            )
        }

        val prompt = """
            Elenca le promozioni attive in corso oggi ($todayTag) nei negozi vicini indicati.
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
        if (!cleaned.startsWith("{")) {
            throw IllegalStateException("Risposta offerte non valida.")
        }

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
            val category = obj.optString("category", "Dispensa").trim().ifBlank { "Dispensa" }
            val promoBadge = obj.optString("promoBadge", "Volantino").trim().ifBlank { "Offerta" }
            val promoPrice = obj.optString("promoPriceLabel", "").trim().ifBlank { "Offerta" }
            val regularPrice = obj.optString("regularPriceLabel", "").takeIf { it.isNotBlank() && it != "null" }
            val validity = obj.optString("validityNote", "Promozione attiva questa settimana").trim()
                .ifBlank { "Promozione attiva questa settimana" }
            val aiMatches = obj.optBoolean("matchesShoppingList", false)
            val heuristicMatch = listLower.any { it in productTitle.lowercase() || productTitle.lowercase() in it }

            parsed.add(
                LiveStorePromotion(
                    id = "${store.osmId}_promo_$i",
                    store = store,
                    productTitle = productTitle,
                    category = category,
                    promoBadge = promoBadge,
                    promoPriceLabel = promoPrice,
                    regularPriceLabel = regularPrice,
                    validityNote = validity,
                    matchesShoppingList = aiMatches || heuristicMatch
                )
            )
        }

        val sorted = parsed.sortedWith(
            compareByDescending<LiveStorePromotion> { it.matchesShoppingList }
                .thenBy { it.store.distanceMeters }
        )
        promosCache[cacheKey] = CachedPromos(sorted, System.currentTimeMillis())
        return sorted
    }

    private fun estimateFallbackCost(store: NearbyPlace, itemCount: Int): Pair<Double, Double> {
        val brandLower = "${store.brand} ${store.name}".lowercase(Locale.ROOT)
        val unitBase = when {
            "lidl" in brandLower || "eurospin" in brandLower || "aldi" in brandLower ||
                "md" in brandLower || "penny" in brandLower || "todis" in brandLower -> 2.15
            store.shopType in setOf("bakery", "greengrocer") -> 2.60
            store.shopType in setOf("butcher", "seafood") -> 5.80
            else -> 2.85
        }
        val mid = (itemCount.coerceAtLeast(1) * unitBase)
        return (mid * 0.88) to (mid * 1.15)
    }
}
