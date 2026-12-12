package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.model.BackgroundSyncConfig
import com.example.model.DiscoveredPeer
import com.example.model.Family
import com.example.model.FamilyActivity
import com.example.model.FamilyMember
import com.example.model.FamilyRoles
import com.example.model.GroceryCategory
import com.example.model.LiveStorePromotion
import com.example.model.LocalUserProfile
import com.example.model.LocationState
import com.example.model.NearbyPlace
import com.example.model.P2pNodeStatus
import com.example.model.ShoppingItem
import com.example.model.StoreMatchedProduct
import com.example.model.StoreProductGroup
import com.example.model.StoreSortMode
import com.example.model.UiState
import com.example.ui.screens.FamilySyncScreen
import com.example.ui.screens.NearbyOffersScreen
import com.example.ui.screens.NearbyStoresScreen
import com.example.ui.screens.ProfileRegistrationScreen
import com.example.ui.screens.ShoppingListScreen
import com.example.ui.theme.SpesaVicinoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUiButtonsRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `profile registration screen pairs username id regenerates copies logs in and deletes`() {
        var suffixCounter = 0
        var registeredPair: Pair<String, String>? = null
        var selectedExisting: LocalUserProfile? = null
        var deletedId: String? = null

        val savedProfile = LocalUserProfile(
            profileId = "MARC-1122AA",
            username = "Marco",
            isActive = false
        )

        composeRule.setContent {
            SpesaVicinoTheme {
                ProfileRegistrationScreen(
                    existingProfiles = listOf(savedProfile),
                    initialSuffix = "ABC123",
                    hasPendingInvite = true,
                    onGenerateSuffix = {
                        suffixCounter++
                        "NEW999"
                    },
                    onFormatPairedId = { name, suffix ->
                        val prefix = name.uppercase().replace("[^A-Z0-9]".toRegex(), "").take(4).let {
                            if (it.length >= 2) it else "SPV"
                        }
                        "$prefix-$suffix"
                    },
                    onRegisterProfile = { username, id ->
                        registeredPair = username to id
                        Result.success(LocalUserProfile(profileId = id, username = username))
                    },
                    onSelectExistingProfile = { prof ->
                        selectedExisting = prof
                        Result.success(Unit)
                    },
                    onDeleteProfile = { id ->
                        deletedId = id
                        Result.success(Unit)
                    }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("pending_invite_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("app_version_text").performScrollTo().assertTextContains(BuildConfig.VERSION_NAME, substring = true)
        composeRule.onNodeWithTag("register_profile_button").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("register_username_input").performScrollTo().performTextInput("Giulia")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("paired_profile_id_text").performScrollTo().assertTextContains("GIUL-ABC123")
        composeRule.onNodeWithTag("register_profile_button").performScrollTo().assertIsEnabled()

        composeRule.onNodeWithTag("regenerate_profile_id_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, suffixCounter)
        composeRule.onNodeWithTag("paired_profile_id_text").performScrollTo().assertTextContains("GIUL-NEW999")

        composeRule.onNodeWithTag("copy_profile_id_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("GIUL-NEW999", cm.primaryClip?.getItemAt(0)?.text?.toString())

        composeRule.onNodeWithTag("register_profile_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Giulia" to "GIUL-NEW999", registeredPair)

        composeRule.onNodeWithTag("existing_profile_MARC-1122AA").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("MARC-1122AA", selectedExisting?.profileId)

        composeRule.onNodeWithTag("delete_profile_MARC-1122AA").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("MARC-1122AA", deletedId)
    }

    @Test
    fun `shopping list onboarding uses invite link without ip fields`() {
        var createdFamilyName: String? = null
        var joinedLink: String? = null

        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Invite", "spesavicino://invite?code=XYZ789&name=Casa+Test"))

        composeRule.setContent {
            SpesaVicinoTheme {
                ShoppingListScreen(
                    activeFamily = null,
                    activeMemberCount = 0,
                    discoveredPeers = emptyList(),
                    p2pStatus = P2pNodeStatus(statusMessage = "Connessione diretta Wi-Fi attiva"),
                    itemsUi = UiState.Success(emptyList()),
                    selectedCategoryFilter = null,
                    isBusy = false,
                    onSelectCategoryFilter = {},
                    onCreateFamily = { createdFamilyName = it },
                    onJoinByInviteLink = { joinedLink = it },
                    onJoinFamilyByHost = { _, _, _ -> },
                    onSyncNow = {},
                    onAddItem = { _, _, _, _, _ -> },
                    onToggleItem = {},
                    onUpdateItem = { _, _, _, _, _, _ -> },
                    onDeleteItem = {},
                    onClearChecked = {},
                    onNavigateToStores = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Ensure old IP/Port inputs are completely gone
        assertTrue(composeRule.onAllNodesWithText("IP familiare").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Porta").fetchSemanticsNodes().isEmpty())

        composeRule.onNodeWithTag("onboarding_family_name_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("onboarding_family_name_input").performTextInput("Casa Nostra")
        composeRule.onNodeWithTag("onboarding_create_family_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Casa Nostra", createdFamilyName)

        composeRule.onNodeWithTag("onboarding_paste_link_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("onboarding_join_family_button").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals("spesavicino://invite?code=XYZ789&name=Casa+Test", joinedLink)
    }

    @Test
    fun `shopping list active buttons add toggle edit delete clear checked and navigate`() {
        var syncClicked = false
        var storesClicked = false
        var clearedChecked = false
        var toggledItem: ShoppingItem? = null
        var deletedItem: ShoppingItem? = null
        val addedItems = mutableListOf<String>()
        var updatedItemTitle: String? = null

        val family = Family(id = "f1", name = "Casa", inviteCode = "ABC123", ownerProfileId = "GIUL-1")
        val pendingItem = ShoppingItem(
            id = "i1",
            familyId = "f1",
            name = "Mele Bio",
            quantity = 1L,
            unit = "kg",
            category = GroceryCategory.ORTOFRUTTA.label,
            checked = false,
            addedByProfileId = "GIUL-1",
            addedByName = "Giulia"
        )
        val checkedItem = ShoppingItem(
            id = "i2",
            familyId = "f1",
            name = "Latte",
            quantity = 2L,
            unit = "L",
            category = GroceryCategory.LATTICINI.label,
            checked = true,
            addedByProfileId = "GIUL-1",
            addedByName = "Giulia",
            checkedByName = "Marco"
        )

        composeRule.setContent {
            SpesaVicinoTheme {
                ShoppingListScreen(
                    activeFamily = family,
                    activeMemberCount = 2,
                    discoveredPeers = emptyList(),
                    p2pStatus = P2pNodeStatus(isListening = true),
                    itemsUi = UiState.Success(listOf(pendingItem, checkedItem)),
                    selectedCategoryFilter = null,
                    isBusy = false,
                    onSelectCategoryFilter = {},
                    onCreateFamily = {},
                    onJoinByInviteLink = {},
                    onJoinFamilyByHost = { _, _, _ -> },
                    onSyncNow = { syncClicked = true },
                    onAddItem = { name, _, _, _, _ -> addedItems.add(name) },
                    onToggleItem = { toggledItem = it },
                    onUpdateItem = { _, name, _, _, _, _ -> updatedItemTitle = name },
                    onDeleteItem = { deletedItem = it },
                    onClearChecked = { clearedChecked = true },
                    onNavigateToStores = { storesClicked = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("header_sync_button").performClick()
        assertTrue(syncClicked)

        composeRule.onNodeWithTag("find_stores_chip").performClick()
        assertTrue(storesClicked)

        // Quick add
        composeRule.onNodeWithTag("quick_add_input").performTextInput("Pane")
        composeRule.onNodeWithTag("add_item_button").performClick()
        composeRule.waitForIdle()
        assertTrue("Pane" in addedItems)

        // Empty quick add opens detail sheet
        composeRule.onNodeWithTag("add_item_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_item_name_input").performTextInput("Uova")
        composeRule.onNodeWithTag("sheet_qty_plus").performClick()
        composeRule.onNodeWithTag("sheet_save_item_button").performClick()
        composeRule.waitForIdle()
        assertTrue("Uova" in addedItems)

        // Toggle, edit, delete, clear checked
        composeRule.onNodeWithTag("toggle_item_i1").performClick()
        assertEquals("i1", toggledItem?.id)

        composeRule.onNodeWithTag("edit_item_i1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_item_name_input").performTextClearance()
        composeRule.onNodeWithTag("sheet_item_name_input").performTextInput("Mele Rosse")
        composeRule.onNodeWithTag("sheet_save_item_button").performClick()
        composeRule.waitForIdle()
        assertEquals("Mele Rosse", updatedItemTitle)

        composeRule.onNodeWithTag("delete_item_i1").performClick()
        assertEquals("i1", deletedItem?.id)

        composeRule.onNodeWithTag("clear_checked_button").performClick()
        assertTrue(clearedChecked)
    }

    @Test
    fun `nearby stores screen buttons search radius sort and refresh work`() {
        var searchedQuery: String? = null
        val selectedRadiusState = androidx.compose.runtime.mutableIntStateOf(5000)
        var selectedSort = StoreSortMode.MOST_PRODUCTS
        var refreshed = false

        val store = NearbyPlace(
            osmId = "node_1",
            name = "Supermercato Centrale",
            brand = "Conad",
            shopType = "supermarket",
            shopTypeLabel = "Supermercato",
            address = "Via Roma 10, Milano",
            latitude = 45.4642,
            longitude = 9.1900,
            distanceMeters = 350
        )
        val group = StoreProductGroup(
            store = store,
            matchedProducts = listOf(
                StoreMatchedProduct(
                    itemName = "Latte",
                    requestedQuantity = "2 L",
                    department = "Latticini",
                    hasOffer = true,
                    offerBadge = "-20%",
                    offerDetails = "Offerta settimanale",
                    estimatedPriceEuro = 2.60
                )
            ),
            missingItemNames = emptyList(),
            totalRequestedItems = 1,
            offersCount = 1,
            storeSummaryNote = "Ottimo assortimento",
            estimatedCostMinEuro = 2.30,
            estimatedCostMaxEuro = 2.90,
            estimatedCostNote = "Prezzi indicativi Conad"
        )

        composeRule.setContent {
            SpesaVicinoTheme {
                NearbyStoresScreen(
                    pendingItemsCount = 1,
                    locationState = LocationState(45.4642, 9.19, "Milano", false),
                    searchRadiusMeters = selectedRadiusState.intValue,
                    sortMode = selectedSort,
                    storeGroupsUi = UiState.Success(listOf(group)),
                    hasSearched = true,
                    onUseGpsLocation = {},
                    onSearchAddress = { searchedQuery = it },
                    onRadiusChange = { selectedRadiusState.intValue = it },
                    onSortModeChange = { selectedSort = it },
                    onRefreshStores = { refreshed = true },
                    onShowFeedback = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("store_address_input").performTextInput("Torino")
        composeRule.onNodeWithTag("search_address_button").performClick()
        assertEquals("Torino", searchedQuery)

        composeRule.onNodeWithTag("refresh_stores_button").performClick()
        assertTrue(refreshed)

        composeRule.onNodeWithTag("radius_increase_button").performClick()
        assertEquals(7500, selectedRadiusState.intValue)
        composeRule.onNodeWithTag("radius_value_text").assertTextContains("7,5 km", substring = true)

        composeRule.onNodeWithTag("radius_decrease_button").performClick()
        assertEquals(5000, selectedRadiusState.intValue)
        composeRule.onNodeWithTag("radius_value_text").assertTextContains("5 km", substring = true)

        repeat(10) {
            composeRule.onNodeWithTag("radius_increase_button").performClick()
        }
        assertEquals(100_000, selectedRadiusState.intValue)
        composeRule.onNodeWithTag("radius_value_text").assertTextContains("100 km", substring = true)
        composeRule.onNodeWithTag("radius_increase_button").assertIsNotEnabled()
        selectedRadiusState.intValue = 5000
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Più vicini").performClick()
        assertEquals(StoreSortMode.NEAREST, selectedSort)

        composeRule.onNodeWithTag("stores_lazy_column").performScrollToNode(hasTestTag("efficient_trip_summary_card"))
        composeRule.onNodeWithTag("efficient_trip_summary_card").assertIsDisplayed()
        composeRule.onNodeWithTag("stores_lazy_column").performScrollToNode(hasTestTag("nearby_stores_map_card"))
        composeRule.onNodeWithTag("nearby_stores_map_card").assertIsDisplayed()
        composeRule.onNodeWithTag("stores_lazy_column").performScrollToNode(hasTestTag("store_group_node_1"))
        composeRule.onNodeWithTag("store_group_node_1").assertIsDisplayed()
        composeRule.onNodeWithTag("store_cost_estimate_node_1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("store_cost_estimate_node_1").assertTextContains("Stima totale spesa", substring = true)
        composeRule.onNodeWithTag("store_cost_estimate_node_1").assertTextContains("€2,30–€2,90", substring = true)
        composeRule.onNodeWithTag("open_map_node_1").performScrollTo().performClick()

        // Switch to full-screen Map view, zoom in, recenter preserving zoom, and tap store logo pin
        composeRule.onNodeWithTag("view_mode_map").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nearby_stores_fullscreen_map").assertIsDisplayed()

        val initialZoomDesc = composeRule.onNodeWithTag("map_recenter_button")
            .fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        composeRule.onNodeWithTag("map_zoom_in_button").performClick()
        composeRule.onNodeWithTag("map_zoom_in_button").performClick()
        composeRule.waitForIdle()
        val zoomedInDesc = composeRule.onNodeWithTag("map_recenter_button")
            .fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertTrue(zoomedInDesc != initialZoomDesc)

        composeRule.onNodeWithTag("map_recenter_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("map_recenter_button").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, zoomedInDesc)
        )

        composeRule.onNodeWithTag("map_pin_node_1").performClick()
        composeRule.onNodeWithTag("map_selected_store_card").assertIsDisplayed()
        composeRule.onNodeWithText("Totale spesa stimato").assertIsDisplayed()
        composeRule.onNodeWithText("€2,30–€2,90").assertIsDisplayed()
    }

    @Test
    fun `nearby offers screen shows live promotions filters radius and adds to list`() {
        val radiusState = androidx.compose.runtime.mutableIntStateOf(5000)
        var addedPromoTitle: String? = null
        var refreshed = false

        val lidl = NearbyPlace(
            osmId = "node_lidl",
            name = "Lidl Milano",
            brand = "Lidl",
            shopType = "supermarket",
            shopTypeLabel = "Supermercato",
            address = "Viale Monza 50, Milano",
            latitude = 45.490,
            longitude = 9.215,
            distanceMeters = 850
        )
        val promos = listOf(
            LiveStorePromotion(
                id = "p1",
                store = lidl,
                productTitle = "Olio Extra Vergine 1 L",
                category = "Dispensa",
                promoBadge = "-30%",
                promoPriceLabel = "€5,49",
                regularPriceLabel = "€7,89",
                validityNote = "Volantino attivo questa settimana",
                matchesShoppingList = true
            ),
            LiveStorePromotion(
                id = "p2",
                store = lidl,
                productTitle = "Mele Golden 2 kg",
                category = "Ortofrutta",
                promoBadge = "Sottocosto",
                promoPriceLabel = "€1,99",
                regularPriceLabel = "€2,99",
                validityNote = "Fino a domenica",
                matchesShoppingList = false
            )
        )

        composeRule.setContent {
            SpesaVicinoTheme {
                NearbyOffersScreen(
                    locationState = LocationState(45.485, 9.210, "Milano", false),
                    searchRadiusMeters = radiusState.intValue,
                    promotionsUi = UiState.Success(promos),
                    hasSearched = true,
                    onUseGpsLocation = {},
                    onSearchAddress = {},
                    onRadiusChange = { radiusState.intValue = it },
                    onRefreshPromotions = { refreshed = true },
                    onAddPromoToList = { addedPromoTitle = it.productTitle },
                    onShowFeedback = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("refresh_offers_button").performClick()
        assertTrue(refreshed)

        composeRule.onNodeWithTag("offers_radius_increase").performClick()
        assertEquals(7500, radiusState.intValue)

        composeRule.onNodeWithTag("offers_filter_list").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offers_lazy_column").performScrollToNode(hasTestTag("promo_card_p1"))
        composeRule.onNodeWithTag("promo_card_p1").assertIsDisplayed()
        composeRule.onNodeWithTag("add_promo_to_list_p1").performScrollTo().performClick()
        assertEquals("Olio Extra Vergine 1 L", addedPromoTitle)
    }

    @Test
    fun `nearby stores initial quick city buttons trigger search`() {
        var searchedCity: String? = null
        composeRule.setContent {
            SpesaVicinoTheme {
                NearbyStoresScreen(
                    pendingItemsCount = 2,
                    locationState = null,
                    searchRadiusMeters = 2500,
                    sortMode = StoreSortMode.MOST_PRODUCTS,
                    storeGroupsUi = UiState.Success(emptyList()),
                    hasSearched = false,
                    onUseGpsLocation = {},
                    onSearchAddress = { searchedCity = it },
                    onRadiusChange = {},
                    onSortModeChange = {},
                    onRefreshStores = {},
                    onShowFeedback = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("quick_city_milano").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("Milano", searchedCity)
    }

    @Test
    fun `family sync screen all controls background switches invite link and dialogs work`() {
        var editedUsername: String? = null
        var switchedProfile = false
        var syncedNow = false
        var bgEnabled = true
        var wifiOnly = true
        var regeneratedInvite = false
        var renamedFamily: String? = null
        var createdFamily: String? = null
        var joinedLink: String? = null
        var leftFamily = false
        var toggledMember: FamilyMember? = null
        var removedMember: FamilyMember? = null

        val owner = LocalUserProfile(profileId = "GIUL-1122AA", username = "Giulia", activeFamilyId = "f1")
        val family = Family(id = "f1", name = "Casa Giulia", inviteCode = "INV456", ownerProfileId = owner.profileId)
        val ownerMember = FamilyMember(
            id = "f1_GIUL-1122AA",
            familyId = "f1",
            profileId = owner.profileId,
            username = owner.username,
            role = FamilyRoles.OWNER
        )
        val otherMember = FamilyMember(
            id = "f1_MARC-3344BB",
            familyId = "f1",
            profileId = "MARC-3344BB",
            username = "Marco",
            role = FamilyRoles.MEMBER
        )

        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Invite", "spesavicino://invite?code=NEW888&name=Altra"))

        composeRule.setContent {
            SpesaVicinoTheme {
                FamilySyncScreen(
                    currentProfile = owner,
                    activeFamily = family,
                    familiesUi = UiState.Success(listOf(family)),
                    membersUi = UiState.Success(listOf(ownerMember, otherMember)),
                    activityUi = UiState.Success(
                        listOf(
                            FamilyActivity(
                                id = "a1",
                                familyId = "f1",
                                itemId = "i1",
                                itemName = "Caffè",
                                action = "ADDED",
                                actorProfileId = "MARC-3344BB",
                                actorName = "Marco"
                            )
                        )
                    ),
                    discoveredPeers = listOf(
                        DiscoveredPeer("Spesa", "192.168.1.20", 40000, "MARC-3344BB", "Marco", "f1", "Casa Giulia")
                    ),
                    p2pStatus = P2pNodeStatus(
                        isListening = true,
                        localPort = 40001,
                        statusMessage = "Connessione diretta Wi-Fi attiva",
                        skippedNoChangeSyncs = 4,
                        estimatedBytesSaved = 9600L
                    ),
                    backgroundSyncConfig = BackgroundSyncConfig(enabled = bgEnabled, wifiOnly = wifiOnly),
                    inviteLink = "spesavicino://invite?code=INV456&name=Casa+Giulia",
                    onUpdateUsername = { editedUsername = it },
                    onSwitchProfile = { switchedProfile = true },
                    onSwitchFamily = {},
                    onCreateFamily = { createdFamily = it },
                    onRenameFamily = { renamedFamily = it },
                    onRegenerateInviteCode = { regeneratedInvite = true },
                    onLeaveFamily = { leftFamily = true },
                    onJoinByInviteLink = { joinedLink = it },
                    onJoinFamilyByHost = { _, _, _ -> },
                    onSyncNow = { syncedNow = true },
                    onToggleBackgroundSync = { bgEnabled = it },
                    onToggleWifiOnlySync = { wifiOnly = it },
                    onToggleMemberRole = { toggledMember = it },
                    onRemoveMember = { removedMember = it },
                    onShowFeedback = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Ensure NO IP connect button exists
        assertTrue(composeRule.onAllNodesWithText("Connetti IP").fetchSemanticsNodes().isEmpty())

        // Profile buttons
        composeRule.onNodeWithTag("copy_own_id_button").performClick()
        assertEquals("GIUL-1122AA", cm.primaryClip?.getItemAt(0)?.text?.toString())

        composeRule.onNodeWithTag("edit_username_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dialog_edit_username_input").performTextClearance()
        composeRule.onNodeWithTag("dialog_edit_username_input").performTextInput("Giulia B")
        composeRule.onNodeWithTag("dialog_confirm_edit_username").performClick()
        composeRule.waitForIdle()
        assertEquals("Giulia B", editedUsername)

        composeRule.onNodeWithTag("switch_profile_button").performClick()
        assertTrue(switchedProfile)

        // P2P & background sync savings controls
        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("p2p_sync_now_button"))
        composeRule.onNodeWithTag("p2p_sync_now_button").performClick()
        assertTrue(syncedNow)

        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("wifi_only_sync_chip"))
        composeRule.onNodeWithTag("wifi_only_sync_chip").performClick()
        assertFalse(wifiOnly)

        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("background_sync_switch"))
        composeRule.onNodeWithTag("background_sync_switch").performClick()
        assertFalse(bgEnabled)

        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("sync_efficiency_stats_text"))
        composeRule.onNodeWithTag("sync_efficiency_stats_text").assertIsDisplayed()

        // Invite link actions
        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("regenerate_invite_button"))
        composeRule.onNodeWithTag("regenerate_invite_button").performClick()
        assertTrue(regeneratedInvite)

        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("copy_invite_link_button"))
        composeRule.onNodeWithTag("copy_invite_link_button").performClick()
        assertEquals("spesavicino://invite?code=INV456&name=Casa+Giulia", cm.primaryClip?.getItemAt(0)?.text?.toString())

        // Rename & create family dialogs
        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("rename_family_button"))
        composeRule.onNodeWithTag("rename_family_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dialog_rename_family_input").performTextClearance()
        composeRule.onNodeWithTag("dialog_rename_family_input").performTextInput("Casa Nuova")
        composeRule.onNodeWithTag("dialog_confirm_rename_family").performClick()
        composeRule.waitForIdle()
        assertEquals("Casa Nuova", renamedFamily)

        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("open_create_family_dialog"))
        composeRule.onNodeWithTag("open_create_family_dialog").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dialog_create_family_input").performTextInput("Vacanza")
        composeRule.onNodeWithTag("dialog_confirm_create_family").performClick()
        composeRule.waitForIdle()
        assertEquals("Vacanza", createdFamily)

        // Join via link dialog + paste
        cm.setPrimaryClip(ClipData.newPlainText("Invite", "spesavicino://invite?code=NEW888&name=Altra"))
        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("open_join_family_dialog"))
        composeRule.onNodeWithTag("open_join_family_dialog").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dialog_paste_invite_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dialog_confirm_join_button").performClick()
        composeRule.waitForIdle()
        assertEquals("spesavicino://invite?code=NEW888&name=Altra", joinedLink)

        // Member management buttons
        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("toggle_role_MARC-3344BB"))
        composeRule.onNodeWithTag("toggle_role_MARC-3344BB").performClick()
        assertEquals("MARC-3344BB", toggledMember?.profileId)

        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("remove_member_MARC-3344BB"))
        composeRule.onNodeWithTag("remove_member_MARC-3344BB").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dialog_confirm_remove_member").performClick()
        composeRule.waitForIdle()
        assertEquals("MARC-3344BB", removedMember?.profileId)

        // Leave family confirmation
        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("leave_family_button"))
        composeRule.onNodeWithTag("leave_family_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dialog_confirm_leave_button").performClick()
        composeRule.waitForIdle()
        assertTrue(leftFamily)

        // Version footer
        composeRule.onNodeWithTag("family_lazy_column").performScrollToNode(hasTestTag("family_app_version_text"))
        composeRule.onNodeWithTag("family_app_version_text")
            .assertTextContains(BuildConfig.VERSION_NAME, substring = true)
    }
}
