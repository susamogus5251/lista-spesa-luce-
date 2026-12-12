package com.example.data

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.os.Build
import android.util.Log
import com.example.model.LocationState
import com.example.model.NearbyPlace
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dispatcher
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAG = "NearbyStoresService"
private const val CACHE_TTL_MS = 10 * 60 * 1000L

class NearbyStoresService(private val context: Context) {

    private data class CachedEntry<T>(val value: T, val cachedAtMillis: Long)

    private val geocodeCache = ConcurrentHashMap<String, CachedEntry<LocationState>>()
    private val storesCache = ConcurrentHashMap<String, CachedEntry<List<NearbyPlace>>>()

    private val client = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 10
            }
        )
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(14, TimeUnit.SECONDS)
        .build()

    private val fusedLocationClient by lazy {
        LocationServices.getFusedLocationProviderClient(context.applicationContext)
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchCurrentDeviceLocation(): Result<LocationState> = withContext(Dispatchers.IO) {
        try {
            val tokenSource = CancellationTokenSource()
            val location = fusedLocationClient.getCurrentLocation(
                Priority.PRIORITY_BALANCED_POWER_ACCURACY,
                tokenSource.token
            ).await() ?: fusedLocationClient.lastLocation.await()

            if (location != null) {
                val placeLabel = reverseGeocodeLabel(location.latitude, location.longitude)
                    ?: "Posizione attuale (${String.format(Locale.US, "%.4f, %.4f", location.latitude, location.longitude)})"
                Result.success(
                    LocationState(
                        latitude = location.latitude,
                        longitude = location.longitude,
                        label = placeLabel,
                        isFromGps = true
                    )
                )
            } else {
                Result.failure(
                    IllegalStateException("Posizione GPS non ancora disponibile sul dispositivo. Inserisci una città o indirizzo manualmente.")
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Result.failure(IllegalStateException("Permesso posizione non concesso."))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun reverseGeocodeLabel(lat: Double, lon: Double): String? {
        return try {
            if (!Geocoder.isPresent()) return null
            val geocoder = Geocoder(context.applicationContext, Locale.ITALIAN)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    geocoder.getFromLocation(lat, lon, 1) { addresses ->
                        val addr = addresses.firstOrNull()
                        val label = listOfNotNull(
                            addr?.thoroughfare,
                            addr?.locality ?: addr?.subAdminArea
                        ).distinct().joinToString(", ").ifBlank { null }
                        if (cont.isActive) cont.resume(label)
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                val addr = geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
                listOfNotNull(
                    addr?.thoroughfare,
                    addr?.locality ?: addr?.subAdminArea
                ).distinct().joinToString(", ").ifBlank { null }
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun searchLocationByQuery(query: String): Result<LocationState> = withContext(Dispatchers.IO) {
        try {
            val clean = query.trim()
            require(clean.isNotEmpty()) { "Inserisci una città o un indirizzo." }
            val cacheKey = clean.lowercase(Locale.ROOT)
            val now = System.currentTimeMillis()
            geocodeCache[cacheKey]?.let { entry ->
                if (now - entry.cachedAtMillis < CACHE_TTL_MS) {
                    return@withContext Result.success(entry.value)
                }
            }

            val encoded = URLEncoder.encode(clean, "UTF-8")
            val nominatimUrl = "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=1&addressdetails=1"
            val nominatimResult = runCatching {
                val request = Request.Builder()
                    .url(nominatimUrl)
                    .header("User-Agent", "SpesaVicinoAndroid/1.0 (family-grocery-finder)")
                    .header("Accept", "application/json")
                    .header("Accept-Language", "it,en")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("Servizio mappe temporaneamente non disponibile (HTTP ${response.code}).")
                    }
                    val body = response.body?.string().orEmpty().trim()
                    if (!body.startsWith("[")) {
                        throw IllegalStateException("Risposta non valida dal servizio di geocodifica.")
                    }
                    val arr = JSONArray(body)
                    if (arr.length() == 0) {
                        throw IllegalArgumentException("Nessuna località trovata per \"$clean\".")
                    }
                    val first = arr.getJSONObject(0)
                    val lat = first.getString("lat").toDouble()
                    val lon = first.getString("lon").toDouble()
                    val displayName = first.optString("display_name", clean)
                        .split(",")
                        .take(2)
                        .joinToString(",")
                        .trim()
                        .ifBlank { clean }
                    LocationState(lat, lon, displayName, isFromGps = false)
                }
            }

            val location = nominatimResult.getOrElse { primaryErr ->
                if (primaryErr is IllegalArgumentException) {
                    // Double-check Photon before reporting not found
                    searchLocationViaPhoton(clean)
                        ?: return@withContext Result.failure(primaryErr)
                } else {
                    Log.w(TAG, "Nominatim search failed, trying Photon fallback", primaryErr)
                    searchLocationViaPhoton(clean)
                        ?: return@withContext Result.failure(
                            IllegalStateException("Impossibile trovare la località al momento. Riprova tra poco.")
                        )
                }
            }

            geocodeCache[cacheKey] = CachedEntry(location, System.currentTimeMillis())
            Result.success(location)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException(
                    e.localizedMessage?.takeIf { !it.contains("<?xml", ignoreCase = true) }
                        ?: "Errore durante la ricerca della località."
                )
            )
        }
    }

    private fun searchLocationViaPhoton(query: String): LocationState? {
        return runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://photon.komoot.io/api/?q=$encoded&limit=1&lang=it"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "SpesaVicinoAndroid/1.0")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                val body = response.body?.string().orEmpty().trim()
                if (!body.startsWith("{")) return@runCatching null
                val root = JSONObject(body)
                val features = root.optJSONArray("features") ?: return@runCatching null
                if (features.length() == 0) return@runCatching null
                val first = features.getJSONObject(0)
                val coords = first.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return@runCatching null
                if (coords.length() < 2) return@runCatching null
                val lon = coords.getDouble(0)
                val lat = coords.getDouble(1)
                val props = first.optJSONObject("properties")
                val label = listOfNotNull(
                    props?.optString("name", "")?.takeIf { it.isNotBlank() },
                    props?.optString("city", "")?.takeIf { it.isNotBlank() }
                        ?: props?.optString("county", "")?.takeIf { it.isNotBlank() }
                ).distinct().joinToString(", ").ifBlank { query }
                LocationState(latitude = lat, longitude = lon, label = label, isFromGps = false)
            }
        }.getOrNull()
    }

    private fun computeBoundingBox(
        latitude: Double,
        longitude: Double,
        radiusMeters: Int
    ): Array<Double> {
        val latDelta = radiusMeters / 111_320.0
        val cosLat = cos(Math.toRadians(latitude)).coerceAtLeast(0.15)
        val lonDelta = radiusMeters / (111_320.0 * cosLat)
        val south = (latitude - latDelta).coerceIn(-89.0, 89.0)
        val north = (latitude + latDelta).coerceIn(-89.0, 89.0)
        val west = (longitude - lonDelta).coerceIn(-179.9, 179.9)
        val east = (longitude + lonDelta).coerceIn(-179.9, 179.9)
        return arrayOf(south, west, north, east)
    }

    internal fun buildOverpassQuery(
        latitude: Double,
        longitude: Double,
        radiusMeters: Int,
        includeSmallShops: Boolean = true
    ): String {
        val latStr = String.format(Locale.US, "%.5f", latitude)
        val lonStr = String.format(Locale.US, "%.5f", longitude)
        val shopRegex = if (includeSmallShops) {
            "^(supermarket|hypermarket|mall|department_store|wholesale|discount|convenience|greengrocer|bakery|butcher|seafood|deli|cheese|dairy|organic|chemist|general|variety_store|frozen_food|beverages|farm)$"
        } else {
            "^(supermarket|hypermarket|mall|department_store|wholesale|discount|convenience|chemist|general|variety_store)$"
        }
        val limit = if (includeSmallShops) 200 else 250
        return """
            [out:json][timeout:14];
            (
              nwr["shop"~"$shopRegex"](around:$radiusMeters,$latStr,$lonStr);
              nwr["amenity"="marketplace"](around:$radiusMeters,$latStr,$lonStr);
              nwr["landuse"="retail"]["name"](around:$radiusMeters,$latStr,$lonStr);
              nwr["building"~"^(retail|commercial)$"]["name"~"(centro commerciale|iper|supermerc|market|galleria|parco commerciale|bennet|esselunga|conad|coop|carrefour|lidl|eurospin|aldi|penny|gulliver|unes|tigros|famila|gigante|galassia|oasi)",i](around:$radiusMeters,$latStr,$lonStr);
            );
            out center tags $limit;
        """.trimIndent()
    }

    suspend fun findNearbyStores(
        latitude: Double,
        longitude: Double,
        radiusMeters: Int = 5000
    ): Result<List<NearbyPlace>> = withContext(Dispatchers.IO) {
        val safeRadius = radiusMeters.coerceIn(1000, 100_000)
        val cacheKey = "${String.format(Locale.US, "%.3f,%.3f", latitude, longitude)}:$safeRadius"
        val now = System.currentTimeMillis()
        storesCache[cacheKey]?.let { entry ->
            if (now - entry.cachedAtMillis < CACHE_TTL_MS) {
                return@withContext Result.success(entry.value)
            }
        }

        val localRadius = minOf(safeRadius, 18_000)
        val localDetailedQuery = buildOverpassQuery(latitude, longitude, localRadius, includeSmallShops = true)
        val wideQuery = if (safeRadius > 18_000) {
            buildOverpassQuery(latitude, longitude, safeRadius, includeSmallShops = false)
        } else {
            null
        }

        val endpoints = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://lz4.overpass-api.de/api/interpreter",
            "https://z.overpass-api.de/api/interpreter",
            "https://overpass.private.coffee/api/interpreter"
        )

        var lastError: Exception? = null
        val maxAcceptRadius = (safeRadius * 1.15).toInt()

        val places = coroutineScope {
            val resultChannel = Channel<Pair<String, List<NearbyPlace>>>(capacity = Channel.UNLIMITED)

            suspend fun runOverpassQuery(endpoint: String, query: String, tag: String) {
                try {
                    val formBody = FormBody.Builder()
                        .add("data", query)
                        .build()
                    val request = Request.Builder()
                        .url(endpoint)
                        .header("User-Agent", "SpesaVicinoAndroid/1.0 (family-grocery-finder)")
                        .header("Accept", "application/json, text/xml;q=0.8")
                        .post(formBody)
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            lastError = IllegalStateException("Servizio mappe HTTP ${response.code}")
                        } else {
                            val parsed = parseOverpassResponseBody(
                                response.body?.string().orEmpty(),
                                latitude,
                                longitude
                            ).filter { it.distanceMeters <= maxAcceptRadius }
                            if (parsed.isNotEmpty()) {
                                resultChannel.trySend(tag to parsed)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Overpass endpoint $endpoint ($tag) failed: ${e.message}")
                    lastError = e
                }
            }

            // Local tier (<= 18km) on mirrors 0 & 2; wide tier (> 18km) on mirrors 1 & 3 (or all local if <= 18km)
            val overpassJobs = if (wideQuery != null) {
                listOf(
                    async { runOverpassQuery(endpoints[0], localDetailedQuery, "overpass_local") },
                    async { runOverpassQuery(endpoints[2], localDetailedQuery, "overpass_local") },
                    async { runOverpassQuery(endpoints[1], wideQuery, "overpass_wide") },
                    async { runOverpassQuery(endpoints[3], wideQuery, "overpass_wide") }
                )
            } else {
                endpoints.map { endpoint ->
                    async { runOverpassQuery(endpoint, localDetailedQuery, "overpass_local") }
                }
            }

            val photonJob = async {
                val photonStores = runCatching {
                    findNearbyStoresViaPhoton(latitude, longitude, safeRadius)
                }.getOrDefault(emptyList())
                if (photonStores.isNotEmpty()) {
                    resultChannel.trySend("photon" to photonStores)
                }
            }

            val nominatimJob = async {
                val nomStores = runCatching {
                    findNearbyStoresViaNominatim(latitude, longitude, safeRadius)
                }.getOrDefault(emptyList())
                if (nomStores.isNotEmpty()) {
                    resultChannel.trySend("nominatim" to nomStores)
                }
            }

            val allJobs = overpassJobs + listOf(photonJob, nominatimJob)
            val reaper = async {
                allJobs.forEach { runCatching { it.await() } }
                resultChannel.close()
            }

            val collectedLists = mutableListOf<List<NearbyPlace>>()
            var gotLocalOverpass = false
            var gotWideOverpass = wideQuery == null
            var gotPhoton = false
            var gotNominatim = false

            // Collect and merge from Overpass (local + wide), Photon, and Nominatim for max coverage
            withTimeoutOrNull(5_500L) {
                for ((source, list) in resultChannel) {
                    if (list.isNotEmpty()) {
                        collectedLists.add(list)
                    }
                    when (source) {
                        "overpass_local" -> gotLocalOverpass = true
                        "overpass_wide" -> gotWideOverpass = true
                        "photon" -> gotPhoton = true
                        "nominatim" -> gotNominatim = true
                    }
                    if (gotLocalOverpass && gotWideOverpass && (gotPhoton || gotNominatim)) {
                        break
                    }
                }
            }

            // If nothing arrived yet within 5.5s, allow an extra window for slow networks
            if (collectedLists.isEmpty()) {
                withTimeoutOrNull(7_000L) {
                    for ((_, list) in resultChannel) {
                        if (list.isNotEmpty()) {
                            collectedLists.add(list)
                            break
                        }
                    }
                }
            }

            reaper.cancel()
            allJobs.forEach { it.cancel() }
            resultChannel.close()

            mergeAndDedupePlaces(collectedLists.flatten(), maxResults = 100)
        }

        if (places.isNotEmpty()) {
            storesCache[cacheKey] = CachedEntry(places, System.currentTimeMillis())
            return@withContext Result.success(places)
        }

        // Reuse stale cache if network temporarily blipped
        storesCache[cacheKey]?.let { stale ->
            if (stale.value.isNotEmpty()) {
                return@withContext Result.success(stale.value)
            }
        }

        if (lastError == null) {
            // Endpoints succeeded cleanly with 0 stores in this area
            return@withContext Result.success(emptyList())
        }

        val friendlyMessage = when {
            lastError?.message?.contains("timeout", ignoreCase = true) == true ->
                "Il servizio mappe è momentaneamente lento. Riprova tra qualche secondo."
            else ->
                "Impossibile caricare i negozi vicini dal servizio mappe al momento. Riprova tra poco."
        }
        Result.failure(IllegalStateException(friendlyMessage))
    }

    internal fun parseOverpassResponseBody(
        rawBody: String,
        userLat: Double,
        userLon: Double
    ): List<NearbyPlace> {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) {
            throw IllegalStateException("Risposta vuota dal servizio mappe.")
        }

        if (trimmed.startsWith("{")) {
            val json = JSONObject(trimmed)
            val remark = json.optString("remark", "").trim()
            val elements = json.optJSONArray("elements")
            if (elements == null || (elements.length() == 0 && remark.isNotBlank())) {
                throw IllegalStateException(
                    remark.ifBlank { "Errore temporaneo del servizio mappe." }
                )
            }
            return parseOverpassElements(elements, userLat, userLon)
        }

        if (trimmed.startsWith("<")) {
            return parseOverpassXmlResponse(trimmed, userLat, userLon)
        }

        throw IllegalStateException("Formato risposta non riconosciuto dal servizio mappe.")
    }

    private fun parseOverpassXmlResponse(
        xmlBody: String,
        userLat: Double,
        userLon: Double
    ): List<NearbyPlace> {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xmlBody))

        var isOsmDocument = false
        var remarkText: String? = null
        val collectedPlaces = mutableListOf<NearbyPlace>()
        val seenKeys = mutableSetOf<String>()

        var currentType: String? = null
        var currentId: String? = null
        var currentLat: Double = Double.NaN
        var currentLon: Double = Double.NaN
        val currentTags = mutableMapOf<String, String>()

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.lowercase(Locale.ROOT)) {
                        "osm" -> isOsmDocument = true
                        "remark" -> {
                            remarkText = runCatching { parser.nextText() }.getOrNull()?.trim()
                        }
                        "node", "way", "relation" -> {
                            currentType = parser.name.lowercase(Locale.ROOT)
                            currentId = parser.getAttributeValue(null, "id") ?: "${collectedPlaces.size}"
                            currentLat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: Double.NaN
                            currentLon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: Double.NaN
                            currentTags.clear()
                        }
                        "center" -> {
                            if (currentType != null) {
                                if (currentLat.isNaN()) {
                                    currentLat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: Double.NaN
                                }
                                if (currentLon.isNaN()) {
                                    currentLon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: Double.NaN
                                }
                            }
                        }
                        "tag" -> {
                            if (currentType != null) {
                                val k = parser.getAttributeValue(null, "k")
                                val v = parser.getAttributeValue(null, "v")
                                if (!k.isNullOrBlank() && v != null) {
                                    currentTags[k] = v
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tagName = parser.name.lowercase(Locale.ROOT)
                    if (tagName == currentType && currentTags.isNotEmpty()) {
                        buildPlaceFromTags(
                            osmId = "${currentType}_${currentId ?: collectedPlaces.size}",
                            tags = currentTags,
                            lat = currentLat,
                            lon = currentLon,
                            userLat = userLat,
                            userLon = userLon,
                            seenKeys = seenKeys
                        )?.let { collectedPlaces.add(it) }
                        currentType = null
                        currentId = null
                        currentLat = Double.NaN
                        currentLon = Double.NaN
                        currentTags.clear()
                    }
                }
            }
            eventType = parser.next()
        }

        if (!isOsmDocument || (!remarkText.isNullOrBlank() && collectedPlaces.isEmpty())) {
            throw IllegalStateException(
                remarkText?.takeIf { it.isNotBlank() }
                    ?: "Il servizio mappe ha restituito un errore XML/HTML temporaneo."
            )
        }

        return mergeAndDedupePlaces(collectedPlaces, maxResults = 150)
    }

    private suspend fun findNearbyStoresViaPhoton(
        userLat: Double,
        userLon: Double,
        radiusMeters: Int
    ): List<NearbyPlace> = coroutineScope {
        val queries = listOf(
            "supermercato",
            "ipermercato",
            "centro commerciale",
            "iper",
            "alimentari",
            "discount",
            "panificio",
            "ortofrutta"
        )
        val perQueryLists = queries.map { q ->
            async(Dispatchers.IO) {
                runCatching {
                    val encoded = URLEncoder.encode(q, "UTF-8")
                    val url = "https://photon.komoot.io/api/?q=$encoded&lat=$userLat&lon=$userLon&limit=45&lang=it"
                    val request = Request.Builder()
                        .url(url)
                        .header("User-Agent", "SpesaVicinoAndroid/1.0")
                        .header("Accept", "application/json")
                        .get()
                        .build()

                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use emptyList()
                        val body = response.body?.string().orEmpty().trim()
                        if (!body.startsWith("{")) return@use emptyList()
                        parsePhotonStoresJson(body, userLat, userLon, radiusMeters)
                    }
                }.getOrDefault(emptyList())
            }
        }
        mergeAndDedupePlaces(perQueryLists.flatMap { it.await() }, maxResults = 100)
    }

    private suspend fun findNearbyStoresViaNominatim(
        userLat: Double,
        userLon: Double,
        radiusMeters: Int
    ): List<NearbyPlace> = coroutineScope {
        val (south, west, north, east) = computeBoundingBox(userLat, userLon, radiusMeters)
        val viewbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", west, north, east, south)
        val queries = listOf("supermarket", "centro commerciale", "iper")
        val perQuery = queries.map { q ->
            async(Dispatchers.IO) {
                runCatching {
                    val encoded = URLEncoder.encode(q, "UTF-8")
                    val url = "https://nominatim.openstreetmap.org/search?q=$encoded&format=jsonv2&bounded=1&viewbox=$viewbox&limit=40&extratags=1"
                    val request = Request.Builder()
                        .url(url)
                        .header("User-Agent", "SpesaVicinoAndroid/1.0 (family-grocery-finder)")
                        .header("Accept", "application/json")
                        .header("Accept-Language", "it,en")
                        .get()
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use emptyList()
                        val body = response.body?.string().orEmpty().trim()
                        if (!body.startsWith("[")) return@use emptyList()
                        val arr = JSONArray(body)
                        val results = mutableListOf<NearbyPlace>()
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val lat = obj.optString("lat", "").toDoubleOrNull() ?: continue
                            val lon = obj.optString("lon", "").toDoubleOrNull() ?: continue
                            val distance = haversineMeters(userLat, userLon, lat, lon)
                            if (distance > (radiusMeters * 1.15).toInt()) continue
                            val rawName = obj.optString("name", "").trim()
                                .ifBlank { obj.optString("display_name", "").substringBefore(",").trim() }
                            if (rawName.isBlank()) continue
                            val extratags = obj.optJSONObject("extratags")
                            val rawType = extratags?.optString("shop", "")?.takeIf { it.isNotBlank() }
                                ?: obj.optString("type", "supermarket")
                            val type = inferRetailShopType(rawType, rawName)
                            val osmSite = extratags?.optString("website", "")?.takeIf { it.isNotBlank() }
                                ?: extratags?.optString("contact:website", "")?.takeIf { it.isNotBlank() }
                            val address = obj.optString("display_name", "")
                                .split(",")
                                .drop(1)
                                .take(2)
                                .joinToString(",")
                                .trim()
                                .ifBlank { "Nelle vicinanze" }
                            val brand = extratags?.optString("brand", "")?.takeIf { it.isNotBlank() } ?: rawName
                            val place = NearbyPlace(
                                osmId = "nom_${obj.optLong("osm_id", i.toLong())}",
                                name = rawName,
                                brand = brand,
                                shopType = type,
                                shopTypeLabel = mapShopTypeToLabel(type),
                                address = address,
                                latitude = lat,
                                longitude = lon,
                                distanceMeters = distance,
                                openingHours = extratags?.optString("opening_hours", "")?.takeIf { it.isNotBlank() },
                                websiteUrl = null
                            )
                            results.add(
                                place.copy(
                                    websiteUrl = StoreWebsiteResolver.normalizeUrl(osmSite)
                                        ?: StoreWebsiteResolver.resolvePrimaryWebsiteUrl(place)
                                )
                            )
                        }
                        results
                    }
                }.getOrDefault(emptyList())
            }
        }
        mergeAndDedupePlaces(perQuery.flatMap { it.await() }, maxResults = 100)
    }

    internal fun parsePhotonStoresJson(
        rawBody: String,
        userLat: Double,
        userLon: Double,
        radiusMeters: Int,
        seenKeys: MutableSet<String> = mutableSetOf()
    ): List<NearbyPlace> {
        val root = JSONObject(rawBody)
        val features = root.optJSONArray("features") ?: return emptyList()
        val result = mutableListOf<NearbyPlace>()
        val maxDist = (radiusMeters * 1.15).toInt()
        for (i in 0 until features.length()) {
            val feat = features.optJSONObject(i) ?: continue
            val coords = feat.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
            if (coords.length() < 2) continue
            val lon = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue
            val distance = haversineMeters(userLat, userLon, lat, lon)
            if (distance > maxDist) continue

            val props = feat.optJSONObject("properties") ?: continue
            val osmKey = props.optString("osm_key", "").lowercase(Locale.ROOT)
            val osmValue = props.optString("osm_value", "supermarket").lowercase(Locale.ROOT)
            val rawName = props.optString("name", "").trim()
            val allowedAmenity = osmKey == "amenity" && osmValue in setOf("marketplace", "food_court")
            val allowedRetailStructure = (osmKey == "landuse" && osmValue == "retail") ||
                (osmKey == "building" && osmValue in setOf("retail", "commercial", "yes") && looksLikeShoppingPlace(rawName))
            if (osmKey.isNotBlank() && osmKey != "shop" && !allowedAmenity && !allowedRetailStructure) continue

            val shopType = inferRetailShopType(osmValue, rawName)
            val name = rawName.ifBlank { mapShopTypeToLabel(shopType) }
            val street = props.optString("street", "").trim()
            val house = props.optString("housenumber", "").trim()
            val city = props.optString("city", "").trim()
                .ifBlank { props.optString("locality", "").trim() }
                .ifBlank { props.optString("district", "").trim() }
            val address = buildString {
                if (street.isNotBlank()) {
                    append(street)
                    if (house.isNotBlank()) append(" $house")
                }
                if (city.isNotBlank()) {
                    if (isNotEmpty()) append(", ")
                    append(city)
                }
            }.ifBlank { "Nelle vicinanze" }

            // Coordinate-aware dedupe key so identical chain names at the same distance in opposite directions are kept
            val latBucket = (lat * 1000.0).roundToInt()
            val lonBucket = (lon * 1000.0).roundToInt()
            val dedupeKey = "${name.lowercase(Locale.ROOT)}_${latBucket}_$lonBucket"
            if (!seenKeys.add(dedupeKey)) continue

            val osmType = props.optString("osm_type", "N")
            val osmIdVal = props.optLong("osm_id", i.toLong())
            val place = NearbyPlace(
                osmId = "photon_${osmType}_$osmIdVal",
                name = name,
                brand = name,
                shopType = shopType,
                shopTypeLabel = mapShopTypeToLabel(shopType),
                address = address,
                latitude = lat,
                longitude = lon,
                distanceMeters = distance,
                openingHours = null,
                websiteUrl = null
            )
            result.add(place.copy(websiteUrl = StoreWebsiteResolver.resolvePrimaryWebsiteUrl(place)))
        }
        return result
    }

    private fun parseOverpassElements(
        elements: JSONArray,
        userLat: Double,
        userLon: Double
    ): List<NearbyPlace> {
        val seenKeys = mutableSetOf<String>()
        val result = mutableListOf<NearbyPlace>()

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val tagsObj = el.optJSONObject("tags") ?: continue
            val tags = mutableMapOf<String, String>()
            val keysIter = tagsObj.keys()
            while (keysIter.hasNext()) {
                val key = keysIter.next()
                tags[key] = tagsObj.optString(key, "")
            }

            val center = el.optJSONObject("center")
            val lat = el.optDouble("lat", Double.NaN).let {
                if (it.isNaN()) center?.optDouble("lat", Double.NaN) ?: Double.NaN else it
            }
            val lon = el.optDouble("lon", Double.NaN).let {
                if (it.isNaN()) center?.optDouble("lon", Double.NaN) ?: Double.NaN else it
            }

            buildPlaceFromTags(
                osmId = "${el.optString("type", "node")}_${el.optLong("id", i.toLong())}",
                tags = tags,
                lat = lat,
                lon = lon,
                userLat = userLat,
                userLon = userLon,
                seenKeys = seenKeys
            )?.let { result.add(it) }
        }

        return mergeAndDedupePlaces(result, maxResults = 150)
    }

    private fun buildPlaceFromTags(
        osmId: String,
        tags: Map<String, String>,
        lat: Double,
        lon: Double,
        userLat: Double,
        userLon: Double,
        seenKeys: MutableSet<String>
    ): NearbyPlace? {
        if (lat.isNaN() || lon.isNaN()) return null
        val rawName = tags["name"]?.trim().orEmpty()
        val brand = tags["brand"]?.trim().orEmpty()
            .ifBlank { tags["operator"]?.trim().orEmpty() }

        val rawType = tags["shop"]?.trim()?.lowercase(Locale.ROOT)?.ifBlank { null }
            ?: tags["amenity"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it == "marketplace" }
            ?: tags["landuse"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it == "retail" }
            ?: tags["building"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in setOf("retail", "commercial") }
            ?: "supermarket"

        val shopType = inferRetailShopType(rawType, rawName.ifBlank { brand })
        val displayName = rawName.ifBlank { brand }.ifBlank { mapShopTypeToLabel(shopType) }

        val street = tags["addr:street"]?.trim().orEmpty()
        val houseNumber = tags["addr:housenumber"]?.trim().orEmpty()
        val city = tags["addr:city"]?.trim().orEmpty()
            .ifBlank { tags["addr:town"]?.trim().orEmpty() }
            .ifBlank { tags["addr:village"]?.trim().orEmpty() }
            .ifBlank { tags["addr:suburb"]?.trim().orEmpty() }
        val address = buildString {
            if (street.isNotBlank()) {
                append(street)
                if (houseNumber.isNotBlank()) append(" $houseNumber")
            }
            if (city.isNotBlank()) {
                if (isNotEmpty()) append(", ")
                append(city)
            }
        }.ifBlank { "Nelle vicinanze" }

        val distance = haversineMeters(userLat, userLon, lat, lon)
        val latBucket = (lat * 1000.0).roundToInt()
        val lonBucket = (lon * 1000.0).roundToInt()
        val dedupeKey = "${displayName.lowercase(Locale.ROOT)}_${latBucket}_$lonBucket"
        if (!seenKeys.add(dedupeKey)) return null

        val osmWebsite = StoreWebsiteResolver.normalizeUrl(
            tags["website"]
                ?: tags["contact:website"]
                ?: tags["brand:website"]
                ?: tags["url"]
                ?: tags["contact:url"]
        )

        val basePlace = NearbyPlace(
            osmId = osmId,
            name = displayName,
            brand = brand.ifBlank { displayName },
            shopType = shopType,
            shopTypeLabel = mapShopTypeToLabel(shopType),
            address = address,
            latitude = lat,
            longitude = lon,
            distanceMeters = distance,
            openingHours = tags["opening_hours"]?.trim()?.ifBlank { null },
            websiteUrl = osmWebsite
        )
        return basePlace.copy(
            websiteUrl = osmWebsite ?: StoreWebsiteResolver.resolvePrimaryWebsiteUrl(basePlace)
        )
    }

    internal fun mergeAndDedupePlaces(
        places: List<NearbyPlace>,
        maxResults: Int = 100
    ): List<NearbyPlace> {
        if (places.isEmpty()) return emptyList()
        val merged = mutableListOf<NearbyPlace>()
        val sortedCandidates = places.sortedWith(
            compareBy<NearbyPlace> { it.distanceMeters }
                .thenByDescending { it.websiteUrl != null }
                .thenByDescending { it.openingHours != null }
        )

        for (candidate in sortedCandidates) {
            val candNorm = normalizePlaceKey(candidate.name)
            val candBrand = normalizePlaceKey(candidate.brand)
            val existingIdx = merged.indexOfFirst { existing ->
                if (existing.osmId == candidate.osmId) return@indexOfFirst true
                val gapMeters = haversineMeters(
                    existing.latitude,
                    existing.longitude,
                    candidate.latitude,
                    candidate.longitude
                )
                if (gapMeters > 140) return@indexOfFirst false
                val exNorm = normalizePlaceKey(existing.name)
                val exBrand = normalizePlaceKey(existing.brand)
                val nameMatch = (candNorm.isNotEmpty() && exNorm.isNotEmpty() &&
                    (candNorm == exNorm || candNorm in exNorm || exNorm in candNorm)) ||
                    (candBrand.length >= 3 && exBrand.length >= 3 &&
                        (candBrand == exBrand || candBrand in exBrand || exBrand in candBrand))
                nameMatch
            }
            if (existingIdx < 0) {
                merged.add(candidate)
            } else {
                val existing = merged[existingIdx]
                merged[existingIdx] = pickRicherPlace(existing, candidate)
            }
        }
        return merged.sortedBy { it.distanceMeters }.take(maxResults)
    }

    private fun pickRicherPlace(a: NearbyPlace, b: NearbyPlace): NearbyPlace {
        fun score(p: NearbyPlace): Int {
            var s = 0
            if (!p.osmId.startsWith("photon_") && !p.osmId.startsWith("nom_")) s += 4
            if (p.websiteUrl != null) s += 3
            if (p.openingHours != null) s += 2
            if (p.address != "Nelle vicinanze") s += 2
            if (p.shopType !in setOf("retail", "commercial", "yes")) s += 1
            return s
        }
        val best = if (score(b) > score(a)) b else a
        val other = if (best === a) b else a
        return best.copy(
            websiteUrl = best.websiteUrl ?: other.websiteUrl,
            openingHours = best.openingHours ?: other.openingHours,
            address = if (best.address == "Nelle vicinanze") other.address else best.address
        )
    }

    private fun normalizePlaceKey(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace("à", "a")
            .replace("è", "e")
            .replace("é", "e")
            .replace("ì", "i")
            .replace("ò", "o")
            .replace("ù", "u")
            .replace(Regex("[^a-z0-9]"), "")

    private fun looksLikeShoppingPlace(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        if (lower.isBlank()) return false
        return listOf(
            "centro commerciale", "parco commerciale", "galleria", "retail", "shopping",
            "iper", "supermerc", "market", "discount", "alimentar", "bennet", "esselunga",
            "conad", "coop", "carrefour", "lidl", "eurospin", "aldi", "penny", "gulliver",
            "unes", "tigros", "famila", "gigante", "galassia", "oasi", "md ", "dpi", "ekom"
        ).any { it in lower }
    }

    private fun inferRetailShopType(rawType: String, name: String): String {
        val type = rawType.lowercase(Locale.ROOT)
        val lowerName = name.lowercase(Locale.ROOT)
        return when {
            type in setOf("retail", "commercial", "yes") -> when {
                listOf("centro commerciale", "parco commerciale", "galleria", "shopping", "mall").any { it in lowerName } -> "mall"
                "iper" in lowerName -> "hypermarket"
                else -> "supermarket"
            }
            type == "supermarket" && "iper" in lowerName -> "hypermarket"
            else -> type
        }
    }

    private fun mapShopTypeToLabel(type: String): String = when (type) {
        "supermarket" -> "Supermercato"
        "hypermarket" -> "Ipermercato"
        "mall" -> "Centro Commerciale"
        "discount" -> "Discount"
        "convenience" -> "Alimentari"
        "greengrocer" -> "Ortofrutta"
        "bakery" -> "Panificio"
        "butcher" -> "Macelleria"
        "seafood" -> "Pescheria"
        "cheese", "dairy" -> "Latteria & Formaggi"
        "deli" -> "Gastronomia"
        "organic" -> "Negozio Bio"
        "chemist" -> "Casa & Igiene"
        "department_store" -> "Grande Magazzino"
        "wholesale" -> "Ingrosso / Cash & Carry"
        "marketplace" -> "Mercato"
        "general", "variety_store" -> "Emporio & Spesa"
        "frozen_food" -> "Surgelati"
        "beverages" -> "Bevande"
        "farm" -> "Spaccio Agricolo"
        else -> "Negozio Alimentari"
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return (r * c).roundToInt()
    }
}
