package com.example.data

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.os.Build
import com.example.model.LocationState
import com.example.model.NearbyPlace
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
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

private const val CACHE_TTL_MS = 10 * 60 * 1000L

class NearbyStoresService(private val context: Context) {

    private data class CachedEntry<T>(val value: T, val cachedAtMillis: Long)

    private val geocodeCache = ConcurrentHashMap<String, CachedEntry<LocationState>>()
    private val storesCache = ConcurrentHashMap<String, CachedEntry<List<NearbyPlace>>>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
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
            val url = "https://nominatim.openstreetmap.org/search?q=$encoded&format=json&limit=1&addressdetails=1"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "SpesaVicinoAndroid/1.0 (family-grocery-finder)")
                .header("Accept-Language", "it,en")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Ricerca indirizzo non riuscita (HTTP ${response.code}).")
                    )
                }
                val body = response.body?.string().orEmpty()
                val arr = JSONArray(body)
                if (arr.length() == 0) {
                    return@withContext Result.failure(
                        IllegalArgumentException("Nessuna località trovata per \"$clean\".")
                    )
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

                val loc = LocationState(
                    latitude = lat,
                    longitude = lon,
                    label = displayName,
                    isFromGps = false
                )
                geocodeCache[cacheKey] = CachedEntry(loc, System.currentTimeMillis())
                Result.success(loc)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun findNearbyStores(
        latitude: Double,
        longitude: Double,
        radiusMeters: Int = 2500
    ): Result<List<NearbyPlace>> = withContext(Dispatchers.IO) {
        val safeRadius = radiusMeters.coerceIn(500, 8000)
        val cacheKey = "${String.format(Locale.US, "%.3f,%.3f", latitude, longitude)}:$safeRadius"
        val now = System.currentTimeMillis()
        storesCache[cacheKey]?.let { entry ->
            if (now - entry.cachedAtMillis < CACHE_TTL_MS) {
                return@withContext Result.success(entry.value)
            }
        }
        val overpassQuery = """
            [out:json][timeout:15];
            (
              node["shop"~"^(supermarket|convenience|greengrocer|bakery|butcher|seafood|cheese|dairy|deli|organic|chemist|department_store|wholesale)$"](around:$safeRadius,$latitude,$longitude);
              way["shop"~"^(supermarket|convenience|greengrocer|bakery|butcher|seafood|cheese|dairy|deli|organic|chemist|department_store|wholesale)$"](around:$safeRadius,$latitude,$longitude);
            );
            out center tags 60;
        """.trimIndent()

        val endpoints = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter"
        )

        var lastError: Exception? = null
        for (endpoint in endpoints) {
            try {
                val formBody = FormBody.Builder()
                    .add("data", overpassQuery)
                    .build()
                val request = Request.Builder()
                    .url(endpoint)
                    .header("User-Agent", "SpesaVicinoAndroid/1.0")
                    .post(formBody)
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        lastError = IllegalStateException("Overpass API HTTP ${response.code}")
                        return@use
                    }
                    val body = response.body?.string().orEmpty()
                    val json = JSONObject(body)
                    val elements = json.optJSONArray("elements") ?: JSONArray()
                    val places = parseOverpassElements(elements, latitude, longitude)
                    storesCache[cacheKey] = CachedEntry(places, System.currentTimeMillis())
                    return@withContext Result.success(places)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        Result.failure(lastError ?: IllegalStateException("Impossibile contattare il servizio mappe."))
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
            val tags = el.optJSONObject("tags") ?: continue
            val shopType = tags.optString("shop", "supermarket").lowercase()
            val rawName = tags.optString("name", "").trim()
            val brand = tags.optString("brand", "").trim()
            val displayName = rawName.ifBlank { brand }.ifBlank { mapShopTypeToLabel(shopType) }

            val center = el.optJSONObject("center")
            val lat = el.optDouble("lat", Double.NaN).let {
                if (it.isNaN()) center?.optDouble("lat", Double.NaN) ?: Double.NaN else it
            }
            val lon = el.optDouble("lon", Double.NaN).let {
                if (it.isNaN()) center?.optDouble("lon", Double.NaN) ?: Double.NaN else it
            }
            if (lat.isNaN() || lon.isNaN()) continue

            val street = tags.optString("addr:street", "").trim()
            val houseNumber = tags.optString("addr:housenumber", "").trim()
            val city = tags.optString("addr:city", "").trim()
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
            val dedupeKey = "${displayName.lowercase()}_${distance / 40}"
            if (!seenKeys.add(dedupeKey)) continue

            result.add(
                NearbyPlace(
                    osmId = "${el.optString("type", "node")}_${el.optLong("id", i.toLong())}",
                    name = displayName,
                    brand = brand.ifBlank { displayName },
                    shopType = shopType,
                    shopTypeLabel = mapShopTypeToLabel(shopType),
                    address = address,
                    latitude = lat,
                    longitude = lon,
                    distanceMeters = distance,
                    openingHours = tags.optString("opening_hours", "").trim().ifBlank { null }
                )
            )
        }

        return result.sortedBy { it.distanceMeters }.take(25)
    }

    private fun mapShopTypeToLabel(type: String): String = when (type) {
        "supermarket" -> "Supermercato"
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
