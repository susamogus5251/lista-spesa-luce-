package com.example.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.model.LocationState
import com.example.model.StoreProductGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

internal object OsmTileCache {
    private val cache = LruCache<String, ImageBitmap>(256)
    private val failedTiles = ConcurrentHashMap<String, Long>()
    private val client = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 12
            }
        )
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    fun getCached(z: Int, x: Int, y: Int): ImageBitmap? = cache.get("$z/$x/$y")

    internal fun buildTileUrls(z: Int, x: Int, y: Int): List<String> {
        val sub = arrayOf("a", "b", "c")[((x + y).let { if (it < 0) -it else it }) % 3]
        return listOf(
            "https://tile.openstreetmap.org/$z/$x/$y.png",
            "https://$sub.tile.openstreetmap.fr/osmfr/$z/$x/$y.png",
            "https://$sub.tile.openstreetmap.fr/hot/$z/$x/$y.png",
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/$z/$y/$x"
        )
    }

    suspend fun fetchTile(z: Int, x: Int, y: Int): ImageBitmap? {
        val key = "$z/$x/$y"
        cache.get(key)?.let { return it }
        val lastFail = failedTiles[key]
        if (lastFail != null && System.currentTimeMillis() - lastFail < 8_000L) {
            return null
        }

        val urls = buildTileUrls(z, x, y)

        return withContext(Dispatchers.IO) {
            for (url in urls) {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header(
                            "User-Agent",
                            "SpesaVicinoAndroid/1.0 (https://github.com/susamogus5251/lista-spesa-luce-)"
                        )
                        .header("Accept", "image/png,image/jpeg,image/*;q=0.8")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val contentType = resp.header("Content-Type").orEmpty()
                        if (resp.isSuccessful && (contentType.isBlank() || contentType.startsWith("image/", ignoreCase = true))) {
                            val bytes = resp.body?.bytes()
                            if (bytes != null && bytes.size > 100) {
                                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                if (bmp != null && bmp.width >= 128 && bmp.height >= 128) {
                                    val img = bmp.asImageBitmap()
                                    cache.put(key, img)
                                    failedTiles.remove(key)
                                    return@withContext img
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            failedTiles[key] = System.currentTimeMillis()
            null
        }
    }
}

private fun latToNormY(lat: Double): Double {
    val clamped = lat.coerceIn(-85.0511, 85.0511)
    val rad = Math.toRadians(clamped)
    return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0
}

private fun normYToLat(normY: Double): Double {
    val clamped = normY.coerceIn(0.005, 0.995)
    val n = PI - 2.0 * PI * clamped
    return Math.toDegrees(atan(sinh(n)))
}

private fun lonToNormX(lon: Double): Double = (lon + 180.0) / 360.0

private fun computeAutoFitZoom(
    centerLat: Double,
    radiusMeters: Int,
    minViewportPx: Float,
    tileSizePx: Float
): Float {
    if (minViewportPx <= 0f || tileSizePx <= 0f) return 13f
    val circumferenceAtLat = 40_075_016.686 * cos(Math.toRadians(centerLat.coerceIn(-80.0, 80.0)))
    val targetDiameterPx = minViewportPx * 0.72
    val worldPx = circumferenceAtLat * (targetDiameterPx / (radiusMeters.coerceAtLeast(500) * 2.0))
    val rawZoom = log2((worldPx / tileSizePx).coerceAtLeast(1.0)).toFloat()
    return rawZoom.coerceIn(6.0f, 16.0f)
}

@Composable
fun NearbyStoresMapView(
    centerLocation: LocationState,
    searchRadiusMeters: Int,
    groups: List<StoreProductGroup>,
    isExpanded: Boolean,
    onToggleExpand: (() -> Unit)? = null,
    onOpenDirections: (StoreProductGroup) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val tileSizePx = with(density) { 256.dp.toPx() }

    var cameraLat by remember(centerLocation.latitude, centerLocation.longitude) {
        mutableStateOf(centerLocation.latitude)
    }
    var cameraLon by remember(centerLocation.latitude, centerLocation.longitude) {
        mutableStateOf(centerLocation.longitude)
    }
    var zoom by remember(searchRadiusMeters) {
        mutableFloatStateOf(13f)
    }
    var hasUserAdjustedZoom by remember(searchRadiusMeters) {
        mutableStateOf(false)
    }
    var selectedGroup by remember(groups) {
        mutableStateOf<StoreProductGroup?>(null)
    }
    var tileRevision by remember { mutableIntStateOf(0) }

    val mapGridBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val mapGridLine = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val radiusFill = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
    val radiusStroke = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val userDotColor = MaterialTheme.colorScheme.primary

    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(if (isExpanded) 0.dp else 20.dp))
            .background(mapGridBg)
            .clipToBounds()
    ) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val minDimPx = minOf(widthPx, heightPx)
        val latestWidthPx by rememberUpdatedState(widthPx)
        val latestHeightPx by rememberUpdatedState(heightPx)

        LaunchedEffect(centerLocation.latitude, centerLocation.longitude, searchRadiusMeters, minDimPx) {
            if (!hasUserAdjustedZoom && minDimPx > 0f) {
                cameraLat = centerLocation.latitude
                cameraLon = centerLocation.longitude
                zoom = computeAutoFitZoom(centerLocation.latitude, searchRadiusMeters, minDimPx, tileSizePx)
            }
        }

        val worldSizePx = tileSizePx * 2.0.pow(zoom.toDouble())
        val camWorldX = lonToNormX(cameraLon) * worldSizePx
        val camWorldY = latToNormY(cameraLat) * worldSizePx
        val originWorldX = camWorldX - widthPx / 2.0
        val originWorldY = camWorldY - heightPx / 2.0

        val tileZ = zoom.roundToInt().coerceIn(6, 17)
        val numTiles = 1 shl tileZ
        val screenTileSizePx = worldSizePx / numTiles.toDouble()

        val startTileX = floor(originWorldX / screenTileSizePx).toInt()
        val endTileX = ceil((originWorldX + widthPx) / screenTileSizePx).toInt()
        val startTileY = floor(originWorldY / screenTileSizePx).toInt().coerceIn(0, numTiles - 1)
        val endTileY = ceil((originWorldY + heightPx) / screenTileSizePx).toInt().coerceIn(0, numTiles - 1)

        // Fetch visible OpenStreetMap tiles asynchronously
        val visibleTileKeys = buildList {
            for (ty in startTileY..endTileY) {
                for (txRaw in startTileX..endTileX) {
                    val tx = ((txRaw % numTiles) + numTiles) % numTiles
                    add(Triple(tileZ, tx, ty))
                }
            }
        }

        LaunchedEffect(visibleTileKeys) {
            val missing = visibleTileKeys.take(48).filter { (z, x, y) ->
                OsmTileCache.getCached(z, x, y) == null
            }
            if (missing.isNotEmpty()) {
                coroutineScope {
                    missing.map { (z, x, y) ->
                        async {
                            val loaded = OsmTileCache.fetchTile(z, x, y)
                            if (loaded != null) {
                                withContext(Dispatchers.Main.immediate) {
                                    tileRevision++
                                }
                            }
                        }
                    }.awaitAll()
                }
            }
        }

        // Interactive map canvas with 1-finger pan and 2-finger pinch-to-zoom around centroid
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        var zoomAccum = 1f
                        var panAccum = Offset.Zero
                        var pastTouchSlop = false
                        val touchSlop = viewConfiguration.touchSlop

                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val canceled = event.changes.any { it.isConsumed }
                            if (!canceled) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val pressedCount = event.changes.count { it.pressed }

                                if (!pastTouchSlop) {
                                    zoomAccum *= zoomChange
                                    panAccum += panChange
                                    val centroidSize = event.calculateCentroidSize(useCurrent = false)
                                    val zoomMotion = kotlin.math.abs(1f - zoomAccum) * centroidSize
                                    val panMotion = panAccum.getDistance()
                                    if (pressedCount >= 2 || zoomMotion > touchSlop || panMotion > touchSlop) {
                                        pastTouchSlop = true
                                    }
                                }

                                if (pastTouchSlop) {
                                    val centroid = event.calculateCentroid(useCurrent = false)
                                    val w = latestWidthPx.toDouble()
                                    val h = latestHeightPx.toDouble()
                                    if (w > 0.0 && h > 0.0 && (zoomChange != 1f || panChange != Offset.Zero)) {
                                        hasUserAdjustedZoom = true
                                        val oldWorldSize = tileSizePx * 2.0.pow(zoom.toDouble())
                                        val anchorX = if (centroid.isSpecified) centroid.x.toDouble() else w / 2.0
                                        val anchorY = if (centroid.isSpecified) centroid.y.toDouble() else h / 2.0

                                        val anchorNormX = lonToNormX(cameraLon) + (anchorX - w / 2.0) / oldWorldSize
                                        val anchorNormY = latToNormY(cameraLat) + (anchorY - h / 2.0) / oldWorldSize

                                        val safeZoomChange = zoomChange.coerceIn(0.5f, 2.0f)
                                        val nextZoom = (zoom + log2(safeZoomChange)).coerceIn(6.0f, 18.0f)
                                        val newWorldSize = tileSizePx * 2.0.pow(nextZoom.toDouble())

                                        val nextCamNormX = (anchorNormX - (anchorX + panChange.x - w / 2.0) / newWorldSize)
                                            .coerceIn(0.0, 1.0)
                                        val nextCamNormY = (anchorNormY - (anchorY + panChange.y - h / 2.0) / newWorldSize)
                                            .coerceIn(0.005, 0.995)

                                        cameraLon = (nextCamNormX * 360.0) - 180.0
                                        cameraLat = normYToLat(nextCamNormY)
                                        zoom = nextZoom
                                    }
                                    event.changes.forEach { change ->
                                        if (change.positionChanged() || pressedCount >= 2) {
                                            change.consume()
                                        }
                                    }
                                }
                            }
                        } while (!canceled && event.changes.any { it.pressed })
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                // Depend on tileRevision so newly downloaded tiles draw immediately
                val rev = tileRevision
                if (rev >= 0) {
                    val step = 48.dp.toPx()
                    var gx = 0f
                    while (gx < size.width) {
                        drawLine(mapGridLine, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                        gx += step
                    }
                    var gy = 0f
                    while (gy < size.height) {
                        drawLine(mapGridLine, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                        gy += step
                    }

                    // Draw cached OSM map tiles
                    for (ty in startTileY..endTileY) {
                        for (txRaw in startTileX..endTileX) {
                            val tx = ((txRaw % numTiles) + numTiles) % numTiles
                            val tileBitmap = OsmTileCache.getCached(tileZ, tx, ty) ?: continue
                            val left = (txRaw * screenTileSizePx - originWorldX).roundToInt()
                            val top = (ty * screenTileSizePx - originWorldY).roundToInt()
                            val right = ((txRaw + 1) * screenTileSizePx - originWorldX).roundToInt()
                            val bottom = ((ty + 1) * screenTileSizePx - originWorldY).roundToInt()
                            drawImage(
                                image = tileBitmap,
                                dstOffset = IntOffset(left, top),
                                dstSize = IntSize((right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1))
                            )
                        }
                    }
                }

                // Draw search radius ring around centerLocation
                val userX = (lonToNormX(centerLocation.longitude) * worldSizePx - originWorldX).toFloat()
                val userY = (latToNormY(centerLocation.latitude) * worldSizePx - originWorldY).toFloat()
                val metersPerPixel = (40_075_016.686 * cos(Math.toRadians(centerLocation.latitude))) / worldSizePx
                val radiusPx = (searchRadiusMeters / metersPerPixel).toFloat()

                drawCircle(
                    color = radiusFill,
                    radius = radiusPx,
                    center = Offset(userX, userY)
                )
                drawCircle(
                    color = radiusStroke,
                    radius = radiusPx,
                    center = Offset(userX, userY),
                    style = Stroke(
                        width = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
                    )
                )

                // User location indicator
                drawCircle(
                    color = userDotColor.copy(alpha = 0.25f),
                    radius = 14.dp.toPx(),
                    center = Offset(userX, userY)
                )
                drawCircle(
                    color = Color.White,
                    radius = 7.dp.toPx(),
                    center = Offset(userX, userY)
                )
                drawCircle(
                    color = userDotColor,
                    radius = 5.dp.toPx(),
                    center = Offset(userX, userY)
                )
            }

            // Plot every store at its exact geographic coordinate with its brand logo
            val marginPx = with(density) { 64.dp.roundToPx() }
            val orderedGroups = remember(groups, selectedGroup) {
                groups.sortedBy { it.store.osmId == selectedGroup?.store?.osmId }
            }
            orderedGroups.forEach { group ->
                val store = group.store
                val sx = (lonToNormX(store.longitude) * worldSizePx - originWorldX).roundToInt()
                val sy = (latToNormY(store.latitude) * worldSizePx - originWorldY).roundToInt()
                if (sx in -marginPx..(widthPx.toInt() + marginPx) &&
                    sy in -marginPx..(heightPx.toInt() + marginPx)
                ) {
                    val isSelected = selectedGroup?.store?.osmId == store.osmId
                    val badgeRadiusPx = with(density) { (if (isSelected) 21.dp else 17.dp).roundToPx() }
                    StoreMapPin(
                        group = group,
                        isSelected = isSelected,
                        onClick = { selectedGroup = group },
                        modifier = Modifier
                            .zIndex(if (isSelected) 2f else 1f)
                            .layout { measurable, constraints ->
                                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                                layout(placeable.width, placeable.height) {
                                    placeable.placeRelative(
                                        x = sx - placeable.width / 2,
                                        y = sy - badgeRadiusPx
                                    )
                                }
                            }
                            .testTag("map_pin_${store.osmId}")
                    )
                }
            }

            // Top-left store count badge & OSM attribution
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                shape = RoundedCornerShape(12.dp),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                    Text(
                        text = "${groups.size} negozi sulla mappa",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "© OpenStreetMap",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Top-right map controls (expand, zoom +, zoom -, recenter)
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (onToggleExpand != null) {
                    FilledTonalIconButton(
                        onClick = onToggleExpand,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("map_expand_toggle_button")
                    ) {
                        Icon(
                            imageVector = if (isExpanded) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                            contentDescription = if (isExpanded) "Riduci mappa" else "Espandi mappa"
                        )
                    }
                }
                FilledTonalIconButton(
                    onClick = {
                        hasUserAdjustedZoom = true
                        zoom = (zoom + 0.8f).coerceAtMost(18.0f)
                    },
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("map_zoom_in_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Ingrandisci mappa")
                }
                FilledTonalIconButton(
                    onClick = {
                        hasUserAdjustedZoom = true
                        zoom = (zoom - 0.8f).coerceAtLeast(6.0f)
                    },
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("map_zoom_out_button")
                ) {
                    Icon(Icons.Filled.Remove, contentDescription = "Rimpicciolisci mappa")
                }
                FilledTonalIconButton(
                    onClick = {
                        hasUserAdjustedZoom = true
                        cameraLat = centerLocation.latitude
                        cameraLon = centerLocation.longitude
                    },
                    modifier = Modifier
                        .size(40.dp)
                        .semantics {
                            stateDescription = String.format(Locale.US, "zoom=%.1f", zoom)
                        }
                        .testTag("map_recenter_button")
                ) {
                    Icon(Icons.Filled.MyLocation, contentDescription = "Centra mappa")
                }
            }

            // Selected store overlay card at bottom of map
            selectedGroup?.let { group ->
                SelectedStoreMapCard(
                    group = group,
                    onClose = { selectedGroup = null },
                    onOpenDirections = { onOpenDirections(group) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(10.dp)
                        .testTag("map_selected_store_card")
                )
            }
        }
    }
}

