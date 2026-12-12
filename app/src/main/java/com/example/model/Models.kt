package com.example.model

import androidx.room.Entity
import androidx.room.PrimaryKey

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

enum class GroceryCategory(val label: String) {
    ORTOFRUTTA("Ortofrutta"),
    LATTICINI("Latticini & Uova"),
    PANETTERIA("Panetteria"),
    CARNE_PESCE("Carne & Pesce"),
    DISPENSA("Dispensa"),
    BEVANDE("Bevande"),
    CASA_IGIENE("Casa & Igiene"),
    ALTRO("Altro");

    companion object {
        fun fromRaw(raw: String?): GroceryCategory =
            entries.firstOrNull {
                it.label.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true)
            } ?: ALTRO
    }
}

enum class ActivityAction {
    ADDED,
    CHECKED,
    UNCHECKED,
    REMOVED;

    companion object {
        fun fromRaw(raw: String?): ActivityAction =
            entries.firstOrNull { it.name == raw } ?: ADDED
    }
}

object FamilyRoles {
    const val OWNER = "OWNER"
    const val MEMBER = "MEMBER"
}

@Entity(tableName = "local_profiles")
data class LocalUserProfile(
    @PrimaryKey val profileId: String,
    val username: String,
    val activeFamilyId: String? = null,
    val isActive: Boolean = true,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "families")
data class Family(
    @PrimaryKey val id: String,
    val name: String,
    val inviteCode: String,
    val ownerProfileId: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val deleted: Boolean = false
)

@Entity(tableName = "family_members")
data class FamilyMember(
    @PrimaryKey val id: String,
    val familyId: String,
    val profileId: String,
    val username: String,
    val role: String = FamilyRoles.MEMBER,
    val joinedAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val removed: Boolean = false
)

@Entity(tableName = "shopping_items")
data class ShoppingItem(
    @PrimaryKey val id: String,
    val familyId: String,
    val name: String,
    val quantity: Long = 1L,
    val unit: String = "pz",
    val category: String = GroceryCategory.ALTRO.label,
    val note: String? = null,
    val checked: Boolean = false,
    val addedByProfileId: String,
    val addedByName: String,
    val checkedByProfileId: String? = null,
    val checkedByName: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val deleted: Boolean = false
)

@Entity(tableName = "family_activities")
data class FamilyActivity(
    @PrimaryKey val id: String,
    val familyId: String,
    val itemId: String,
    val itemName: String,
    val action: String = ActivityAction.ADDED.name,
    val actorProfileId: String,
    val actorName: String,
    val createdAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "known_peers")
data class KnownPeer(
    @PrimaryKey val endpointKey: String,
    val profileId: String,
    val username: String,
    val familyId: String,
    val familyName: String? = null,
    val hostAddress: String,
    val port: Int,
    val lastSyncedDigest: String? = null,
    val lastSyncedAtMillis: Long = 0L,
    val lastSeenMillis: Long = System.currentTimeMillis()
)

// Peer-to-Peer Domain Models
data class DiscoveredPeer(
    val serviceName: String,
    val hostAddress: String,
    val port: Int,
    val profileId: String,
    val username: String,
    val familyId: String? = null,
    val familyName: String? = null,
    val isManual: Boolean = false,
    val lastSeenMillis: Long = System.currentTimeMillis()
) {
    val endpointKey: String get() = "$hostAddress:$port"
}

data class P2pNodeStatus(
    val isListening: Boolean = false,
    val isDiscovering: Boolean = false,
    val localIpAddress: String? = null,
    val localPort: Int = 0,
    val statusMessage: String = "Sync Cloud attivo • Rete mobile / Wi-Fi",
    val lastSyncMillis: Long? = null,
    val isAppInForeground: Boolean = true,
    val skippedNoChangeSyncs: Int = 0,
    val estimatedBytesSaved: Long = 0L
)

data class BackgroundSyncConfig(
    val enabled: Boolean = true,
    val wifiOnly: Boolean = false,
    val lastBackgroundSyncMillis: Long? = null
)

