package com.example.data

import android.util.Log
import com.example.model.NearbyPlace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG = "StoreWebsiteScraper"
private const val SCRAPE_CACHE_TTL_MS = 15 * 60 * 1000L
private const val EMPTY_OFFERS_CACHE_TTL_MS = 2 * 60 * 1000L
private const val MAX_DOMAINS_PER_SEARCH = 22
private const val TOTAL_SCRAPE_BUDGET_MS = 10_000L

data class ScrapedWebsiteOffer(
    val productTitle: String,
    val priceEuro: Double?,
    val priceLabel: String,
    val regularPriceLabel: String?,
    val promoBadge: String?,
    val sourceUrl: String,
    val isPromoOffer: Boolean = true
)

data class StoreWebsiteSnapshot(
    val domainKey: String,
    val sourceUrl: String,
    val connected: Boolean,
    val pageTitle: String?,
    val offers: List<ScrapedWebsiteOffer>,
    val textSnippet: String
)

object StoreWebsiteResolver {

    internal data class ChainSiteConfig(
        val key: String,
        val offersUrls: List<String>,
        val catalogUrls: List<String> = emptyList(),
        val homeUrl: String,
        val flyerSlug: String? = key,
        val searchUrlTemplate: String? = null
    )

    private val chainConfigs = listOf(
        ChainSiteConfig(
            key = "lidl",
            offersUrls = listOf("https://www.lidl.it/c/offerte-settimanali/a10023787", "https://www.lidl.it/offerte-settimanali"),
            catalogUrls = listOf("https://www.lidl.it/"),
            homeUrl = "https://www.lidl.it/",
            searchUrlTemplate = "https://www.lidl.it/q/search?q=%s"
        ),
        ChainSiteConfig(
            key = "esselunga",
            offersUrls = listOf("https://www.esselunga.it/it-it/promozioni/volantini.html"),
            catalogUrls = listOf("https://spesaonline.esselunga.it/commerce/nav/superstore/store/home", "https://www.esselunga.it/"),
            homeUrl = "https://www.esselunga.it/",
            searchUrlTemplate = "https://spesaonline.esselunga.it/commerce/nav/superstore/store/search/%s"
        ),
        ChainSiteConfig(
            key = "eurospin",
            offersUrls = listOf("https://www.eurospin.it/promozioni/"),
            catalogUrls = listOf("https://laspesaonline.eurospin.it/", "https://www.eurospin.it/"),
            homeUrl = "https://www.eurospin.it/",
            searchUrlTemplate = "https://laspesaonline.eurospin.it/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "conad",
            offersUrls = listOf("https://www.conad.it/promozioni"),
            catalogUrls = listOf("https://spesaonline.conad.it/", "https://www.conad.it/"),
            homeUrl = "https://www.conad.it/",
            searchUrlTemplate = "https://spesaonline.conad.it/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "coop",
            offersUrls = listOf("https://www.coop.it/offerte-e-promozioni"),
            catalogUrls = listOf("https://www.easycoop.com/", "https://www.coop.it/"),
            homeUrl = "https://www.coop.it/",
            searchUrlTemplate = "https://www.easycoop.com/catalogsearch/result/?q=%s"
        ),
        ChainSiteConfig(
            key = "carrefour",
            offersUrls = listOf("https://www.carrefour.it/promozioni"),
            catalogUrls = listOf("https://www.carrefour.it/spesa-online", "https://www.carrefour.it/"),
            homeUrl = "https://www.carrefour.it/",
            searchUrlTemplate = "https://www.carrefour.it/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "aldi",
            offersUrls = listOf("https://www.aldi.it/offerte.html"),
            catalogUrls = listOf("https://www.aldi.it/prodotti.html", "https://www.aldi.it/"),
            homeUrl = "https://www.aldi.it/"
        ),
        ChainSiteConfig(
            key = "md",
            offersUrls = listOf("https://www.mdspa.it/offerte/"),
            catalogUrls = listOf("https://www.mdwebstore.it/", "https://www.mdspa.it/"),
            homeUrl = "https://www.mdspa.it/",
            searchUrlTemplate = "https://www.mdwebstore.it/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "penny",
            offersUrls = listOf("https://www.penny.it/offerte"),
            catalogUrls = listOf("https://www.penny.it/"),
            homeUrl = "https://www.penny.it/",
            flyerSlug = "penny-market"
        ),
        ChainSiteConfig(
            key = "bennet",
            offersUrls = listOf("https://www.bennet.com/promozioni", "https://www.bennet.com/volantino"),
            catalogUrls = listOf("https://www.bennet.com/spesa-online", "https://www.bennet.com/"),
            homeUrl = "https://www.bennet.com/",
            searchUrlTemplate = "https://www.bennet.com/search?text=%s"
        ),
        ChainSiteConfig(
            key = "tigros",
            offersUrls = listOf("https://www.tigros.it/page/volantini"),
            catalogUrls = listOf("https://www.tigros.it/shop", "https://www.tigros.it/"),
            homeUrl = "https://www.tigros.it/",
            searchUrlTemplate = "https://www.tigros.it/shop/search?q=%s"
        ),
        ChainSiteConfig(
            key = "iper",
            offersUrls = listOf("https://www.iper.it/offerte-volantino/", "https://www.iper.it/offerte/"),
            catalogUrls = listOf("https://www.iper.it/spesa-online/", "https://www.iper.it/"),
            homeUrl = "https://www.iper.it/",
            searchUrlTemplate = "https://www.iper.it/spesa-online/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "pam",
            offersUrls = listOf("https://www.pampanorama.it/offerte"),
            catalogUrls = listOf("https://pamacasa.pampanorama.it/", "https://www.pampanorama.it/"),
            homeUrl = "https://www.pampanorama.it/",
            flyerSlug = "pam",
            searchUrlTemplate = "https://pamacasa.pampanorama.it/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "despar",
            offersUrls = listOf("https://www.despar.it/it/offerte/"),
            catalogUrls = listOf("https://www.despar.it/it/prodotti/", "https://www.despar.it/"),
            homeUrl = "https://www.despar.it/"
        ),
        ChainSiteConfig(
            key = "famila",
            offersUrls = listOf("https://www.famila.it/offerte/"),
            catalogUrls = listOf("https://www.cosicomodo.it/famila", "https://www.famila.it/"),
            homeUrl = "https://www.famila.it/",
            searchUrlTemplate = "https://www.cosicomodo.it/famila/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "unes",
            offersUrls = listOf("https://www.unes.it/offerte/"),
            catalogUrls = listOf("https://www.u2supermercato.it/", "https://www.unes.it/"),
            homeUrl = "https://www.unes.it/",
            searchUrlTemplate = "https://www.u2supermercato.it/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "gigante",
            offersUrls = listOf("https://www.ilgigante.net/offerte/"),
            catalogUrls = listOf("https://www.cosicomodo.it/ilgigante", "https://www.ilgigante.net/"),
            homeUrl = "https://www.ilgigante.net/",
            flyerSlug = "il-gigante",
            searchUrlTemplate = "https://www.cosicomodo.it/ilgigante/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "todis",
            offersUrls = listOf("https://www.todis.it/offerte/"),
            catalogUrls = listOf("https://www.todis.it/"),
            homeUrl = "https://www.todis.it/"
        ),
        ChainSiteConfig(
            key = "crai",
            offersUrls = listOf("https://www.craiweb.it/offerte/"),
            catalogUrls = listOf("https://www.craispesaonline.it/", "https://www.craiweb.it/"),
            homeUrl = "https://www.craiweb.it/"
        ),
        ChainSiteConfig(
            key = "sigma",
            offersUrls = listOf("https://www.supersigma.com/offerte/"),
            catalogUrls = listOf("https://www.supersigma.com/"),
            homeUrl = "https://www.supersigma.com/"
        ),
        ChainSiteConfig(
            key = "deco",
            offersUrls = listOf("https://www.supermercatideco.it/offerte/"),
            catalogUrls = listOf("https://www.supermercatideco.it/"),
            homeUrl = "https://www.supermercatideco.it/"
        ),
        ChainSiteConfig(
            key = "iperal",
            offersUrls = listOf("https://www.iperal.it/offerte/"),
            catalogUrls = listOf("https://www.iperalspesaonline.it/", "https://www.iperal.it/"),
            homeUrl = "https://www.iperal.it/",
            searchUrlTemplate = "https://www.iperalspesaonline.it/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "naturasi",
            offersUrls = listOf("https://www.naturasi.it/offerte"),
            catalogUrls = listOf("https://www.naturasi.it/spesa-online", "https://www.naturasi.it/"),
            homeUrl = "https://www.naturasi.it/",
            searchUrlTemplate = "https://www.naturasi.it/catalogsearch/result/?q=%s"
        ),
        ChainSiteConfig(
            key = "tigota",
            offersUrls = listOf("https://www.tigota.it/it/offerte"),
            catalogUrls = listOf("https://www.tigota.it/it/"),
            homeUrl = "https://www.tigota.it/",
            searchUrlTemplate = "https://www.tigota.it/it/search?q=%s"
        ),
        ChainSiteConfig(
            key = "gulliver",
            offersUrls = listOf("https://www.supergulliver.it/volantino/"),
            catalogUrls = listOf("https://www.supergulliver.it/"),
            homeUrl = "https://www.supergulliver.it/"
        ),
        ChainSiteConfig(
            key = "galassia",
            offersUrls = listOf("https://www.supermercatigalassia.it/offerte/"),
            catalogUrls = listOf("https://www.supermercatigalassia.it/"),
            homeUrl = "https://www.supermercatigalassia.it/"
        ),
        ChainSiteConfig(
            key = "oasi",
            offersUrls = listOf("https://www.oasitigre.it/offerte/"),
            catalogUrls = listOf("https://www.oasitigre.it/"),
            homeUrl = "https://www.oasitigre.it/"
        ),
        ChainSiteConfig(
            key = "dpiu",
            offersUrls = listOf("https://www.d-piu.com/offerte/"),
            catalogUrls = listOf("https://www.d-piu.com/"),
            homeUrl = "https://www.d-piu.com/",
            flyerSlug = "dpiu"
        ),
        ChainSiteConfig(
            key = "ins",
            offersUrls = listOf("https://www.insmercato.it/offerte/"),
            catalogUrls = listOf("https://www.insmercato.it/"),
            homeUrl = "https://www.insmercato.it/",
            flyerSlug = "ins-mercato"
        ),
        ChainSiteConfig(
            key = "ekom",
            offersUrls = listOf("https://www.ekom.it/offerte/"),
            catalogUrls = listOf("https://www.ekom.it/"),
            homeUrl = "https://www.ekom.it/"
        ),
        ChainSiteConfig(
            key = "basko",
            offersUrls = listOf("https://www.basko.it/offerte/"),
            catalogUrls = listOf("https://www.basko.it/spesa-online/", "https://www.basko.it/"),
            homeUrl = "https://www.basko.it/",
            searchUrlTemplate = "https://www.basko.it/spesa-online/ricerca?q=%s"
        ),
        ChainSiteConfig(
            key = "risparmiocasa",
            offersUrls = listOf("https://www.risparmiocasa.com/volantino/"),
            catalogUrls = listOf("https://www.risparmiocasa.com/"),
            homeUrl = "https://www.risparmiocasa.com/",
            flyerSlug = "risparmio-casa"
        ),
        ChainSiteConfig(
            key = "acquaesapone",
            offersUrls = listOf("https://www.acquaesapone.it/offerte/"),
            catalogUrls = listOf("https://www.acquaesapone.it/"),
            homeUrl = "https://www.acquaesapone.it/",
            flyerSlug = "acqua-e-sapone"
        )
    )

