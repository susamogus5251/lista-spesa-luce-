package com.example.viewmodel

import android.content.Context
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.NearbyStoresService
import com.example.data.StoreOffersMatcherRepository
import com.example.data.local.LocalFamilyRepository
import com.example.model.BackgroundSyncConfig
import com.example.model.DiscoveredPeer
import com.example.model.Family
import com.example.model.FamilyActivity
import com.example.model.FamilyMember
import com.example.model.FamilyRoles
import com.example.model.GroceryCategory
import com.example.model.LiveAlertBanner
import com.example.model.LiveStorePromotion
import com.example.model.LocalUserProfile
import com.example.model.LocationState
import com.example.model.NearbyPlace
import com.example.model.P2pNodeStatus
import com.example.model.RemoteSyncEvents
import com.example.model.ShoppingItem
import com.example.model.StoreProductGroup
import com.example.model.StoreRadiusOptions
import com.example.model.StoreSortMode
import com.example.model.UiState
import com.example.notifications.FamilyNotificationHelper
import com.example.p2p.InviteLinkCodec
import com.example.p2p.PeerToPeerSyncManager
import com.example.sync.BackgroundSyncScheduler
import com.example.sync.SyncPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "FamilyShoppingVM"
private const val STOP_TIMEOUT_MS = 5000L

