package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Euro
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.model.LocationState
import com.example.model.NearbyPlace
import com.example.model.StoreMatchedProduct
import com.example.model.StoreProductGroup
import com.example.model.StoreRadiusOptions
import com.example.model.StoreSortMode
import com.example.model.UiState
import com.example.ui.components.NearbyStoresMapView
import com.example.ui.components.StoreBrandLogoBadge
import java.util.Locale

@Composable
fun NearbyStoresScreen(
    pendingItemsCount: Int,
    locationState: LocationState?,
    searchRadiusMeters: Int,
    sortMode: StoreSortMode,
    storeGroupsUi: UiState<List<StoreProductGroup>>,
    hasSearched: Boolean,
    onUseGpsLocation: () -> Unit,
    onSearchAddress: (String) -> Unit,
    onRadiusChange: (Int) -> Unit,
    onSortModeChange: (StoreSortMode) -> Unit,
    onRefreshStores: () -> Unit,
    onShowFeedback: (String) -> Unit = {}
) {
    val context = LocalContext.current
    var addressQuery by remember { mutableStateOf("") }
    var permissionDeniedNote by remember { mutableStateOf(false) }
    var isMapFullScreen by remember { mutableStateOf(false) }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionDeniedNote = false
            onUseGpsLocation()
        } else {
            permissionDeniedNote = true
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Location & Radius Controls
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
            shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Negozi & Offerte Vicini",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = locationState?.let { "Zona: ${it.label}" }
                                ?: "Scegli la posizione per cercare supermercati e negozi",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (locationState != null) {
                        IconButton(
                            onClick = onRefreshStores,
                            modifier = Modifier.testTag("refresh_stores_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Aggiorna ricerca negozi"
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = addressQuery,
                        onValueChange = { addressQuery = it },
                        placeholder = {
                            Text(
                                text = "Città o via (es. Milano)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("store_address_input"),
                        shape = RoundedCornerShape(14.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                if (addressQuery.isNotBlank()) onSearchAddress(addressQuery)
                            }
                        )
                    )
                    Button(
                        onClick = {
                            if (addressQuery.isNotBlank()) onSearchAddress(addressQuery)
                        },
                        enabled = addressQuery.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        modifier = Modifier
                            .height(54.dp)
                            .testTag("search_address_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = "Cerca zona")
                    }
                    OutlinedButton(
                        onClick = {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                permissionDeniedNote = false
                                onUseGpsLocation()
                            } else {
                                locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        modifier = Modifier
                            .height(54.dp)
                            .testTag("use_gps_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Filled.MyLocation, contentDescription = "Usa GPS")
                    }
                }

                if (permissionDeniedNote) {
                    Text(
                        text = "Permesso posizione negato: puoi comunque inserire manualmente la tua città o via qui sopra.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                // Radius stepper (- / +) from 1 km up to 100 km
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("radius_selector")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        FilledTonalIconButton(
                            onClick = { onRadiusChange(StoreRadiusOptions.stepDown(searchRadiusMeters)) },
                            enabled = StoreRadiusOptions.canStepDown(searchRadiusMeters),
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("radius_decrease_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Remove,
                                contentDescription = "Riduci raggio"
                            )
                        }
                        Text(
                            text = "Raggio: ${StoreRadiusOptions.formatKm(searchRadiusMeters)}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("radius_value_text")
                        )
                        FilledTonalIconButton(
                            onClick = { onRadiusChange(StoreRadiusOptions.stepUp(searchRadiusMeters)) },
                            enabled = StoreRadiusOptions.canStepUp(searchRadiusMeters),
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("radius_increase_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = "Aumenta raggio"
                            )
                        }
                    }
                }

                // View Mode (Lista / Mappa) & Sort chips wrapped cleanly
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = !isMapFullScreen,
                        onClick = { isMapFullScreen = false },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.FormatListBulleted,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text("Lista") },
                        modifier = Modifier
                            .height(34.dp)
                            .testTag("view_mode_list")
                    )
                    FilterChip(
                        selected = isMapFullScreen,
                        onClick = { isMapFullScreen = true },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Map,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text("Mappa") },
                        modifier = Modifier
                            .height(34.dp)
                            .testTag("view_mode_map")
                    )
                    StoreSortMode.entries.forEach { mode ->
                        FilterChip(
                            selected = sortMode == mode,
                            onClick = { onSortModeChange(mode) },
                            label = { Text(mode.label) },
                            modifier = Modifier.height(34.dp)
                        )
                    }
                }
            }
        }

        // Results body
        when (storeGroupsUi) {
            is UiState.Loading -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator()
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Ricerca negozi vicini e connessione ai siti web per prezzi e offerte...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            is UiState.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = storeGroupsUi.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            if (locationState != null) {
                                Button(onClick = onRefreshStores) {
                                    Text("Riprova")
                                }
                            }
                        }
                    }
                }
            }
            is UiState.Success -> {
                val groups = storeGroupsUi.data
                if (!hasSearched) {
                    InitialStoreDiscoveryPrompt(
                        pendingItemsCount = pendingItemsCount,
                        onSearchDefaultCity = { city ->
                            addressQuery = city
                            onSearchAddress(city)
                        }
                    )
                } else if (groups.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Nessun negozio trovato nel raggio di ${StoreRadiusOptions.formatKm(searchRadiusMeters)}. Prova ad aumentare il raggio con + o cambiare località.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else if (isMapFullScreen && locationState != null) {
                    NearbyStoresMapView(
                        centerLocation = locationState,
                        searchRadiusMeters = searchRadiusMeters,
                        groups = groups,
                        isExpanded = true,
                        onToggleExpand = { isMapFullScreen = false },
                        onOpenDirections = { group ->
                            openStoreDirections(context, group.store, onShowFeedback)
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("nearby_stores_fullscreen_map")
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("stores_lazy_column"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val bestStore = groups.maxByOrNull { it.matchedProducts.size }
                        if (bestStore != null && bestStore.totalRequestedItems > 0) {
                            item(key = "efficient_trip_summary") {
                                EfficientTripSummaryCard(
                                    groups = groups,
                                    bestStore = bestStore
                                )
                            }
                        }

                        if (locationState != null) {
                            item(key = "nearby_stores_map_card") {
                                NearbyStoresMapView(
                                    centerLocation = locationState,
                                    searchRadiusMeters = searchRadiusMeters,
                                    groups = groups,
                                    isExpanded = false,
                                    onToggleExpand = { isMapFullScreen = true },
                                    onOpenDirections = { group ->
                                        openStoreDirections(context, group.store, onShowFeedback)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(236.dp)
                                        .testTag("nearby_stores_map_card")
                                )
                            }
                        }

                        item(key = "offers_disclaimer") {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.LocalOffer,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Prezzi e offerte vengono recuperati dai siti ufficiali dei negozi (dove disponibili) o stimati per insegna.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                }
                            }
                        }

                        items(groups, key = { it.store.osmId }) { group ->
                            StoreMatchGroupCard(
                                group = group,
                                onOpenMap = {
                                    openStoreDirections(context, group.store, onShowFeedback)
                                },
                                onOpenWebsite = { siteUrl ->
                                    openStoreWebsite(context, siteUrl, onShowFeedback)
                                }
                            )
                        }

                        item(key = "stores_bottom_spacer") {
                            Spacer(modifier = Modifier.height(72.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoreMatchGroupCard(
    group: StoreProductGroup,
    onOpenMap: () -> Unit,
    onOpenWebsite: (String) -> Unit
) {
    val store = group.store
    val siteUrl = group.websiteUrl ?: store.websiteUrl
    val distanceLabel = if (store.distanceMeters < 1000) {
        "${store.distanceMeters} m"
    } else {
        String.format(Locale.ITALIAN, "%.1f km", store.distanceMeters / 1000.0)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("store_group_${store.osmId}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(22.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                StoreBrandLogoBadge(
                    name = store.name,
                    brand = store.brand,
                    shopType = store.shopType,
                    size = 44.dp
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = store.shopTypeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Text(
                            text = distanceLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = store.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = store.address,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!siteUrl.isNullOrBlank()) {
                        IconButton(
                            onClick = { onOpenWebsite(siteUrl) },
                            modifier = Modifier.testTag("open_website_${store.osmId}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Language,
                                contentDescription = "Apri sito e offerte negozio",
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                    IconButton(
                        onClick = onOpenMap,
                        modifier = Modifier.testTag("open_map_${store.osmId}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Directions,
                            contentDescription = "Indicazioni stradali",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Product Coverage & Offers Summary Bar
            if (group.totalRequestedItems > 0) {
                val ratio = (group.matchedProducts.size.toFloat() / group.totalRequestedItems.toFloat())
                    .coerceIn(0f, 1f)
                val percent = (ratio * 100).toInt()
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${group.matchedProducts.size} su ${group.totalRequestedItems} articoli diversi ($percent%)",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (group.matchedProducts.size >= group.totalRequestedItems) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = "1 solo viaggio",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            if (group.scrapedFromWebsite) {
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = "Sito online",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            if (group.offersCount > 0) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = "${group.offersCount} offerte",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                    LinearProgressIndicator(
                        progress = { ratio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                    if (group.missingItemNames.isNotEmpty()) {
                        Text(
                            text = "Da prendere altrove: ${group.missingItemNames.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (group.storeSummaryNote.isNotBlank()) {
                Text(
                    text = group.storeSummaryNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (group.matchedProducts.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.matchedProducts.forEach { prod ->
                        MatchedProductRow(product = prod)
                    }
                }

                val minEuro = group.estimatedCostMinEuro
                val maxEuro = group.estimatedCostMaxEuro
                if (minEuro != null && maxEuro != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("store_cost_estimate_${store.osmId}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Euro,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Spesa stimata in questo negozio",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = group.estimatedCostNote
                                        ?: "Stima indicativa basata su quantità e insegna",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = String.format(Locale.ITALIAN, "€%.2f–€%.2f", minEuro, maxEuro),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MatchedProductRow(product: StoreMatchedProduct) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "${product.itemName} (${product.requestedQuantity})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (product.estimatedPriceEuro != null) {
                    Text(
                        text = String.format(
                            Locale.ITALIAN,
                            if (product.isVerifiedFromWebsite) "€%.2f" else "~€%.2f",
                            product.estimatedPriceEuro
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (product.isVerifiedFromWebsite) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "Dal sito",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (product.hasOffer && !product.offerBadge.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = product.offerBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            Text(
                text = buildString {
                    append("Reparto: ${product.department}")
                    if (!product.offerDetails.isNullOrBlank()) {
                        append(" • ${product.offerDetails}")
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InitialStoreDiscoveryPrompt(
    pendingItemsCount: Int,
    onSearchDefaultCity: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Storefront,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Trova cosa puoi comprare vicino a te",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (pendingItemsCount > 0) {
                "Hai $pendingItemsCount articoli diversi da prendere: usa il GPS o cerca una città per vedere in quale negozio ne trovi di più in un solo viaggio."
            } else {
                "Aggiungi qualche articolo alla lista, poi usa il GPS o cerca una città per ottimizzare i tuoi acquisti nei negozi vicini."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(14.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Milano", "Roma", "Torino").forEach { city ->
                OutlinedButton(
                    onClick = { onSearchDefaultCity(city) },
                    modifier = Modifier.testTag("quick_city_${city.lowercase()}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.LocationOn,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(city)
                }
            }
        }
    }
}

@Composable
private fun EfficientTripSummaryCard(
    groups: List<StoreProductGroup>,
    bestStore: StoreProductGroup
) {
    val total = bestStore.totalRequestedItems
    val bestCount = bestStore.matchedProducts.size
    val missingLower = bestStore.missingItemNames.map { it.lowercase() }.toSet()

    // Find a complementary second store that covers the most missing items
    val complementaryStore = if (missingLower.isNotEmpty()) {
        groups
            .filter { it.store.osmId != bestStore.store.osmId }
            .maxByOrNull { candidate ->
                candidate.matchedProducts.count { it.itemName.lowercase() in missingLower }
            }
            ?.takeIf { candidate ->
                candidate.matchedProducts.any { it.itemName.lowercase() in missingLower }
            }
    } else {
        null
    }

    val complementaryCoverCount = complementaryStore?.matchedProducts?.count {
        it.itemName.lowercase() in missingLower
    } ?: 0

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("efficient_trip_summary_card"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        shape = RoundedCornerShape(20.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Filled.Route,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Percorso spesa più efficiente",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    fontWeight = FontWeight.Bold
                )
                val summaryText = if (bestCount >= total) {
                    "Un solo viaggio basta: da ${bestStore.store.name} trovi tutti i $total articoli diversi della lista."
                } else if (complementaryStore != null && complementaryCoverCount > 0) {
                    val combinedTotal = (bestCount + complementaryCoverCount).coerceAtMost(total)
                    "Da ${bestStore.store.name} prendi $bestCount su $total articoli diversi. Aggiungendo ${complementaryStore.store.name} arrivi a $combinedTotal su $total in sole 2 fermate."
                } else {
                    "Da ${bestStore.store.name} prendi il maggior numero di articoli diversi: $bestCount su $total."
                }
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

internal fun openStoreDirections(
    context: android.content.Context,
    store: NearbyPlace,
    onShowFeedback: (String) -> Unit
) {
    val geoUri = Uri.parse(
        "geo:${store.latitude},${store.longitude}?q=${Uri.encode(store.name)}"
    )
    val geoIntent = Intent(Intent.ACTION_VIEW, geoUri)
    val launchedGeo = runCatching { context.startActivity(geoIntent) }.isSuccess
    if (!launchedGeo) {
        val webUri = Uri.parse(
            "https://www.openstreetmap.org/?mlat=${store.latitude}&mlon=${store.longitude}#map=17/${store.latitude}/${store.longitude}"
        )
        val webLaunched = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, webUri))
        }.isSuccess
        if (!webLaunched) {
            onShowFeedback("Nessuna app mappe o browser disponibile.")
        }
    }
}

internal fun openStoreWebsite(
    context: android.content.Context,
    rawUrl: String,
    onShowFeedback: (String) -> Unit
) {
    val safeUrl = if (rawUrl.startsWith("http://", ignoreCase = true) || rawUrl.startsWith("https://", ignoreCase = true)) {
        rawUrl
    } else {
        "https://$rawUrl"
    }
    val launched = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
    }.isSuccess
    if (!launched) {
        onShowFeedback("Impossibile aprire il sito web del negozio.")
    }
}