    fun normalizeUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isBlank()) return null
        val withScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.removePrefix("http://").removePrefix("HTTP://")
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> return null
        }
        return withScheme.takeIf { it.length in 10..300 }
    }

    internal fun matchChainConfig(store: NearbyPlace): ChainSiteConfig? {
        val haystack = "${store.brand} ${store.name}".lowercase(Locale.ROOT)
        return when {
            "lidl" in haystack -> chainConfigs.first { it.key == "lidl" }
            "esselunga" in haystack -> chainConfigs.first { it.key == "esselunga" }
            "eurospin" in haystack -> chainConfigs.first { it.key == "eurospin" }
            "conad" in haystack -> chainConfigs.first { it.key == "conad" }
            "coop" in haystack -> chainConfigs.first { it.key == "coop" }
            "carrefour" in haystack -> chainConfigs.first { it.key == "carrefour" }
            "aldi" in haystack -> chainConfigs.first { it.key == "aldi" }
            Regex("\\bmd\\b").containsMatchIn(haystack) || "md discount" in haystack ->
                chainConfigs.first { it.key == "md" }
            "penny" in haystack -> chainConfigs.first { it.key == "penny" }
            "bennet" in haystack -> chainConfigs.first { it.key == "bennet" }
            "tigros" in haystack -> chainConfigs.first { it.key == "tigros" }
            "iperal" in haystack -> chainConfigs.first { it.key == "iperal" }
            "iper" in haystack -> chainConfigs.first { it.key == "iper" }
            "pam" in haystack || "panorama" in haystack -> chainConfigs.first { it.key == "pam" }
            "despar" in haystack || "eurospar" in haystack || "interspar" in haystack ->
                chainConfigs.first { it.key == "despar" }
            "famila" in haystack -> chainConfigs.first { it.key == "famila" }
            "unes" in haystack || Regex("\\bu2\\b").containsMatchIn(haystack) ->
                chainConfigs.first { it.key == "unes" }
            "gigante" in haystack -> chainConfigs.first { it.key == "gigante" }
            "todis" in haystack -> chainConfigs.first { it.key == "todis" }
            "crai" in haystack -> chainConfigs.first { it.key == "crai" }
            "sigma" in haystack -> chainConfigs.first { it.key == "sigma" }
            "decò" in haystack || "deco" in haystack -> chainConfigs.first { it.key == "deco" }
            "naturasi" in haystack || "natura sì" in haystack -> chainConfigs.first { it.key == "naturasi" }
            "tigot" in haystack -> chainConfigs.first { it.key == "tigota" }
            "gulliver" in haystack -> chainConfigs.first { it.key == "gulliver" }
            "galassia" in haystack -> chainConfigs.first { it.key == "galassia" }
            "oasi" in haystack || "tigre" in haystack -> chainConfigs.first { it.key == "oasi" }
            "dpiù" in haystack || "dpiu" in haystack || "d-più" in haystack || "d più" in haystack ->
                chainConfigs.first { it.key == "dpiu" }
            "in's" in haystack || "ins mercato" in haystack -> chainConfigs.first { it.key == "ins" }
            "ekom" in haystack -> chainConfigs.first { it.key == "ekom" }
            "basko" in haystack -> chainConfigs.first { it.key == "basko" }
            "risparmio casa" in haystack -> chainConfigs.first { it.key == "risparmiocasa" }
            "acqua & sapone" in haystack || "acqua e sapone" in haystack ->
                chainConfigs.first { it.key == "acquaesapone" }
            else -> null
        }
    }

    fun resolvePrimaryWebsiteUrl(store: NearbyPlace): String? {
        normalizeUrl(store.websiteUrl)?.let { return it }
        return matchChainConfig(store)?.offersUrls?.firstOrNull()
    }

    fun resolveCandidateUrls(store: NearbyPlace): List<String> {
        val urls = linkedSetOf<String>()
        val chainCfg = matchChainConfig(store)
        chainCfg?.let { cfg ->
            urls.addAll(cfg.offersUrls)
            urls.addAll(cfg.catalogUrls)
            urls.add(cfg.homeUrl)
        }
        normalizeUrl(store.websiteUrl)?.let { osmSite ->
            urls.add(osmSite)
            val base = osmSite.trimEnd('/')
            if (!base.contains("offert", ignoreCase = true) && !base.contains("promoz", ignoreCase = true)) {
                urls.add("$base/offerte")
            }
        }
        chainCfg?.flyerSlug?.let { slug ->
            urls.add("https://www.promoqui.it/volantino/$slug")
            urls.add("https://www.volantinofacile.it/$slug/volantino")
        }
        return urls.toList().take(6)
    }

    fun resolveItemSearchUrls(store: NearbyPlace, itemQueries: List<String>): List<String> {
        val template = matchChainConfig(store)?.searchUrlTemplate
            ?: normalizeUrl(store.websiteUrl)?.trimEnd('/')?.let { "$it/?s=%s" }
            ?: return emptyList()
        return itemQueries
            .map { it.trim() }
            .filter { it.length >= 3 }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(4)
            .map { query ->
                val encoded = java.net.URLEncoder.encode(query, "UTF-8")
                template.replace("%s", encoded)
            }
    }

    fun resolveDomainKey(store: NearbyPlace): String {
        matchChainConfig(store)?.let { return it.key }
        val url = normalizeUrl(store.websiteUrl)
        if (url != null) {
            val host = url.substringAfter("://").substringBefore("/").lowercase(Locale.ROOT)
                .removePrefix("www.")
            if (host.isNotBlank()) return host
        }
        return store.brand.lowercase(Locale.ROOT).replace("[^a-z0-9]".toRegex(), "").ifBlank { store.osmId }
    }
}

