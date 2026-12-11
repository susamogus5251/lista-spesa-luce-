package com.example.data

import android.util.Log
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
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "StoreOffersMatcher"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MATCH_CACHE_TTL_MS = 10 * 60 * 1000L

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
    private val matchCache = ConcurrentHashMap<String, CachedMatch>()

    private val storeMatchSchema = Schema.obj(
        properties = mapOf(
            "storeMatches" to Schema.array(
                description = "Elenco dei negozi vicini con i prodotti disponibili della lista.",
                items = Schema.obj(
                    properties = mapOf(
                        "osmId" to Schema.string(description = "ID esatto osmId del negozio ricevuto in input."),
                        "storeSummaryNote" to Schema.string(description = "Breve nota utile su assortimento o convenienza del negozio in italiano."),
                        "products" to Schema.array(
                            description = "Prodotti della lista della spesa reperibili in questo negozio.",
                            items = Schema.obj(
                                properties = mapOf(
                                    "itemName" to Schema.string(description = "Nome esatto dell'articolo dalla lista."),
                                    "requestedQuantity" to Schema.string(description = "Quantità e unità richieste, es. '2 L'."),
                                    "department" to Schema.string(description = "Reparto del negozio dove trovarlo."),
                                    "hasOffer" to Schema.boolean(description = "True se è presente un'offerta o promozione tipica/stagionale probabile per questa insegna."),
                                    "offerBadge" to Schema.string(description = "Etichetta breve offerta, es. '-20%', '2x1', 'Volantino'", nullable = true),
                                    "offerDetails" to Schema.string(description = "Descrizione sintetica dell'eventuale offerta o consiglio risparmio.", nullable = true)
                                ),
                                optionalProperties = listOf("offerBadge", "offerDetails")
                            )
                        )
                    ),
                    optionalProperties = listOf("storeSummaryNote")
                )
            )
        )
    )

    private val sharedSystemInstruction = content {
        text(
            """
            Sei un assistente esperto per organizzare la spesa nel modo più efficiente possibile.
            Ricevi una lista reale di negozi trovati tramite OpenStreetMap nelle vicinanze (con osmId, nome, insegna, tipologia shopType) e l'elenco degli articoli diversi da acquistare dalla lista della spesa familiare.
            Il tuo obiettivo è aiutare l'utente a capire QUANTI ARTICOLI DIVERSI DELLA LISTA può comprare in ciascun negozio per fare meno fermate e viaggi più efficienti (NON stimare giacenze o quantità di magazzino).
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
            3. Segnala offerte plausibili/ricorrenti di volantino o convenienza stagionale per le insegne note (marcando hasOffer = true solo dove ha senso una promo, indicando chiaramente che sono promozioni indicative da verificare in negozio).
            4. Rispondi esclusivamente in italiano seguendo lo schema JSON richiesto.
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
                matchedProducts.add(
                    StoreMatchedProduct(
                        itemName = itemName,
                        requestedQuantity = reqQty,
                        department = dept,
                        hasOffer = hasOffer,
                        offerBadge = if (hasOffer) (offerBadge ?: "Offerta") else null,
                        offerDetails = if (hasOffer) offerDetails else null
                    )
                )
            }

            if (matchedProducts.isNotEmpty()) {
                val matchedLower = matchedProducts.map { it.itemName.lowercase() }.toSet()
                val missingNames = pendingItems
                    .filter { it.name.trim().lowercase() !in matchedLower }
                    .map { it.name }
                groups.add(
                    StoreProductGroup(
                        store = store,
                        matchedProducts = matchedProducts,
                        missingItemNames = missingNames,
                        totalRequestedItems = pendingItems.size,
                        offersCount = matchedProducts.count { it.hasOffer },
                        storeSummaryNote = summaryNote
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
}