@OptIn(ExperimentalCoroutinesApi::class)
class FamilyShoppingViewModel(
    appContext: Context,
    private val repository: LocalFamilyRepository,
    private val storesService: NearbyStoresService,
    private val offersMatcher: StoreOffersMatcherRepository,
    private val notificationHelper: FamilyNotificationHelper,
    initialProfile: LocalUserProfile
) : ViewModel() {

    private val applicationContext = appContext.applicationContext
    private val syncPrefs = SyncPreferences(applicationContext)

    private val remoteSyncEventsFlow = MutableSharedFlow<Pair<String, RemoteSyncEvents>>(
        extraBufferCapacity = 32
    )

    private val p2pManager = PeerToPeerSyncManager(
        context = applicationContext,
        repository = repository,
        onRemoteSyncEvents = { familyId, events ->
            remoteSyncEventsFlow.tryEmit(familyId to events)
        }
    )

    private fun <T> Flow<T>.toUiStateFlow(errorFallback: String): Flow<UiState<T>> =
        this.map<T, UiState<T>> { UiState.Success(it) }
            .catch { error ->
                if (error is CancellationException) throw error
                Log.w(TAG, errorFallback, error)
                emit(UiState.Error(error.localizedMessage ?: errorFallback))
            }

    val activeProfile: StateFlow<LocalUserProfile> =
        repository.observeActiveProfile()
            .map { it ?: initialProfile }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = initialProfile
            )

    val familiesState: StateFlow<UiState<List<Family>>> =
        activeProfile
            .map { it.profileId }
            .distinctUntilChanged()
            .flatMapLatest { profileId ->
                repository.observeFamiliesForProfile(profileId)
                    .toUiStateFlow("Errore nel caricamento delle famiglie.")
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = UiState.Loading
            )

    val activeFamily: StateFlow<Family?> = combine(
        activeProfile,
        familiesState
    ) { profile, familiesUi ->
        val families = (familiesUi as? UiState.Success)?.data.orEmpty()
        families.firstOrNull { it.id == profile.activeFamilyId } ?: families.firstOrNull()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    val itemsState: StateFlow<UiState<List<ShoppingItem>>> = activeFamily
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { familyId ->
            if (familyId.isNullOrBlank()) {
                flowOf<UiState<List<ShoppingItem>>>(UiState.Success(emptyList()))
            } else {
                repository.observeShoppingItems(familyId)
                    .toUiStateFlow("Errore nella lettura della lista.")
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = UiState.Loading
        )

    val membersState: StateFlow<UiState<List<FamilyMember>>> = activeFamily
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { familyId ->
            if (familyId.isNullOrBlank()) {
                flowOf<UiState<List<FamilyMember>>>(UiState.Success(emptyList()))
            } else {
                repository.observeMembers(familyId)
                    .toUiStateFlow("Errore nel caricamento dei familiari.")
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = UiState.Loading
        )

    val activityState: StateFlow<UiState<List<FamilyActivity>>> = activeFamily
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { familyId ->
            if (familyId.isNullOrBlank()) {
                flowOf<UiState<List<FamilyActivity>>>(UiState.Success(emptyList()))
            } else {
                repository.observeActivities(familyId)
                    .toUiStateFlow("Errore nel caricamento delle attività.")
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = UiState.Loading
        )

    val discoveredPeers: StateFlow<List<DiscoveredPeer>> = p2pManager.discoveredPeers
    val p2pStatus: StateFlow<P2pNodeStatus> = p2pManager.nodeStatus

    private val _liveAlert = MutableStateFlow<LiveAlertBanner?>(null)
    val liveAlert: StateFlow<LiveAlertBanner?> = _liveAlert.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _selectedCategoryFilter = MutableStateFlow<String?>(null)
    val selectedCategoryFilter: StateFlow<String?> = _selectedCategoryFilter.asStateFlow()

    // Nearby Stores & Offers state
    private val _locationState = MutableStateFlow<LocationState?>(null)
    val locationState: StateFlow<LocationState?> = _locationState.asStateFlow()

    private val _searchRadiusMeters = MutableStateFlow(StoreRadiusOptions.DEFAULT_RADIUS_METERS)
    val searchRadiusMeters: StateFlow<Int> = _searchRadiusMeters.asStateFlow()

    private val _storeSortMode = MutableStateFlow(StoreSortMode.MOST_PRODUCTS)
    val storeSortMode: StateFlow<StoreSortMode> = _storeSortMode.asStateFlow()

    private val _rawNearbyPlaces = MutableStateFlow<List<NearbyPlace>>(emptyList())
    val rawNearbyPlaces: StateFlow<List<NearbyPlace>> = _rawNearbyPlaces.asStateFlow()

    private val _storeGroupsState = MutableStateFlow<UiState<List<StoreProductGroup>>>(UiState.Success(emptyList()))
    val storeGroupsState: StateFlow<UiState<List<StoreProductGroup>>> = _storeGroupsState.asStateFlow()

    private val _hasSearchedStores = MutableStateFlow(false)
    val hasSearchedStores: StateFlow<Boolean> = _hasSearchedStores.asStateFlow()

    private val _livePromotionsState = MutableStateFlow<UiState<List<LiveStorePromotion>>>(UiState.Success(emptyList()))
    val livePromotionsState: StateFlow<UiState<List<LiveStorePromotion>>> = _livePromotionsState.asStateFlow()

    private val _backgroundSyncConfig = MutableStateFlow(syncPrefs.getConfig())
    val backgroundSyncConfig: StateFlow<BackgroundSyncConfig> = _backgroundSyncConfig.asStateFlow()

    private var storeSearchJob: Job? = null
    private var livePromosJob: Job? = null
    private var rematchJob: Job? = null
    private var lastMatchedListSignature: String? = null

    private val appLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            p2pManager.setAppForeground(true)
            _backgroundSyncConfig.value = syncPrefs.getConfig()
        }

        override fun onStop(owner: LifecycleOwner) {
            p2pManager.setAppForeground(false)
            if (activeFamily.value != null) {
                BackgroundSyncScheduler.scheduleDeferredPendingSync(applicationContext)
            }
        }
    }

    init {
        p2pManager.start(initialProfile, activeFamily.value)
        BackgroundSyncScheduler.syncScheduleWithPreferences(applicationContext)

        runCatching {
            ProcessLifecycleOwner.get().lifecycle.addObserver(appLifecycleObserver)
        }

        viewModelScope.launch {
            combine(activeProfile, activeFamily) { profile, family ->
                profile to family
            }.collect { (profile, family) ->
                p2pManager.updateActiveState(profile, family)
                if (family != null) {
                    BackgroundSyncScheduler.syncScheduleWithPreferences(applicationContext)
                }
            }
        }

        viewModelScope.launch {
            remoteSyncEventsFlow.collect { (_, events) ->
                handleRemoteSyncEvents(events)
            }
        }

        viewModelScope.launch {
            itemsState
                .map { ui ->
                    (ui as? UiState.Success)?.data?.let { items ->
                        buildPendingSignature(items.filter { !it.checked })
                    }
                }
                .distinctUntilChanged()
                .collect { signature ->
                    if (signature == null || signature == lastMatchedListSignature) return@collect
                    val stores = _rawNearbyPlaces.value
                    val loc = _locationState.value
                    if (_hasSearchedStores.value && stores.isNotEmpty() && loc != null && _storeGroupsState.value !is UiState.Loading) {
                        val pending = (itemsState.value as? UiState.Success)?.data.orEmpty().filter { !it.checked }
                        recomputeMatchesForExistingStores(loc, stores, pending)
                    }
                }
        }
    }

    override fun onCleared() {
        runCatching {
            ProcessLifecycleOwner.get().lifecycle.removeObserver(appLifecycleObserver)
        }
        p2pManager.shutdown()
        super.onCleared()
    }

    private fun handleRemoteSyncEvents(events: RemoteSyncEvents) {
        if (events.removedLocalUser) {
            _actionMessage.value = "Sei stato rimosso dalla famiglia da un amministratore."
        }

        events.addedItems.firstOrNull()?.let { added ->
            val title = "${added.addedByName} ha aggiunto un articolo"
            val body = "${added.name} (${added.quantity} ${added.unit})"
            notificationHelper.notifyFamilyChange(title, body, "add_${added.id}")
            _liveAlert.value = LiveAlertBanner(
                id = "add_${added.id}_${System.currentTimeMillis()}",
                title = title,
                subtitle = body,
                isCheckAction = false
            )
        }

        events.checkedItems.firstOrNull()?.let { checked ->
            val actor = checked.checkedByName ?: "Un familiare"
            val title = "$actor ha spuntato un articolo"
            val body = "${checked.name} (${checked.quantity} ${checked.unit})"
            notificationHelper.notifyFamilyChange(title, body, "chk_${checked.id}_true")
            _liveAlert.value = LiveAlertBanner(
                id = "chk_${checked.id}_${System.currentTimeMillis()}",
                title = title,
                subtitle = body,
                isCheckAction = true
            )
        }

        if (events.checkedItems.isEmpty()) {
            events.uncheckedItems.firstOrNull()?.let { unchecked ->
                val actor = unchecked.checkedByName ?: "Un familiare"
                val title = "$actor ha rimesso in lista un articolo"
                val body = "${unchecked.name} (${unchecked.quantity} ${unchecked.unit})"
                notificationHelper.notifyFamilyChange(title, body, "chk_${unchecked.id}_false")
                _liveAlert.value = LiveAlertBanner(
                    id = "unchk_${unchecked.id}_${System.currentTimeMillis()}",
                    title = title,
                    subtitle = body,
                    isCheckAction = true
                )
            }
        }
    }

    fun dismissLiveAlert() {
        _liveAlert.value = null
    }

    fun clearActionMessage() {
        _actionMessage.value = null
    }

    fun setCategoryFilter(category: String?) {
        _selectedCategoryFilter.value = category
    }

    // Profile Management
    fun updateOwnUsername(newUsername: String) {
        val profile = activeProfile.value
        viewModelScope.launch {
            repository.updateOwnUsername(profile.profileId, newUsername)
                .onSuccess {
                    activeFamily.value?.let { p2pManager.triggerImmediateSync(it.id) }
                    _actionMessage.value = "Nome utente aggiornato!"
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Aggiornamento nome non riuscito."
                }
        }
    }

    fun setBackgroundSyncEnabled(enabled: Boolean) {
        syncPrefs.setBackgroundSyncEnabled(enabled)
        _backgroundSyncConfig.value = syncPrefs.getConfig()
        BackgroundSyncScheduler.syncScheduleWithPreferences(applicationContext)
        _actionMessage.value = if (enabled) {
            "Sincronizzazione in background attivata (risparmio batteria e solo Wi-Fi)."
        } else {
            "Sincronizzazione in background disattivata."
        }
    }

    fun setWifiOnlyBackgroundSync(wifiOnly: Boolean) {
        syncPrefs.setWifiOnly(wifiOnly)
        _backgroundSyncConfig.value = syncPrefs.getConfig()
        BackgroundSyncScheduler.syncScheduleWithPreferences(applicationContext)
        _actionMessage.value = if (wifiOnly) {
            "Sync in background limitata solo al Wi-Fi (0 dati mobili)."
        } else {
            "Sync in background consentita su qualsiasi rete disponibile."
        }
    }

    fun ensureP2pRunning() {
        p2pManager.start(activeProfile.value, activeFamily.value)
        _backgroundSyncConfig.value = syncPrefs.getConfig()
    }

    fun buildActiveInviteLink(): String? {
        val family = activeFamily.value ?: return null
        val status = p2pStatus.value
        return InviteLinkCodec.buildInviteLink(
            family = family,
            hostAddress = status.localIpAddress,
            port = status.localPort,
            ownerProfileId = activeProfile.value.profileId
        )
    }

    fun switchOrRegisterProfile() {
        viewModelScope.launch {
            _liveAlert.value = null
            _actionMessage.value = null
            BackgroundSyncScheduler.cancelAll(applicationContext)
            p2pManager.stop()
            repository.signOutToRegistration()
        }
    }

    // Family Management
    fun createFamily(name: String) {
        if (_isBusy.value) return
        val profile = activeProfile.value
        viewModelScope.launch {
            _isBusy.value = true
            val result = repository.createFamily(
                familyName = name,
                creatorProfileId = profile.profileId,
                creatorUsername = profile.username
            )
            _isBusy.value = false
            result.onSuccess { family ->
                _actionMessage.value = "Famiglia \"${family.name}\" creata! Link di invito pronto."
            }.onFailure { err ->
                _actionMessage.value = err.localizedMessage ?: "Impossibile creare la famiglia."
            }
        }
    }

    fun renameFamily(newName: String) {
        val family = activeFamily.value ?: return
        viewModelScope.launch {
            repository.renameFamily(family.id, newName)
                .onSuccess { updated ->
                    p2pManager.triggerImmediateSync(updated.id)
                    _actionMessage.value = "Famiglia rinominata in \"${updated.name}\"."
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Impossibile rinominare."
                }
        }
    }

    fun regenerateInviteCode() {
        val family = activeFamily.value ?: return
        viewModelScope.launch {
            repository.regenerateInviteCode(family.id)
                .onSuccess { updated ->
                    p2pManager.triggerImmediateSync(updated.id)
                    _actionMessage.value = "Nuovo codice invito: ${updated.inviteCode}"
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Impossibile generare un nuovo codice."
                }
        }
    }

    fun switchFamily(familyId: String) {
        val profile = activeProfile.value
        viewModelScope.launch {
            repository.switchActiveFamily(profile.profileId, familyId)
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Cambio famiglia non riuscito."
                }
        }
    }

    fun leaveActiveFamily() {
        val family = activeFamily.value ?: return
        val profile = activeProfile.value
        viewModelScope.launch {
            p2pManager.syncFamilyWithAllPeers(family.id)
            repository.leaveFamily(family.id, profile.profileId)
                .onSuccess {
                    p2pManager.triggerImmediateSync(family.id)
                    _actionMessage.value = "Hai lasciato la famiglia \"${family.name}\"."
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Errore nell'uscita dalla famiglia."
                }
        }
    }

    fun toggleMemberRole(member: FamilyMember) {
        val family = activeFamily.value ?: return
        val profile = activeProfile.value
        val nextRole = if (member.role == FamilyRoles.OWNER) FamilyRoles.MEMBER else FamilyRoles.OWNER
        viewModelScope.launch {
            repository.promoteOrDemoteMember(family.id, profile.profileId, member, nextRole)
                .onSuccess {
                    p2pManager.triggerImmediateSync(family.id)
                    _actionMessage.value = if (nextRole == FamilyRoles.OWNER) {
                        "${member.username} ora è Amministratore."
                    } else {
                        "${member.username} ora è Membro."
                    }
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Impossibile cambiare ruolo."
                }
        }
    }

    fun removeMember(member: FamilyMember) {
        val family = activeFamily.value ?: return
        val profile = activeProfile.value
        viewModelScope.launch {
            repository.removeMember(family.id, profile.profileId, member)
                .onSuccess {
                    p2pManager.triggerImmediateSync(family.id)
                    _actionMessage.value = "${member.username} rimosso dalla famiglia."
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Impossibile rimuovere il familiare."
                }
        }
    }

    // Peer-to-Peer Join & Sync
    fun joinFamilyViaPeer(peer: DiscoveredPeer, inviteCode: String) {
        joinFamilyByHostAndCode(peer.hostAddress, peer.port, inviteCode)
    }

    fun joinFamilyByInviteLink(rawInput: String) {
        if (_isBusy.value) return
        viewModelScope.launch {
            _isBusy.value = true
            val result = p2pManager.joinViaInviteLink(rawInput)
            _isBusy.value = false
            result.onSuccess { snapshot ->
                _actionMessage.value = "Unito alla lista \"${snapshot.family.name}\"!"
            }.onFailure { err ->
                _actionMessage.value = err.localizedMessage ?: "Connessione tramite link non riuscita."
            }
        }
    }

    fun handleIncomingInviteLink(rawLink: String) {
        if (InviteLinkCodec.parse(rawLink) != null) {
            joinFamilyByInviteLink(rawLink)
        }
    }

    fun joinFamilyByHostAndCode(host: String, port: Int, inviteCode: String) {
        if (_isBusy.value) return
        viewModelScope.launch {
            _isBusy.value = true
            val result = p2pManager.requestJoinFamilyViaPeer(host, port, inviteCode)
            _isBusy.value = false
            result.onSuccess { snapshot ->
                _actionMessage.value = "Unito in P2P a \"${snapshot.family.name}\"!"
            }.onFailure { err ->
                _actionMessage.value = err.localizedMessage ?: "Connessione P2P non riuscita."
            }
        }
    }

    fun connectManualPeer(host: String, port: Int) {
        if (_isBusy.value) return
        viewModelScope.launch {
            _isBusy.value = true
            val result = p2pManager.addManualPeerAndSync(host, port, activeFamily.value?.id)
            _isBusy.value = false
            result.onSuccess { peer ->
                _actionMessage.value = "Connesso a ${peer.username}"
            }.onFailure { err ->
                _actionMessage.value = err.localizedMessage ?: "Dispositivo non raggiungibile."
            }
        }
    }

    fun syncNowWithPeers() {
        val family = activeFamily.value ?: run {
            _actionMessage.value = "Seleziona prima una famiglia da sincronizzare."
            return
        }
        if (_isBusy.value) return
        viewModelScope.launch {
            _isBusy.value = true
            val count = p2pManager.syncFamilyWithAllPeers(family.id)
            _isBusy.value = false
            _actionMessage.value = if (count > 0) {
                "Sincronizzazione P2P completata con $count dispositivi."
            } else {
                "Nessun familiare P2P raggiungibile al momento sulla rete Wi-Fi locale."
            }
        }
    }

    private fun scheduleSyncAfterMutation(familyId: String) {
        p2pManager.triggerImmediateSync(familyId)
        BackgroundSyncScheduler.scheduleDeferredPendingSync(applicationContext)
    }

    // Shopping List Operations
    fun addItem(
        name: String,
        quantity: Long,
        unit: String,
        category: GroceryCategory,
        note: String?
    ) {
        val family = activeFamily.value ?: run {
            _actionMessage.value = "Crea o unisciti prima a una famiglia."
            return
        }
        val profile = activeProfile.value
        viewModelScope.launch {
            repository.addItem(
                familyId = family.id,
                name = name,
                quantity = quantity,
                unit = unit,
                category = category.label,
                note = note,
                actorProfileId = profile.profileId,
                actorName = profile.username
            ).onSuccess {
                scheduleSyncAfterMutation(family.id)
            }.onFailure { err ->
                _actionMessage.value = err.localizedMessage ?: "Errore nell'aggiunta dell'articolo."
            }
        }
    }

    fun toggleItemChecked(item: ShoppingItem) {
        val family = activeFamily.value ?: return
        val profile = activeProfile.value
        viewModelScope.launch {
            repository.toggleItemChecked(item, profile.profileId, profile.username)
                .onSuccess {
                    scheduleSyncAfterMutation(family.id)
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Errore nell'aggiornamento."
                }
        }
    }

    fun updateItem(
        itemId: String,
        name: String,
        quantity: Long,
        unit: String,
        category: GroceryCategory,
        note: String?
    ) {
        val family = activeFamily.value ?: return
        viewModelScope.launch {
            repository.updateItemDetails(
                itemId = itemId,
                name = name,
                quantity = quantity,
                unit = unit,
                category = category.label,
                note = note
            ).onSuccess {
                scheduleSyncAfterMutation(family.id)
            }.onFailure { err ->
                _actionMessage.value = err.localizedMessage ?: "Modifica non riuscita."
            }
        }
    }

    fun deleteItem(item: ShoppingItem) {
        val family = activeFamily.value ?: return
        val profile = activeProfile.value
        viewModelScope.launch {
            repository.deleteItem(item, profile.profileId, profile.username)
                .onSuccess {
                    scheduleSyncAfterMutation(family.id)
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Eliminazione non riuscita."
                }
        }
    }

    fun clearCheckedItems() {
        val family = activeFamily.value ?: return
        val items = (itemsState.value as? UiState.Success)?.data.orEmpty().filter { it.checked }
        if (items.isEmpty()) return
        viewModelScope.launch {
            repository.clearCheckedItems(items)
                .onSuccess {
                    scheduleSyncAfterMutation(family.id)
                    _actionMessage.value = "Rimossi ${items.size} articoli già presi."
                }
                .onFailure { err ->
                    _actionMessage.value = err.localizedMessage ?: "Errore durante la pulizia."
                }
        }
    }

    // Nearby Stores & Offers Finder
    fun setStoreSortMode(mode: StoreSortMode) {
        _storeSortMode.value = mode
        val current = (_storeGroupsState.value as? UiState.Success)?.data ?: return
        _storeGroupsState.value = UiState.Success(applySortMode(current, mode))
    }

    fun updateSearchRadius(radiusMeters: Int) {
        val clamped = radiusMeters.coerceIn(
            StoreRadiusOptions.STEPS_METERS.first(),
            StoreRadiusOptions.STEPS_METERS.last()
        )
        _searchRadiusMeters.value = clamped
        val loc = _locationState.value ?: return
        storeSearchJob?.cancel()
        storeSearchJob = viewModelScope.launch {
            delay(300L)
            executeStoreSearch(loc)
        }
    }

    fun loadLocationFromGps() {
        storeSearchJob?.cancel()
        storeSearchJob = viewModelScope.launch {
            _storeGroupsState.value = UiState.Loading
            _hasSearchedStores.value = true
            val locResult = storesService.fetchCurrentDeviceLocation()
            locResult.onSuccess { loc ->
                _locationState.value = loc
                executeStoreSearch(loc)
            }.onFailure { err ->
                _storeGroupsState.value = UiState.Error(
                    err.localizedMessage ?: "Posizione non disponibile."
                )
            }
        }
    }

    fun searchLocationByQuery(query: String) {
        storeSearchJob?.cancel()
        storeSearchJob = viewModelScope.launch {
            _storeGroupsState.value = UiState.Loading
            _hasSearchedStores.value = true
            val locResult = storesService.searchLocationByQuery(query)
            locResult.onSuccess { loc ->
                _locationState.value = loc
                executeStoreSearch(loc)
            }.onFailure { err ->
                _storeGroupsState.value = UiState.Error(
                    err.localizedMessage ?: "Località non trovata."
                )
            }
        }
    }

    fun searchNearbyStoresAndMatch() {
        val loc = _locationState.value ?: run {
            _actionMessage.value = "Seleziona prima una posizione o usa il GPS."
            return
        }
        storeSearchJob?.cancel()
        storeSearchJob = viewModelScope.launch {
            executeStoreSearch(loc)
        }
    }

    private suspend fun executeStoreSearch(loc: LocationState) {
        val pendingItems = (itemsState.value as? UiState.Success)?.data.orEmpty().filter { !it.checked }
        _hasSearchedStores.value = true
        _storeGroupsState.value = UiState.Loading
        _livePromotionsState.value = UiState.Loading
        try {
            val storesResult = storesService.findNearbyStores(
                latitude = loc.latitude,
                longitude = loc.longitude,
                radiusMeters = _searchRadiusMeters.value
            )
            val stores = storesResult.getOrElse { err ->
                Log.e(TAG, "Nearby stores search failed", err)
                val msg = err.localizedMessage ?: "Errore nella ricerca dei negozi vicini."
                _storeGroupsState.value = UiState.Error(msg)
                _livePromotionsState.value = UiState.Error(msg)
                return
            }
            _rawNearbyPlaces.value = stores

            if (stores.isEmpty()) {
                _storeGroupsState.value = UiState.Success(emptyList())
                _livePromotionsState.value = UiState.Success(emptyList())
                return
            }

            launchLivePromotionsFetch(loc.label, stores, pendingItems)

            if (pendingItems.isEmpty()) {
                lastMatchedListSignature = buildPendingSignature(emptyList())
                val emptyMatches = stores.map { store ->
                    StoreProductGroup(
                        store = store,
                        matchedProducts = emptyList(),
                        missingItemNames = emptyList(),
                        totalRequestedItems = 0,
                        offersCount = 0,
                        storeSummaryNote = "Aggiungi articoli alla lista per vedere la stima della spesa e i prodotti disponibili qui."
                    )
                }
                _storeGroupsState.value = UiState.Success(emptyMatches)
                return
            }

            val matchedGroups = offersMatcher.matchItemsToNearbyStores(stores, pendingItems)
            lastMatchedListSignature = buildPendingSignature(pendingItems)
            _storeGroupsState.value = UiState.Success(
                applySortMode(matchedGroups, _storeSortMode.value)
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Store matching timed out", e)
            _storeGroupsState.value = UiState.Error(
                "L'analisi dei negozi e delle offerte ha impiegato troppo tempo. Riprova."
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Store matching failed", e)
            _storeGroupsState.value = UiState.Error(
                e.localizedMessage ?: "Errore durante l'abbinamento prodotti e negozi."
            )
        }
    }

    private fun buildPendingSignature(pendingItems: List<ShoppingItem>): String =
        pendingItems.sortedBy { it.id }.joinToString("|") { "${it.id}:${it.name}:${it.quantity}:${it.unit}:${it.category}" }

    private fun recomputeMatchesForExistingStores(
        loc: LocationState,
        stores: List<NearbyPlace>,
        pendingItems: List<ShoppingItem>
    ) {
        rematchJob?.cancel()
        rematchJob = viewModelScope.launch {
            delay(250L)
            lastMatchedListSignature = buildPendingSignature(pendingItems)
            launchLivePromotionsFetch(loc.label, stores, pendingItems)
            if (pendingItems.isEmpty()) {
                val emptyMatches = stores.map { store ->
                    StoreProductGroup(
                        store = store,
                        matchedProducts = emptyList(),
                        missingItemNames = emptyList(),
                        totalRequestedItems = 0,
                        offersCount = 0,
                        storeSummaryNote = "Aggiungi articoli alla lista per vedere la stima della spesa e i prodotti disponibili qui."
                    )
                }
                _storeGroupsState.value = UiState.Success(emptyMatches)
                return@launch
            }
            try {
                val matchedGroups = offersMatcher.matchItemsToNearbyStores(stores, pendingItems)
                _storeGroupsState.value = UiState.Success(
                    applySortMode(matchedGroups, _storeSortMode.value)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Live rematch failed", e)
            }
        }
    }

    private fun launchLivePromotionsFetch(
        locationLabel: String,
        stores: List<NearbyPlace>,
        pendingItems: List<ShoppingItem>
    ) {
        livePromosJob?.cancel()
        livePromosJob = viewModelScope.launch {
            _livePromotionsState.value = UiState.Loading
            try {
                val promos = offersMatcher.fetchLiveNearbyPromotions(locationLabel, stores, pendingItems)
                _livePromotionsState.value = UiState.Success(promos)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Live promotions fetch failed", e)
                _livePromotionsState.value = UiState.Error(
                    e.localizedMessage ?: "Impossibile caricare le offerte in corso."
                )
            }
        }
    }

    fun refreshLivePromotions() {
        val loc = _locationState.value
        val stores = _rawNearbyPlaces.value
        if (loc == null) {
            _actionMessage.value = "Seleziona prima la posizione o usa il GPS."
            return
        }
        if (stores.isEmpty()) {
            searchNearbyStoresAndMatch()
            return
        }
        val pendingItems = (itemsState.value as? UiState.Success)?.data.orEmpty().filter { !it.checked }
        launchLivePromotionsFetch(loc.label, stores, pendingItems)
    }

    fun addPromotionToShoppingList(promo: LiveStorePromotion) {
        val category = GroceryCategory.entries.firstOrNull {
            it.label.equals(promo.category, ignoreCase = true) ||
                promo.category.contains(it.label.substringBefore(" "), ignoreCase = true)
        } ?: GroceryCategory.ALTRO
        val note = "Offerta ${promo.store.name}: ${promo.promoBadge} (${promo.promoPriceLabel})"
        addItem(
            name = promo.productTitle,
            quantity = 1L,
            unit = "pz",
            category = category,
            note = note
        )
        _actionMessage.value = "\"${promo.productTitle}\" aggiunto alla lista!"
    }

    private fun applySortMode(
        groups: List<StoreProductGroup>,
        mode: StoreSortMode
    ): List<StoreProductGroup> {
        return when (mode) {
            StoreSortMode.MOST_PRODUCTS -> groups.sortedWith(
                compareByDescending<StoreProductGroup> { it.matchedProducts.size }
                    .thenByDescending { it.offersCount }
                    .thenBy { it.store.distanceMeters }
            )
            StoreSortMode.NEAREST -> groups.sortedWith(
                compareBy<StoreProductGroup> { it.store.distanceMeters }
                    .thenByDescending { it.matchedProducts.size }
            )
            StoreSortMode.WITH_OFFERS -> groups
                .filter { it.offersCount > 0 }
                .ifEmpty { groups }
                .sortedWith(
                    compareByDescending<StoreProductGroup> { it.offersCount }
                        .thenByDescending { it.matchedProducts.size }
                        .thenBy { it.store.distanceMeters }
                )
        }
    }
}