data class FamilySyncSnapshot(
    val family: Family,
    val members: List<FamilyMember>,
    val items: List<ShoppingItem>,
    val activities: List<FamilyActivity>
)

data class RemoteSyncEvents(
    val addedItems: List<ShoppingItem> = emptyList(),
    val checkedItems: List<ShoppingItem> = emptyList(),
    val uncheckedItems: List<ShoppingItem> = emptyList(),
    val removedLocalUser: Boolean = false
)

// Nearby Stores & Offers Domain Models
data class LocationState(
    val latitude: Double,
    val longitude: Double,
    val label: String,
    val isFromGps: Boolean
)

data class NearbyPlace(
    val osmId: String,
    val name: String,
    val brand: String,
    val shopType: String,
    val shopTypeLabel: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val distanceMeters: Int,
    val openingHours: String? = null,
    val websiteUrl: String? = null
)

data class StoreMatchedProduct(
    val itemName: String,
    val requestedQuantity: String,
    val department: String,
    val hasOffer: Boolean,
    val offerBadge: String? = null,
    val offerDetails: String? = null,
    val estimatedPriceEuro: Double? = null,
    val sourceUrl: String? = null,
    val isVerifiedFromWebsite: Boolean = false
)

data class StoreProductGroup(
    val store: NearbyPlace,
    val matchedProducts: List<StoreMatchedProduct>,
    val missingItemNames: List<String> = emptyList(),
    val totalRequestedItems: Int,
    val offersCount: Int,
    val storeSummaryNote: String = "",
    val estimatedCostMinEuro: Double? = null,
    val estimatedCostMaxEuro: Double? = null,
    val estimatedCostNote: String? = null,
    val websiteUrl: String? = null,
    val scrapedFromWebsite: Boolean = false
)

enum class StoreSortMode(val label: String) {
    MOST_PRODUCTS("Più articoli"),
    NEAREST("Più vicini"),
    WITH_OFFERS("Con offerte")
}

object StoreRadiusOptions {
    val STEPS_METERS = listOf(
        1000, 2500, 5000, 7500, 10000, 15000, 20000,
        30000, 40000, 50000, 65000, 80000, 100000
    )
    const val DEFAULT_RADIUS_METERS = 5000

    fun stepDown(currentMeters: Int): Int {
        val currentIdx = STEPS_METERS.indexOfFirst { it >= currentMeters }.let { if (it < 0) STEPS_METERS.lastIndex else it }
        return if (currentIdx > 0) STEPS_METERS[currentIdx - 1] else STEPS_METERS.first()
    }

    fun stepUp(currentMeters: Int): Int {
        val currentIdx = STEPS_METERS.indexOfLast { it <= currentMeters }.let { if (it < 0) 0 else it }
        return if (currentIdx < STEPS_METERS.lastIndex) STEPS_METERS[currentIdx + 1] else STEPS_METERS.last()
    }

    fun canStepDown(currentMeters: Int): Boolean = currentMeters > STEPS_METERS.first()
    fun canStepUp(currentMeters: Int): Boolean = currentMeters < STEPS_METERS.last()

    fun formatKm(meters: Int): String {
        val km = meters / 1000.0
        return if (meters % 1000 == 0) {
            "${meters / 1000} km"
        } else {
            String.format(java.util.Locale.ITALIAN, "%.1f km", km)
        }
    }
}

data class LiveStorePromotion(
    val id: String,
    val store: NearbyPlace,
    val productTitle: String,
    val category: String,
    val promoBadge: String,
    val promoPriceLabel: String,
    val regularPriceLabel: String? = null,
    val validityNote: String,
    val matchesShoppingList: Boolean = false,
    val sourceUrl: String? = null,
    val isFromStoreWebsite: Boolean = false
)

data class LiveAlertBanner(
    val id: String,
    val title: String,
    val subtitle: String,
    val isCheckAction: Boolean
)
