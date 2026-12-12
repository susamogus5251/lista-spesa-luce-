package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.UiState
import com.example.viewmodel.FamilyShoppingViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class AppTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
) {
    LIST("Lista", Icons.Filled.ShoppingCart, Icons.Outlined.ShoppingCart, "tab_list"),
    STORES("Negozi", Icons.Filled.Storefront, Icons.Outlined.Storefront, "tab_stores"),
    OFFERS("Offerte", Icons.Filled.LocalOffer, Icons.Outlined.LocalOffer, "tab_offers"),
    FAMILY("Famiglia", Icons.Filled.Groups, Icons.Outlined.Groups, "tab_family")
}

@Composable
fun MainAppScreen(
    viewModel: FamilyShoppingViewModel,
    pendingInviteLink: String? = null,
    onConsumePendingInviteLink: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var currentTab by rememberSaveable { mutableStateOf(AppTab.LIST) }

    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    val activeFamily by viewModel.activeFamily.collectAsStateWithLifecycle()
    val itemsUi by viewModel.itemsState.collectAsStateWithLifecycle()
    val familiesUi by viewModel.familiesState.collectAsStateWithLifecycle()
    val membersUi by viewModel.membersState.collectAsStateWithLifecycle()
    val activityUi by viewModel.activityState.collectAsStateWithLifecycle()
    val discoveredPeers by viewModel.discoveredPeers.collectAsStateWithLifecycle()
    val p2pStatus by viewModel.p2pStatus.collectAsStateWithLifecycle()
    val backgroundSyncConfig by viewModel.backgroundSyncConfig.collectAsStateWithLifecycle()
    val selectedCategoryFilter by viewModel.selectedCategoryFilter.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val liveAlert by viewModel.liveAlert.collectAsStateWithLifecycle()
    val actionMessage by viewModel.actionMessage.collectAsStateWithLifecycle()

    val locationState by viewModel.locationState.collectAsStateWithLifecycle()
    val searchRadiusMeters by viewModel.searchRadiusMeters.collectAsStateWithLifecycle()
    val storeSortMode by viewModel.storeSortMode.collectAsStateWithLifecycle()
    val storeGroupsUi by viewModel.storeGroupsState.collectAsStateWithLifecycle()
    val hasSearchedStores by viewModel.hasSearchedStores.collectAsStateWithLifecycle()
    val livePromotionsUi by viewModel.livePromotionsState.collectAsStateWithLifecycle()

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(viewModel) {
        viewModel.ensureP2pRunning()
    }

    LaunchedEffect(pendingInviteLink) {
        val link = pendingInviteLink ?: return@LaunchedEffect
        viewModel.handleIncomingInviteLink(link)
        onConsumePendingInviteLink()
        currentTab = AppTab.LIST
    }

    LaunchedEffect(activeFamily?.id) {
        if (activeFamily != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(actionMessage) {
        val msg = actionMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearActionMessage()
    }

    LaunchedEffect(liveAlert?.id) {
        if (liveAlert != null) {
            delay(4500L)
            viewModel.dismissLiveAlert()
        }
    }

    BackHandler(enabled = currentTab != AppTab.LIST) {
        currentTab = AppTab.LIST
    }

    val pendingCount = (itemsUi as? UiState.Success)?.data?.count { !it.checked } ?: 0
    val activeMemberCount = (membersUi as? UiState.Success)?.data?.size ?: 1

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            tonalElevation = 0.dp
                        ) {
                            AppTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    modifier = Modifier.testTag(tab.tag),
                                    icon = {
                                        if (tab == AppTab.LIST && pendingCount > 0) {
                                            BadgedBox(
                                                badge = {
                                                    Badge {
                                                        Text(if (pendingCount > 99) "99+" else "$pendingCount")
                                                    }
                                                }
                                            ) {
                                                Icon(
                                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                    contentDescription = tab.label
                                                )
                                            }
                                        } else {
                                            Icon(
                                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = tab.label
                                            )
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                modifier = Modifier.testTag(tab.tag),
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 760.dp)
                    ) {
                        when (currentTab) {
                            AppTab.LIST -> ShoppingListScreen(
                                activeFamily = activeFamily,
                                activeMemberCount = activeMemberCount,
                                discoveredPeers = discoveredPeers,
                                p2pStatus = p2pStatus,
                                itemsUi = itemsUi,
                                selectedCategoryFilter = selectedCategoryFilter,
                                isBusy = isBusy,
                                onSelectCategoryFilter = viewModel::setCategoryFilter,
                                onCreateFamily = viewModel::createFamily,
                                onJoinByInviteLink = viewModel::joinFamilyByInviteLink,
                                onJoinFamilyByHost = viewModel::joinFamilyByHostAndCode,
                                onSyncNow = viewModel::syncNowWithPeers,
                                onAddItem = viewModel::addItem,
                                onToggleItem = viewModel::toggleItemChecked,
                                onUpdateItem = viewModel::updateItem,
                                onDeleteItem = viewModel::deleteItem,
                                onClearChecked = viewModel::clearCheckedItems,
                                onNavigateToStores = { currentTab = AppTab.STORES }
                            )

                            AppTab.STORES -> NearbyStoresScreen(
                                pendingItemsCount = pendingCount,
                                locationState = locationState,
                                searchRadiusMeters = searchRadiusMeters,
                                sortMode = storeSortMode,
                                storeGroupsUi = storeGroupsUi,
                                hasSearched = hasSearchedStores,
                                onUseGpsLocation = viewModel::loadLocationFromGps,
                                onSearchAddress = viewModel::searchLocationByQuery,
                                onRadiusChange = viewModel::updateSearchRadius,
                                onSortModeChange = viewModel::setStoreSortMode,
                                onRefreshStores = viewModel::searchNearbyStoresAndMatch,
                                onShowFeedback = { msg ->
                                    scope.launch { snackbarHostState.showSnackbar(msg) }
                                }
                            )

                            AppTab.OFFERS -> NearbyOffersScreen(
                                locationState = locationState,
                                searchRadiusMeters = searchRadiusMeters,
                                promotionsUi = livePromotionsUi,
                                hasSearched = hasSearchedStores,
                                onUseGpsLocation = viewModel::loadLocationFromGps,
                                onSearchAddress = viewModel::searchLocationByQuery,
                                onRadiusChange = viewModel::updateSearchRadius,
                                onRefreshPromotions = viewModel::refreshLivePromotions,
                                onAddPromoToList = viewModel::addPromotionToShoppingList,
                                onShowFeedback = { msg ->
                                    scope.launch { snackbarHostState.showSnackbar(msg) }
                                }
                            )

                            AppTab.FAMILY -> FamilySyncScreen(
                                currentProfile = activeProfile,
                                activeFamily = activeFamily,
                                familiesUi = familiesUi,
                                membersUi = membersUi,
                                activityUi = activityUi,
                                discoveredPeers = discoveredPeers,
                                p2pStatus = p2pStatus,
                                backgroundSyncConfig = backgroundSyncConfig,
                                inviteLink = viewModel.buildActiveInviteLink(),
                                onUpdateUsername = viewModel::updateOwnUsername,
                                onSwitchProfile = viewModel::switchOrRegisterProfile,
                                onSwitchFamily = viewModel::switchFamily,
                                onCreateFamily = viewModel::createFamily,
                                onRenameFamily = viewModel::renameFamily,
                                onRegenerateInviteCode = viewModel::regenerateInviteCode,
                                onLeaveFamily = viewModel::leaveActiveFamily,
                                onJoinByInviteLink = viewModel::joinFamilyByInviteLink,
                                onJoinFamilyByHost = viewModel::joinFamilyByHostAndCode,
                                onSyncNow = viewModel::syncNowWithPeers,
                                onToggleBackgroundSync = viewModel::setBackgroundSyncEnabled,
                                onToggleWifiOnlySync = viewModel::setWifiOnlyBackgroundSync,
                                onToggleMemberRole = viewModel::toggleMemberRole,
                                onRemoveMember = viewModel::removeMember,
                                onShowFeedback = { msg ->
                                    scope.launch { snackbarHostState.showSnackbar(msg) }
                                }
                            )
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = liveAlert != null,
                            enter = slideInVertically { -it },
                            exit = slideOutVertically { -it },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            liveAlert?.let { alert ->
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.primary
                                    ),
                                    shape = RoundedCornerShape(18.dp),
                                    elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.NotificationsActive,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimary
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = alert.title,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                            Text(
                                                text = alert.subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f)
                                            )
                                        }
                                        IconButton(onClick = viewModel::dismissLiveAlert) {
                                            Icon(
                                                imageVector = Icons.Filled.Close,
                                                contentDescription = "Chiudi avviso",
                                                tint = MaterialTheme.colorScheme.onPrimary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