@Composable
private fun StoreMapPin(
    group: StoreProductGroup,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val store = group.store
    Column(
        modifier = modifier
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            StoreBrandLogoBadge(
                name = store.name,
                brand = store.brand,
                shopType = store.shopType,
                size = if (isSelected) 42.dp else 34.dp,
                borderColor = if (isSelected) MaterialTheme.colorScheme.primary else Color.White
            )
            if (group.totalRequestedItems > 0 && group.matchedProducts.isNotEmpty()) {
                Surface(
                    shape = CircleShape,
                    color = if (group.matchedProducts.size >= group.totalRequestedItems) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.tertiary
                    },
                    border = BorderStroke(1.dp, Color.White),
                    modifier = Modifier.offset(x = 4.dp, y = (-4).dp)
                ) {
                    Text(
                        text = "${group.matchedProducts.size}",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
        }
        val minEuro = group.estimatedCostMinEuro
        val maxEuro = group.estimatedCostMaxEuro
        Surface(
            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            shape = RoundedCornerShape(6.dp),
            shadowElevation = 2.dp
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (isSelected) store.name else store.brand.ifBlank { store.name },
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = if (isSelected) 150.dp else 90.dp)
                )
                if (minEuro != null && maxEuro != null) {
                    val midEuro = (minEuro + maxEuro) / 2.0
                    Text(
                        text = String.format(Locale.ITALIAN, "~€%.2f", midEuro),
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectedStoreMapCard(
    group: StoreProductGroup,
    onClose: () -> Unit,
    onOpenDirections: () -> Unit,
    modifier: Modifier = Modifier
) {
    val store = group.store
    val distanceLabel = if (store.distanceMeters < 1000) {
        "${store.distanceMeters} m"
    } else {
        String.format(Locale.ITALIAN, "%.1f km", store.distanceMeters / 1000.0)
    }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StoreBrandLogoBadge(
                    name = store.name,
                    brand = store.brand,
                    shopType = store.shopType,
                    size = 40.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = store.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$distanceLabel • ${store.shopTypeLabel}" +
                            if (group.totalRequestedItems > 0) {
                                " • ${group.matchedProducts.size}/${group.totalRequestedItems} articoli"
                            } else {
                                ""
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.Close, contentDescription = "Chiudi dettaglio negozio")
                }
            }
            val minEuro = group.estimatedCostMinEuro
                ?: group.matchedProducts.mapNotNull { it.estimatedPriceEuro }.sum().takeIf { it > 0.0 }?.times(0.92)
            val maxEuro = group.estimatedCostMaxEuro
                ?: group.matchedProducts.mapNotNull { it.estimatedPriceEuro }.sum().takeIf { it > 0.0 }?.times(1.10)?.coerceAtLeast(minEuro ?: 0.0)
            if (minEuro != null && maxEuro != null) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Totale spesa stimato",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = String.format(Locale.ITALIAN, "€%.2f–€%.2f", minEuro, maxEuro),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = buildString {
                        if (group.offersCount > 0) {
                            append("${group.offersCount} offerte • ")
                        }
                        append(store.address)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onOpenDirections,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Directions,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Vai", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