class StoreWebsiteScraper {

    private data class CachedSnapshot(val snapshot: StoreWebsiteSnapshot, val cachedAtMillis: Long)
    private val cache = ConcurrentHashMap<String, CachedSnapshot>()

    private val client: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 6
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun fetchOffersForStores(
        stores: List<NearbyPlace>,
        itemQueries: List<String> = emptyList()
    ): Map<String, StoreWebsiteSnapshot> =
        withContext(Dispatchers.IO) {
            if (stores.isEmpty()) return@withContext emptyMap()

            val uniqueTargets = linkedMapOf<String, Pair<NearbyPlace, List<String>>>()
            for (store in stores) {
                val domainKey = StoreWebsiteResolver.resolveDomainKey(store)
                if (uniqueTargets.containsKey(domainKey)) continue
                val urls = StoreWebsiteResolver.resolveCandidateUrls(store)
                if (urls.isNotEmpty()) {
                    uniqueTargets[domainKey] = store to urls
                }
                if (uniqueTargets.size >= MAX_DOMAINS_PER_SEARCH) break
            }

            if (uniqueTargets.isEmpty()) return@withContext emptyMap()

            val now = System.currentTimeMillis()
            val results = ConcurrentHashMap<String, StoreWebsiteSnapshot>()
            val pendingFetch = mutableListOf<Triple<String, NearbyPlace, List<String>>>()

            uniqueTargets.forEach { (domainKey, pair) ->
                val cached = cache[domainKey]
                val ttl = if (cached?.snapshot?.offers?.isNotEmpty() == true) {
                    SCRAPE_CACHE_TTL_MS
                } else {
                    EMPTY_OFFERS_CACHE_TTL_MS
                }
                if (cached != null && cached.snapshot.connected && now - cached.cachedAtMillis < ttl) {
                    results[domainKey] = cached.snapshot
                } else {
                    pendingFetch.add(Triple(domainKey, pair.first, pair.second))
                }
            }

            if (pendingFetch.isNotEmpty()) {
                withTimeoutOrNull(TOTAL_SCRAPE_BUDGET_MS) {
                    coroutineScope {
                        pendingFetch.map { (domainKey, store, urls) ->
                            async {
                                try {
                                    val searchUrls = StoreWebsiteResolver.resolveItemSearchUrls(store, itemQueries)
                                    val snap = scrapeSingleDomain(domainKey, urls, searchUrls)
                                    results[domainKey] = snap
                                    if (snap.connected) {
                                        cache[domainKey] = CachedSnapshot(snap, System.currentTimeMillis())
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Log.w(TAG, "Scrape failed for $domainKey: ${e.message}")
                                }
                            }
                        }.awaitAll()
                    }
                }
            }

            results.toMap()
        }

    private fun scrapeSingleDomain(
        domainKey: String,
        candidateUrls: List<String>,
        itemSearchUrls: List<String> = emptyList()
    ): StoreWebsiteSnapshot {
        var bestFallback: StoreWebsiteSnapshot? = null
        val accumulatedOffers = mutableListOf<ScrapedWebsiteOffer>()
        val seenOfferTitles = mutableSetOf<String>()
        var firstConnectedUrl: String? = null
        var firstConnectedTitle: String? = null
        var longestSnippet = ""

        fun collectFromUrl(url: String, isCatalogPage: Boolean) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                    )
                    .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "it-IT,it;q=0.9,en;q=0.8")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    val contentType = response.header("Content-Type").orEmpty()
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful && body.isNotBlank() &&
                        (contentType.contains("html", ignoreCase = true) ||
                            contentType.contains("json", ignoreCase = true) ||
                            body.trimStart().startsWith("<") ||
                            body.trimStart().startsWith("{"))
                    ) {
                        val finalUrl = response.request.url.toString()
                        val snapshot = parseWebsiteHtml(
                            domainKey = domainKey,
                            sourceUrl = finalUrl,
                            rawHtml = body,
                            defaultAsPromo = !isCatalogPage && isPromoUrl(finalUrl)
                        )
                        if (firstConnectedUrl == null) {
                            firstConnectedUrl = finalUrl
                            firstConnectedTitle = snapshot.pageTitle
                        }
                        if (snapshot.textSnippet.length > longestSnippet.length) {
                            longestSnippet = snapshot.textSnippet
                        }
                        snapshot.offers.forEach { offer ->
                            if (accumulatedOffers.size < 28 &&
                                seenOfferTitles.add(offer.productTitle.lowercase(Locale.ROOT))
                            ) {
                                accumulatedOffers.add(offer)
                            }
                        }
                        if (bestFallback == null || snapshot.textSnippet.length > bestFallback!!.textSnippet.length) {
                            bestFallback = snapshot
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "URL $url unavailable: ${e.message}")
            }
        }

        // 1. Check promo/offers pages AND official catalog/spesa-online URLs
        var promoUrlsChecked = 0
        for (url in candidateUrls) {
            val catalogFlag = !isPromoUrl(url)
            if (!catalogFlag) promoUrlsChecked++
            collectFromUrl(url, isCatalogPage = catalogFlag)
            // Keep scanning until we checked at least one promo page and have either offers or catalog base prices
            if (accumulatedOffers.size >= 8 && (!catalogFlag || promoUrlsChecked >= 1)) break
        }

        // 2. Also query online store catalog search for specific shopping-list items to verify base prices
        if (itemSearchUrls.isNotEmpty() && accumulatedOffers.size < 24) {
            for (searchUrl in itemSearchUrls) {
                collectFromUrl(searchUrl, isCatalogPage = true)
                if (accumulatedOffers.size >= 24) break
            }
        }

        val fallback = bestFallback
        if (accumulatedOffers.isNotEmpty() && fallback != null) {
            return fallback.copy(
                sourceUrl = firstConnectedUrl ?: fallback.sourceUrl,
                pageTitle = firstConnectedTitle ?: fallback.pageTitle,
                offers = accumulatedOffers.toList(),
                textSnippet = longestSnippet.ifBlank { fallback.textSnippet }
            )
        }
        return fallback ?: StoreWebsiteSnapshot(
            domainKey = domainKey,
            sourceUrl = candidateUrls.first(),
            connected = false,
            pageTitle = null,
            offers = emptyList(),
            textSnippet = ""
        )
    }

    private fun isPromoUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return "offert" in lower || "promoz" in lower || "volantin" in lower ||
            "promoqui" in lower || "volantinofacile" in lower
    }

    internal fun parseWebsiteHtml(
        domainKey: String,
        sourceUrl: String,
        rawHtml: String,
        defaultAsPromo: Boolean = isPromoUrl(sourceUrl)
    ): StoreWebsiteSnapshot {
        val offers = mutableListOf<ScrapedWebsiteOffer>()
        val seenTitles = mutableSetOf<String>()

        // 1. Parse JSON-LD structured Product / Offer metadata if present
        val jsonLdRegex = Regex(
            """<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        jsonLdRegex.findAll(rawHtml).forEach { match ->
            val jsonText = match.groupValues[1].trim()
            extractOffersFromJsonLd(jsonText, sourceUrl, defaultAsPromo, offers, seenTitles)
        }

        // 1b. Parse embedded inline JSON product/price pairs in Next.js/SPA payloads (both name->price and price->name)
        val embeddedNameFirstRegex = Regex(
            """"(?:name|title|productName|label|titolo)"\s*:\s*"([^"]{4,80})"[^\{\}]{0,260}"(?:price|promoPrice|discountedPrice|salePrice|currentPrice|finalPrice|prezzo|offerPrice)"\s*:\s*"?(\d{1,3}(?:[.,]\d{1,2})?)"?""",
            RegexOption.IGNORE_CASE
        )
        val embeddedPriceFirstRegex = Regex(
            """"(?:price|promoPrice|discountedPrice|salePrice|currentPrice|finalPrice|prezzo|offerPrice)"\s*:\s*"?(\d{1,3}[.,]\d{1,2})"?,?\s*[^\{\}]{0,260}"(?:name|title|productName|label|titolo)"\s*:\s*"([^"]{4,80})"""",
            RegexOption.IGNORE_CASE
        )

        fun addEmbeddedOffer(rawTitle: String, rawPriceStr: String) {
            if (offers.size >= 28) return
            val cleanTitle = cleanHtmlText(rawTitle)
            val priceVal = rawPriceStr.replace(",", ".").toDoubleOrNull()
            if (cleanTitle.length >= 4 && !isJunkUiText(cleanTitle) &&
                priceVal != null && priceVal in 0.15..250.0 &&
                seenTitles.add(cleanTitle.lowercase(Locale.ROOT))
            ) {
                offers.add(
                    ScrapedWebsiteOffer(
                        productTitle = cleanTitle.take(75),
                        priceEuro = priceVal,
                        priceLabel = String.format(Locale.ITALIAN, "€%.2f", priceVal),
                        regularPriceLabel = null,
                        promoBadge = if (defaultAsPromo) "Sito" else "Listino sito",
                        sourceUrl = sourceUrl,
                        isPromoOffer = defaultAsPromo
                    )
                )
            }
        }

        embeddedNameFirstRegex.findAll(rawHtml).forEach { match ->
            addEmbeddedOffer(match.groupValues[1], match.groupValues[2])
        }
        embeddedPriceFirstRegex.findAll(rawHtml).forEach { match ->
            addEmbeddedOffer(match.groupValues[2], match.groupValues[1])
        }

        // 1c. Parse HTML microdata / data-price attributes inside product cards
        val dataPriceRegex = Regex(
            """(?:data-price|data-promo-price|itemprop=["']price["'][^>]*content)=["'](\d{1,3}[.,]\d{1,2})["'][^>]{0,160}>?([^<]{0,80})""",
            RegexOption.IGNORE_CASE
        )
        dataPriceRegex.findAll(rawHtml).forEach { match ->
            val rawPrice = match.groupValues[1]
            val snippet = cleanHtmlText(match.groupValues[2])
            if (snippet.length >= 4 && !snippet.all { it.isDigit() || it in "€., " }) {
                addEmbeddedOffer(snippet, rawPrice)
            }
        }

        // 2. Extract page title & meta description
        val titleMatch = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(rawHtml)
        val pageTitle = titleMatch?.groupValues?.getOrNull(1)?.let(::cleanHtmlText)?.takeIf { it.isNotBlank() }

        val metaDescMatch = Regex(
            """<meta[^>]*name=["']description["'][^>]*content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(rawHtml)
        val metaDesc = metaDescMatch?.groupValues?.getOrNull(1)?.let(::cleanHtmlText).orEmpty()

        // 3. Preserve alt attributes and collapse split inline price tags before stripping HTML
        val normalizedHtml = rawHtml
            .replace(Regex("""<script\b[^>]*>.*?</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("""<img\b[^>]*alt=["']([^"']{4,85})["'][^>]*>""", RegexOption.IGNORE_CASE)) { m ->
                "\n${m.groupValues[1]}\n"
            }
            .replace(Regex("""(\d{1,3})\s*(?:[.,]\s*)?<sup\b[^>]*>\s*(\d{2})\s*</sup>""", RegexOption.IGNORE_CASE), "$1,$2")
            .replace(Regex("""(?<=\d)\s*(?:</?(?:span|sup|sub|small|strong|b|em|i)\b[^>]*>\s*)+(?=[.,])""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""(?<=[.,])\s*(?:</?(?:span|sup|sub|small|strong|b|em|i)\b[^>]*>\s*)+(?=\d{1,2})""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""(?<=€)\s*(?:</?(?:span|sup|sub|small|strong|b|em|i)\b[^>]*>\s*)+(?=\d)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""(?<=\d)\s*(?:</?(?:span|sup|sub|small|strong|b|em|i)\b[^>]*>\s*)+(?=€)""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<(br|p|div|li|tr|h[1-6]|article|section)[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""<[^>]+>"""), " ")

        val lines = decodeHtmlEntities(normalizedHtml)
            .lineSequence()
            .map { it.replace(Regex("""\s+"""), " ").trim() }
            .filter { it.length in 2..160 }
            .toList()

        val euroPriceRegex = Regex("""(?:(?:€|EUR)\s*(\d{1,3}[.,]\d{1,2})|(\d{1,3}[.,]\d{1,2})\s*(?:€|EUR))""", RegexOption.IGNORE_CASE)
        val badgeRegex = Regex("""(-\s?\d{1,2}\s?%|\b[23]x[12]\b|sottocosto|volantino|offerta|sconto)""", RegexOption.IGNORE_CASE)

        for (i in lines.indices) {
            if (offers.size >= 28) break
            val line = lines[i]
            val priceMatches = euroPriceRegex.findAll(line).toList()
            if (priceMatches.isEmpty()) continue
            val parsedPrices = priceMatches.mapNotNull { m ->
                (m.groupValues[1].ifBlank { m.groupValues[2] })
                    .replace(",", ".")
                    .toDoubleOrNull()
                    ?.takeIf { it in 0.15..180.0 }
            }
            if (parsedPrices.isEmpty()) continue
            val priceVal = parsedPrices.min()
            val regularVal = parsedPrices.max().takeIf { it > priceVal + 0.05 }
            val priceLabel = String.format(Locale.ITALIAN, "€%.2f", priceVal)
            val regularPriceLabel = regularVal?.let { String.format(Locale.ITALIAN, "€%.2f", it) }

            val sameLineTitle = line
                .replace(euroPriceRegex, "")
                .replace(badgeRegex, "")
                .trim(' ', '-', '•', '|', ':', ',')
                .takeIf { it.length >= 4 && !isJunkUiText(it) && !it.all { ch -> ch.isDigit() || ch in "., " } }

            val candidateTitle = (sameLineTitle ?: run {
                val lookBack = (1..3).firstNotNullOfOrNull { offset ->
                    lines.getOrNull(i - offset)?.takeIf { prev ->
                        prev.length in 4..75 &&
                            !euroPriceRegex.containsMatchIn(prev) &&
                            !badgeRegex.matches(prev.trim()) &&
                            !isJunkUiText(prev)
                    }
                }
                lookBack ?: lines.getOrNull(i + 1)?.takeIf { next ->
                    next.length in 4..75 &&
                        !euroPriceRegex.containsMatchIn(next) &&
                        !badgeRegex.matches(next.trim()) &&
                        !isJunkUiText(next)
                }.orEmpty()
            })
                .take(75)
                .trim()

            if (candidateTitle.length < 4 || isJunkUiText(candidateTitle)) continue
            if (!seenTitles.add(candidateTitle.lowercase(Locale.ROOT))) continue

            val explicitBadge = badgeRegex.find(line)?.value?.uppercase(Locale.ROOT)
                ?: lines.getOrNull(i - 1)?.let { badgeRegex.find(it)?.value?.uppercase(Locale.ROOT) }
                ?: lines.getOrNull(i + 1)?.let { badgeRegex.find(it)?.value?.uppercase(Locale.ROOT) }
            val isPromo = explicitBadge != null || regularPriceLabel != null || defaultAsPromo
            val finalBadge = explicitBadge ?: if (isPromo) "Sito" else "Listino sito"

            offers.add(
                ScrapedWebsiteOffer(
                    productTitle = candidateTitle,
                    priceEuro = priceVal,
                    priceLabel = priceLabel,
                    regularPriceLabel = regularPriceLabel,
                    promoBadge = finalBadge,
                    sourceUrl = sourceUrl,
                    isPromoOffer = isPromo
                )
            )
        }

        val snippet = buildString {
            if (!pageTitle.isNullOrBlank()) append(pageTitle).append(". ")
            if (metaDesc.isNotBlank()) append(metaDesc).append(" ")
            val relevantLines = lines.filter { line ->
                euroPriceRegex.containsMatchIn(line) || badgeRegex.containsMatchIn(line)
            }.take(12)
            append(relevantLines.joinToString(" | "))
        }.take(900)

        return StoreWebsiteSnapshot(
            domainKey = domainKey,
            sourceUrl = sourceUrl,
            connected = true,
            pageTitle = pageTitle,
            offers = offers,
            textSnippet = snippet
        )
    }

    private fun extractOffersFromJsonLd(
        jsonText: String,
        sourceUrl: String,
        defaultAsPromo: Boolean,
        out: MutableList<ScrapedWebsiteOffer>,
        seenTitles: MutableSet<String>
    ) {
        if (jsonText.isBlank()) return
        runCatching {
            val trimmed = jsonText.trim()
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { inspectJsonLdObject(it, sourceUrl, defaultAsPromo, out, seenTitles) }
                }
            } else if (trimmed.startsWith("{")) {
                inspectJsonLdObject(JSONObject(trimmed), sourceUrl, defaultAsPromo, out, seenTitles)
            }
        }
    }

    private fun inspectJsonLdObject(
        obj: JSONObject,
        sourceUrl: String,
        defaultAsPromo: Boolean,
        out: MutableList<ScrapedWebsiteOffer>,
        seenTitles: MutableSet<String>
    ) {
        if (out.size >= 28) return
        val type = obj.optString("@type", "").lowercase(Locale.ROOT)
        if ("product" in type) {
            val name = obj.optString("name", "").trim().take(80)
            val offersVal = obj.opt("offers")
            val offerObj = when (offersVal) {
                is JSONObject -> offersVal
                is JSONArray -> offersVal.optJSONObject(0)
                else -> null
            }
            val priceSpec = offerObj?.optJSONObject("priceSpecification")
            val rawPriceStr = listOf(
                offerObj?.optString("price", "").orEmpty(),
                offerObj?.optString("lowPrice", "").orEmpty(),
                priceSpec?.optString("price", "").orEmpty()
            ).firstOrNull { it.isNotBlank() && it != "null" }.orEmpty()
            val priceNum = rawPriceStr
                .replace(",", ".")
                .toDoubleOrNull()
                ?.takeIf { it in 0.15..250.0 }
            if (name.length >= 3 && priceNum != null && seenTitles.add(name.lowercase(Locale.ROOT))) {
                out.add(
                    ScrapedWebsiteOffer(
                        productTitle = name,
                        priceEuro = priceNum,
                        priceLabel = String.format(Locale.ITALIAN, "€%.2f", priceNum),
                        regularPriceLabel = null,
                        promoBadge = if (defaultAsPromo) "Sito" else "Listino sito",
                        sourceUrl = sourceUrl,
                        isPromoOffer = defaultAsPromo
                    )
                )
            }
        }
        obj.optJSONArray("@graph")?.let { graph ->
            for (i in 0 until graph.length()) {
                graph.optJSONObject(i)?.let { inspectJsonLdObject(it, sourceUrl, defaultAsPromo, out, seenTitles) }
            }
        }
        obj.optJSONArray("itemListElement")?.let { list ->
            for (i in 0 until list.length()) {
                val el = list.optJSONObject(i) ?: continue
                el.optJSONObject("item")?.let { inspectJsonLdObject(it, sourceUrl, defaultAsPromo, out, seenTitles) }
                inspectJsonLdObject(el, sourceUrl, defaultAsPromo, out, seenTitles)
            }
        }
    }

    private fun isJunkUiText(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return "cookie" in lower || "privacy" in lower || "javascript" in lower ||
            "accedi" in lower || "registrati" in lower || "carrello" == lower ||
            ("spedizione" in lower && text.length < 22) ||
            ("scopri di più" == lower) || ("vai al volantino" == lower)
    }

    private fun cleanHtmlText(raw: String): String =
        decodeHtmlEntities(raw.replace(Regex("""<[^>]+>"""), " "))
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun decodeHtmlEntities(input: String): String =
        input.replace("&euro;", "€", ignoreCase = true)
            .replace("&#8364;", "€")
            .replace("&amp;", "&")
            .replace("&agrave;", "à")
            .replace("&egrave;", "è")
            .replace("&eacute;", "é")
            .replace("&igrave;", "ì")
            .replace("&ograve;", "ò")
            .replace("&ugrave;", "ù")
            .replace("&nbsp;", " ")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
}
