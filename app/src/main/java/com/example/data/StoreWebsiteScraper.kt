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
private const val MAX_DOMAINS_PER_SEARCH = 18
private const val TOTAL_SCRAPE_BUDGET_MS = 6_500L

data class ScrapedWebsiteOffer(
    val productTitle: String,
    val priceEuro: Double?,
    val priceLabel: String,
    val regularPriceLabel: String?,
    val promoBadge: String?,
    val sourceUrl: String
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

    private data class ChainSiteConfig(
        val key: String,
        val offersUrls: List<String>,
        val homeUrl: String
    )

    private val chainConfigs = listOf(
        ChainSiteConfig(
            key = "lidl",
            offersUrls = listOf("https://www.lidl.it/c/offerte-settimanali/a10023787", "https://www.lidl.it/"),
            homeUrl = "https://www.lidl.it/"
        ),
        ChainSiteConfig(
            key = "esselunga",
            offersUrls = listOf("https://www.esselunga.it/it-it/promozioni/volantini.html", "https://www.esselunga.it/"),
            homeUrl = "https://www.esselunga.it/"
        ),
        ChainSiteConfig(
            key = "eurospin",
            offersUrls = listOf("https://www.eurospin.it/promozioni/", "https://www.eurospin.it/"),
            homeUrl = "https://www.eurospin.it/"
        ),
        ChainSiteConfig(
            key = "conad",
            offersUrls = listOf("https://www.conad.it/promozioni", "https://www.conad.it/"),
            homeUrl = "https://www.conad.it/"
        ),
        ChainSiteConfig(
            key = "coop",
            offersUrls = listOf("https://www.coop.it/offerte-e-promozioni", "https://www.coop.it/"),
            homeUrl = "https://www.coop.it/"
        ),
        ChainSiteConfig(
            key = "carrefour",
            offersUrls = listOf("https://www.carrefour.it/promozioni", "https://www.carrefour.it/"),
            homeUrl = "https://www.carrefour.it/"
        ),
        ChainSiteConfig(
            key = "aldi",
            offersUrls = listOf("https://www.aldi.it/offerte.html", "https://www.aldi.it/"),
            homeUrl = "https://www.aldi.it/"
        ),
        ChainSiteConfig(
            key = "md",
            offersUrls = listOf("https://www.mdspa.it/offerte/", "https://www.mdspa.it/"),
            homeUrl = "https://www.mdspa.it/"
        ),
        ChainSiteConfig(
            key = "penny",
            offersUrls = listOf("https://www.penny.it/offerte", "https://www.penny.it/"),
            homeUrl = "https://www.penny.it/"
        ),
        ChainSiteConfig(
            key = "bennet",
            offersUrls = listOf("https://www.bennet.com/promozioni", "https://www.bennet.com/volantino", "https://www.bennet.com/"),
            homeUrl = "https://www.bennet.com/"
        ),
        ChainSiteConfig(
            key = "tigros",
            offersUrls = listOf("https://www.tigros.it/page/volantini", "https://www.tigros.it/"),
            homeUrl = "https://www.tigros.it/"
        ),
        ChainSiteConfig(
            key = "iper",
            offersUrls = listOf("https://www.iper.it/offerte-volantino/", "https://www.iper.it/offerte/", "https://www.iper.it/"),
            homeUrl = "https://www.iper.it/"
        ),
        ChainSiteConfig(
            key = "pam",
            offersUrls = listOf("https://www.pampanorama.it/offerte", "https://www.pampanorama.it/"),
            homeUrl = "https://www.pampanorama.it/"
        ),
        ChainSiteConfig(
            key = "despar",
            offersUrls = listOf("https://www.despar.it/it/offerte/", "https://www.despar.it/"),
            homeUrl = "https://www.despar.it/"
        ),
        ChainSiteConfig(
            key = "famila",
            offersUrls = listOf("https://www.famila.it/offerte/", "https://www.famila.it/"),
            homeUrl = "https://www.famila.it/"
        ),
        ChainSiteConfig(
            key = "unes",
            offersUrls = listOf("https://www.unes.it/offerte/", "https://www.unes.it/"),
            homeUrl = "https://www.unes.it/"
        ),
        ChainSiteConfig(
            key = "gigante",
            offersUrls = listOf("https://www.ilgigante.net/offerte/", "https://www.ilgigante.net/"),
            homeUrl = "https://www.ilgigante.net/"
        ),
        ChainSiteConfig(
            key = "todis",
            offersUrls = listOf("https://www.todis.it/offerte/", "https://www.todis.it/"),
            homeUrl = "https://www.todis.it/"
        ),
        ChainSiteConfig(
            key = "crai",
            offersUrls = listOf("https://www.craiweb.it/offerte/", "https://www.craiweb.it/"),
            homeUrl = "https://www.craiweb.it/"
        ),
        ChainSiteConfig(
            key = "sigma",
            offersUrls = listOf("https://www.supersigma.com/offerte/", "https://www.supersigma.com/"),
            homeUrl = "https://www.supersigma.com/"
        ),
        ChainSiteConfig(
            key = "deco",
            offersUrls = listOf("https://www.supermercatideco.it/offerte/", "https://www.supermercatideco.it/"),
            homeUrl = "https://www.supermercatideco.it/"
        ),
        ChainSiteConfig(
            key = "iperal",
            offersUrls = listOf("https://www.iperal.it/offerte/", "https://www.iperal.it/"),
            homeUrl = "https://www.iperal.it/"
        ),
        ChainSiteConfig(
            key = "naturasi",
            offersUrls = listOf("https://www.naturasi.it/offerte", "https://www.naturasi.it/"),
            homeUrl = "https://www.naturasi.it/"
        ),
        ChainSiteConfig(
            key = "tigota",
            offersUrls = listOf("https://www.tigota.it/it/offerte", "https://www.tigota.it/"),
            homeUrl = "https://www.tigota.it/"
        ),
        ChainSiteConfig(
            key = "gulliver",
            offersUrls = listOf("https://www.supergulliver.it/volantino/", "https://www.supergulliver.it/"),
            homeUrl = "https://www.supergulliver.it/"
        ),
        ChainSiteConfig(
            key = "galassia",
            offersUrls = listOf("https://www.supermercatigalassia.it/offerte/", "https://www.supermercatigalassia.it/"),
            homeUrl = "https://www.supermercatigalassia.it/"
        ),
        ChainSiteConfig(
            key = "oasi",
            offersUrls = listOf("https://www.oasitigre.it/offerte/", "https://www.oasitigre.it/"),
            homeUrl = "https://www.oasitigre.it/"
        ),
        ChainSiteConfig(
            key = "dpiu",
            offersUrls = listOf("https://www.d-piu.com/offerte/", "https://www.d-piu.com/"),
            homeUrl = "https://www.d-piu.com/"
        ),
        ChainSiteConfig(
            key = "ins",
            offersUrls = listOf("https://www.insmercato.it/offerte/", "https://www.insmercato.it/"),
            homeUrl = "https://www.insmercato.it/"
        ),
        ChainSiteConfig(
            key = "ekom",
            offersUrls = listOf("https://www.ekom.it/offerte/", "https://www.ekom.it/"),
            homeUrl = "https://www.ekom.it/"
        ),
        ChainSiteConfig(
            key = "basko",
            offersUrls = listOf("https://www.basko.it/offerte/", "https://www.basko.it/"),
            homeUrl = "https://www.basko.it/"
        ),
        ChainSiteConfig(
            key = "risparmiocasa",
            offersUrls = listOf("https://www.risparmiocasa.com/volantino/", "https://www.risparmiocasa.com/"),
            homeUrl = "https://www.risparmiocasa.com/"
        ),
        ChainSiteConfig(
            key = "acquaesapone",
            offersUrls = listOf("https://www.acquaesapone.it/offerte/", "https://www.acquaesapone.it/"),
            homeUrl = "https://www.acquaesapone.it/"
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

    private fun matchChainConfig(store: NearbyPlace): ChainSiteConfig? {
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
        matchChainConfig(store)?.let { cfg ->
            urls.addAll(cfg.offersUrls)
            urls.add(cfg.homeUrl)
        }
        normalizeUrl(store.websiteUrl)?.let { osmSite ->
            urls.add(osmSite)
            val base = osmSite.trimEnd('/')
            if (!base.contains("offert", ignoreCase = true) && !base.contains("promoz", ignoreCase = true)) {
                urls.add("$base/offerte")
            }
        }
        return urls.toList().take(3)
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
            maxRequests = 24
            maxRequestsPerHost = 6
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun fetchOffersForStores(stores: List<NearbyPlace>): Map<String, StoreWebsiteSnapshot> =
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
                if (cached != null && now - cached.cachedAtMillis < SCRAPE_CACHE_TTL_MS) {
                    results[domainKey] = cached.snapshot
                } else {
                    pendingFetch.add(Triple(domainKey, pair.first, pair.second))
                }
            }

            if (pendingFetch.isNotEmpty()) {
                withTimeoutOrNull(TOTAL_SCRAPE_BUDGET_MS) {
                    coroutineScope {
                        pendingFetch.map { (domainKey, _, urls) ->
                            async {
                                try {
                                    val snap = scrapeSingleDomain(domainKey, urls)
                                    results[domainKey] = snap
                                    cache[domainKey] = CachedSnapshot(snap, System.currentTimeMillis())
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

    private fun scrapeSingleDomain(domainKey: String, candidateUrls: List<String>): StoreWebsiteSnapshot {
        var bestFallback: StoreWebsiteSnapshot? = null
        for (url in candidateUrls) {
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
                        val snapshot = parseWebsiteHtml(domainKey, finalUrl, body)
                        if (snapshot.offers.isNotEmpty()) {
                            return snapshot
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
        return bestFallback ?: StoreWebsiteSnapshot(
            domainKey = domainKey,
            sourceUrl = candidateUrls.first(),
            connected = false,
            pageTitle = null,
            offers = emptyList(),
            textSnippet = ""
        )
    }

    internal fun parseWebsiteHtml(
        domainKey: String,
        sourceUrl: String,
        rawHtml: String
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
            extractOffersFromJsonLd(jsonText, sourceUrl, offers, seenTitles)
        }

        // 1b. Parse embedded inline JSON product/price pairs in Next.js/SPA payloads
        val embeddedProductRegex = Regex(
            """"(?:name|title|productName)"\s*:\s*"([^"]{4,75})"[^\{\}]{0,220}"(?:price|promoPrice|discountedPrice)"\s*:\s*"?(\d{1,3}[.,]\d{2})"?""",
            RegexOption.IGNORE_CASE
        )
        embeddedProductRegex.findAll(rawHtml).forEach { match ->
            if (offers.size >= 20) return@forEach
            val rawName = cleanHtmlText(match.groupValues[1])
            val priceVal = match.groupValues[2].replace(",", ".").toDoubleOrNull()
            if (rawName.length >= 4 && !isJunkUiText(rawName) &&
                priceVal != null && priceVal in 0.15..250.0 &&
                seenTitles.add(rawName.lowercase(Locale.ROOT))
            ) {
                offers.add(
                    ScrapedWebsiteOffer(
                        productTitle = rawName.take(75),
                        priceEuro = priceVal,
                        priceLabel = String.format(Locale.ITALIAN, "€%.2f", priceVal),
                        regularPriceLabel = null,
                        promoBadge = "Sito",
                        sourceUrl = sourceUrl
                    )
                )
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

        // 3. Extract visible text segments containing Euro prices & promo indicators
        val bodyWithoutScripts = rawHtml
            .replace(Regex("""<script\b[^>]*>.*?</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("""<(br|p|div|li|tr|h[1-6]|article|section)[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""<[^>]+>"""), " ")

        val lines = decodeHtmlEntities(bodyWithoutScripts)
            .lineSequence()
            .map { it.replace(Regex("""\s+"""), " ").trim() }
            .filter { it.length in 4..160 }
            .toList()

        val euroPriceRegex = Regex("""(?:€\s*(\d{1,3}[.,]\d{2})|(\d{1,3}[.,]\d{2})\s*€)""")
        val badgeRegex = Regex("""(-\s?\d{1,2}\s?%|\b[23]x[12]\b|sottocosto|volantino|offerta|sconto)""", RegexOption.IGNORE_CASE)

        for (i in lines.indices) {
            if (offers.size >= 20) break
            val line = lines[i]
            val priceMatch = euroPriceRegex.find(line) ?: continue
            val rawPrice = (priceMatch.groupValues[1].ifBlank { priceMatch.groupValues[2] })
                .replace(",", ".")
            val priceVal = rawPrice.toDoubleOrNull()?.takeIf { it in 0.15..180.0 } ?: continue
            val priceLabel = String.format(Locale.ITALIAN, "€%.2f", priceVal)

            val candidateTitle = line
                .replace(euroPriceRegex, "")
                .replace(badgeRegex, "")
                .trim(' ', '-', '•', '|', ':', ',')
                .ifBlank {
                    lines.getOrNull(i - 1)
                        ?.takeIf { !euroPriceRegex.containsMatchIn(it) && it.length in 4..70 }
                        .orEmpty()
                }
                .take(75)
                .trim()

            if (candidateTitle.length < 4 || isJunkUiText(candidateTitle)) continue
            if (!seenTitles.add(candidateTitle.lowercase(Locale.ROOT))) continue

            val badge = badgeRegex.find(line)?.value?.uppercase(Locale.ROOT)
                ?: lines.getOrNull(i - 1)?.let { badgeRegex.find(it)?.value?.uppercase(Locale.ROOT) }
                ?: "Sito"

            offers.add(
                ScrapedWebsiteOffer(
                    productTitle = candidateTitle,
                    priceEuro = priceVal,
                    priceLabel = priceLabel,
                    regularPriceLabel = null,
                    promoBadge = badge,
                    sourceUrl = sourceUrl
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
        out: MutableList<ScrapedWebsiteOffer>,
        seenTitles: MutableSet<String>
    ) {
        if (jsonText.isBlank()) return
        runCatching {
            val trimmed = jsonText.trim()
            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { inspectJsonLdObject(it, sourceUrl, out, seenTitles) }
                }
            } else if (trimmed.startsWith("{")) {
                inspectJsonLdObject(JSONObject(trimmed), sourceUrl, out, seenTitles)
            }
        }
    }

    private fun inspectJsonLdObject(
        obj: JSONObject,
        sourceUrl: String,
        out: MutableList<ScrapedWebsiteOffer>,
        seenTitles: MutableSet<String>
    ) {
        if (out.size >= 20) return
        val type = obj.optString("@type", "").lowercase(Locale.ROOT)
        if ("product" in type) {
            val name = obj.optString("name", "").trim().take(80)
            val offersVal = obj.opt("offers")
            val offerObj = when (offersVal) {
                is JSONObject -> offersVal
                is JSONArray -> offersVal.optJSONObject(0)
                else -> null
            }
            val priceNum = offerObj?.optString("price", "")
                ?.replace(",", ".")
                ?.toDoubleOrNull()
                ?.takeIf { it in 0.15..250.0 }
            if (name.length >= 3 && priceNum != null && seenTitles.add(name.lowercase(Locale.ROOT))) {
                out.add(
                    ScrapedWebsiteOffer(
                        productTitle = name,
                        priceEuro = priceNum,
                        priceLabel = String.format(Locale.ITALIAN, "€%.2f", priceNum),
                        regularPriceLabel = null,
                        promoBadge = "Sito",
                        sourceUrl = sourceUrl
                    )
                )
            }
        }
        obj.optJSONArray("@graph")?.let { graph ->
            for (i in 0 until graph.length()) {
                graph.optJSONObject(i)?.let { inspectJsonLdObject(it, sourceUrl, out, seenTitles) }
            }
        }
        obj.optJSONArray("itemListElement")?.let { list ->
            for (i in 0 until list.length()) {
                val el = list.optJSONObject(i) ?: continue
                el.optJSONObject("item")?.let { inspectJsonLdObject(it, sourceUrl, out, seenTitles) }
                inspectJsonLdObject(el, sourceUrl, out, seenTitles)
            }
        }
    }

    private fun isJunkUiText(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return "cookie" in lower || "privacy" in lower || "javascript" in lower ||
            "accedi" in lower || "registrati" in lower || "carrello" == lower ||
            "spedizione" in lower && text.length < 22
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
