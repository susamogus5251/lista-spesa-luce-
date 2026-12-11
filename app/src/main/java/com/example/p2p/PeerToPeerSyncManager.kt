package com.example.p2p

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Base64
import android.util.Log
import com.example.data.local.LocalFamilyRepository
import com.example.model.DiscoveredPeer
import com.example.model.Family
import com.example.model.FamilyActivity
import com.example.model.FamilyMember
import com.example.model.FamilySyncSnapshot
import com.example.model.KnownPeer
import com.example.model.LocalUserProfile
import com.example.model.P2pNodeStatus
import com.example.model.RemoteSyncEvents
import com.example.model.ShoppingItem
import com.example.notifications.FamilyNotificationHelper
import com.example.sync.SyncPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

private const val TAG = "PeerToPeerSync"
private const val SERVICE_TYPE = "_spesavicino._tcp."
private const val SOCKET_TIMEOUT_MS = 6_000
private const val BACKGROUND_SOCKET_TIMEOUT_MS = 3_500
private const val BASE_POLL_INTERVAL_MS = 25_000L
private const val MAX_POLL_INTERVAL_MS = 120_000L
private const val GZIP_THRESHOLD_BYTES = 512
private const val ESTIMATED_FULL_SNAPSHOT_BYTES = 2_400L

object P2pWireCodec {
    fun encodeWireLine(json: JSONObject): Pair<String, Long> {
        val raw = json.toString()
        val rawBytes = raw.toByteArray(Charsets.UTF_8)
        if (rawBytes.size <= GZIP_THRESHOLD_BYTES) {
            return raw to 0L
        }
        val compressed = ByteArrayOutputStream().use { baos ->
            GZIPOutputStream(baos).use { gzip ->
                gzip.write(rawBytes)
            }
            baos.toByteArray()
        }
        val b64 = Base64.encodeToString(compressed, Base64.NO_WRAP)
        val wrapped = JSONObject().apply { put("gz", b64) }.toString()
        val wrappedBytes = wrapped.toByteArray(Charsets.UTF_8).size
        return if (wrappedBytes < rawBytes.size) {
            wrapped to (rawBytes.size - wrappedBytes).toLong()
        } else {
            raw to 0L
        }
    }

    fun decodeWireLine(rawLine: String): JSONObject {
        val obj = JSONObject(rawLine)
        if (!obj.has("gz")) return obj
        val b64 = obj.optString("gz")
        val compressed = Base64.decode(b64, Base64.NO_WRAP)
        val decompressed = GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
            gzip.readBytes()
        }
        return JSONObject(String(decompressed, Charsets.UTF_8))
    }
}

class PeerToPeerSyncManager(
    context: Context,
    private val repository: LocalFamilyRepository,
    private val onRemoteSyncEvents: (familyId: String, events: RemoteSyncEvents) -> Unit
) {
    private val appContext = context.applicationContext
    private val syncPrefs = SyncPreferences(appContext)
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val resolveMutex = Mutex()
    private val nsdLifecycleMutex = Mutex()

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var periodicSyncJob: Job? = null

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var activeServiceName: String? = null

    @Volatile
    private var currentProfile: LocalUserProfile? = null

    @Volatile
    private var currentFamily: Family? = null

    @Volatile
    private var isForeground: Boolean = true

    @Volatile
    private var currentPollDelayMs: Long = BASE_POLL_INTERVAL_MS

    private val peersMap = ConcurrentHashMap<String, DiscoveredPeer>()

    private val _discoveredPeers = MutableStateFlow<List<DiscoveredPeer>>(emptyList())
    val discoveredPeers: StateFlow<List<DiscoveredPeer>> = _discoveredPeers.asStateFlow()

    private val _nodeStatus = MutableStateFlow(
        P2pNodeStatus(
            skippedNoChangeSyncs = syncPrefs.getSkippedNoChangeSyncs(),
            estimatedBytesSaved = syncPrefs.getEstimatedBytesSaved()
        )
    )
    val nodeStatus: StateFlow<P2pNodeStatus> = _nodeStatus.asStateFlow()

    fun start(profile: LocalUserProfile, family: Family?) {
        currentProfile = profile
        currentFamily = family
        currentPollDelayMs = BASE_POLL_INTERVAL_MS

        scope.launch {
            preloadKnownPeers(family?.id)
        }

        if (isForeground) {
            if (serverSocket == null || serverSocket?.isClosed == true) {
                startTcpServer()
            } else {
                refreshNsdRegistration()
            }

            if (periodicSyncJob == null || periodicSyncJob?.isActive != true) {
                startPeriodicSyncLoop()
            }
        }
    }

    fun setAppForeground(inForeground: Boolean) {
        if (isForeground == inForeground) return
        isForeground = inForeground
        _nodeStatus.update { it.copy(isAppInForeground = inForeground) }

        val profile = currentProfile ?: return
        if (inForeground) {
            currentPollDelayMs = BASE_POLL_INTERVAL_MS
            start(profile, currentFamily)
            currentFamily?.let { triggerImmediateSync(it.id) }
        } else {
            // Release NSD, MulticastLock, polling loop, and foreground socket to minimize battery drain
            periodicSyncJob?.cancel()
            periodicSyncJob = null
            scope.launch {
                stopNsd()
                closeServer()
                _nodeStatus.update {
                    it.copy(
                        isAppInForeground = false,
                        statusMessage = "Risparmio batteria attivo • Sync Wi-Fi in background"
                    )
                }
            }
        }
    }

    fun updateActiveState(profile: LocalUserProfile, family: Family?) {
        val changedIdentity = currentProfile?.profileId != profile.profileId ||
            currentProfile?.username != profile.username ||
            currentFamily?.id != family?.id ||
            currentFamily?.name != family?.name
        val changedFamily = currentFamily?.id != family?.id
        currentProfile = profile
        currentFamily = family
        if (changedFamily) {
            currentPollDelayMs = BASE_POLL_INTERVAL_MS
            scope.launch { preloadKnownPeers(family?.id) }
        }
        if (changedIdentity && isForeground && _nodeStatus.value.localPort > 0) {
            refreshNsdRegistration()
        }
    }

    private suspend fun preloadKnownPeers(familyId: String?) {
        if (familyId.isNullOrBlank()) return
        val savedPeers = repository.getKnownPeersForFamily(familyId)
        var added = false
        for (saved in savedPeers) {
            if (!peersMap.containsKey(saved.endpointKey)) {
                peersMap[saved.endpointKey] = DiscoveredPeer(
                    serviceName = "Saved-${saved.profileId}",
                    hostAddress = saved.hostAddress,
                    port = saved.port,
                    profileId = saved.profileId,
                    username = saved.username,
                    familyId = saved.familyId,
                    familyName = saved.familyName,
                    isManual = false,
                    lastSeenMillis = saved.lastSeenMillis
                )
                added = true
            }
        }
        if (added) {
            publishPeersList()
        }
    }

    fun stop() {
        periodicSyncJob?.cancel()
        periodicSyncJob = null
        scope.launch {
            stopNsd()
            closeServer()
        }
    }

    fun shutdown() {
        periodicSyncJob?.cancel()
        try {
            registrationListener?.let { nsdManager?.unregisterService(it) }
        } catch (_: Exception) {
        }
        try {
            discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
        } catch (_: Exception) {
        }
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {
        }
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        scope.cancel()
    }

    private fun startTcpServer() {
        serverJob?.cancel()
        serverJob = scope.launch {
            try {
                val socket = ServerSocket(0)
                serverSocket = socket
                val port = socket.localPort
                val localIp = resolveLocalIpv4Address()
                _nodeStatus.update {
                    it.copy(
                        isListening = true,
                        localIpAddress = localIp,
                        localPort = port,
                        statusMessage = if (localIp != null) {
                            "Connessione diretta Wi-Fi attiva"
                        } else {
                            "In attesa della rete Wi-Fi locale"
                        }
                    )
                }

                startNsdDiscoveryAndRegister(port)

                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    launch { handleIncomingConnection(client) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "TCP server failed", e)
                _nodeStatus.update {
                    it.copy(
                        isListening = false,
                        statusMessage = "Server P2P non disponibile: ${e.localizedMessage ?: "errore rete"}"
                    )
                }
            }
        }
    }

    private fun closeServer() {
        serverJob?.cancel()
        serverJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        _nodeStatus.update { it.copy(isListening = false, localPort = 0) }
    }

    private fun refreshNsdRegistration() {
        val port = _nodeStatus.value.localPort
        if (port <= 0 || !isForeground) return
        scope.launch {
            nsdLifecycleMutex.withLock {
                unregisterServiceLocked()
                registerServiceLocked(port)
            }
        }
    }

    private fun startNsdDiscoveryAndRegister(port: Int) {
        scope.launch {
            nsdLifecycleMutex.withLock {
                if (!isForeground) return@withLock
                acquireMulticastLock()
                registerServiceLocked(port)
                startDiscoveryLocked()
            }
        }
    }

    private suspend fun stopNsd() {
        nsdLifecycleMutex.withLock {
            unregisterServiceLocked()
            stopDiscoveryLocked()
            releaseMulticastLock()
        }
    }

    private fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("SpesaVicinoP2P")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire MulticastLock", e)
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    private fun registerServiceLocked(port: Int) {
        val manager = nsdManager ?: return
        val profile = currentProfile ?: return
        val family = currentFamily

        val shortId = profile.profileId.replace("[^A-Za-z0-9]".toRegex(), "").takeLast(6).ifEmpty { "USER" }
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "SpesaVicino-$shortId"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("pid", profile.profileId)
            setAttribute("usr", profile.username.take(24))
            setAttribute("fid", family?.id.orEmpty())
            setAttribute("fnm", family?.name?.take(24).orEmpty())
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                activeServiceName = info.serviceName
                Log.d(TAG, "NSD registered as ${info.serviceName} on port $port")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD registration failed: $errorCode")
            }

            override fun onServiceUnregistered(arg0: NsdServiceInfo) {
                activeServiceName = null
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }

        registrationListener = listener
        try {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "registerService threw", e)
        }
    }

    private fun unregisterServiceLocked() {
        val manager = nsdManager ?: return
        val listener = registrationListener ?: return
        registrationListener = null
        try {
            manager.unregisterService(listener)
        } catch (_: Exception) {
        }
    }

    private fun startDiscoveryLocked() {
        val manager = nsdManager ?: return
        if (discoveryListener != null) return

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                _nodeStatus.update { it.copy(isDiscovering = true) }
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("_spesavicino")) return
                if (service.serviceName == activeServiceName) return
                scope.launch { resolveDiscoveredService(service) }
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                val toRemove = peersMap.entries
                    .filter { !it.value.isManual && it.value.serviceName == service.serviceName }
                    .map { it.key }
                toRemove.forEach { peersMap.remove(it) }
                publishPeersList()
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _nodeStatus.update { it.copy(isDiscovering = false) }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "NSD start discovery failed: $errorCode")
                _nodeStatus.update { it.copy(isDiscovering = false) }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                _nodeStatus.update { it.copy(isDiscovering = false) }
            }
        }

        discoveryListener = listener
        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "discoverServices threw", e)
        }
    }

    private fun stopDiscoveryLocked() {
        val manager = nsdManager ?: return
        val listener = discoveryListener ?: return
        discoveryListener = null
        try {
            manager.stopServiceDiscovery(listener)
        } catch (_: Exception) {
        }
        _nodeStatus.update { it.copy(isDiscovering = false) }
    }

    private suspend fun resolveDiscoveredService(service: NsdServiceInfo) {
        val manager = nsdManager ?: return
        resolveMutex.withLock {
            withTimeoutOrNull(5_000L) {
                kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                    val resolveListener = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            if (cont.isActive) cont.resumeWith(Result.success(Unit))
                        }

                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            val hostAddress = extractHostAddress(resolved)
                            val port = resolved.port
                            val attrs = resolved.attributes
                            val peerProfileId = attrs["pid"]?.decodeToString()?.trim().orEmpty()
                            val peerUsername = attrs["usr"]?.decodeToString()?.trim().orEmpty()
                            val peerFamilyId = attrs["fid"]?.decodeToString()?.trim()?.takeIf { it.isNotEmpty() }
                            val peerFamilyName = attrs["fnm"]?.decodeToString()?.trim()?.takeIf { it.isNotEmpty() }

                            val myProfileId = currentProfile?.profileId
                            if (!hostAddress.isNullOrBlank() && port > 0 && peerProfileId != myProfileId) {
                                val peer = DiscoveredPeer(
                                    serviceName = resolved.serviceName,
                                    hostAddress = hostAddress,
                                    port = port,
                                    profileId = peerProfileId.ifBlank { resolved.serviceName },
                                    username = peerUsername.ifBlank { "Dispositivo vicino" },
                                    familyId = peerFamilyId,
                                    familyName = peerFamilyName,
                                    isManual = false,
                                    lastSeenMillis = System.currentTimeMillis()
                                )
                                peersMap[peer.endpointKey] = peer
                                publishPeersList()

                                val activeFam = currentFamily
                                if (activeFam != null && peerFamilyId == activeFam.id) {
                                    scope.launch {
                                        persistPeer(peer, activeFam.id)
                                        syncWithPeer(peer, activeFam.id)
                                    }
                                }
                            }
                            if (cont.isActive) cont.resumeWith(Result.success(Unit))
                        }
                    }
                    try {
                        @Suppress("DEPRECATION")
                        manager.resolveService(service, resolveListener)
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resumeWith(Result.success(Unit))
                    }
                }
            }
        }
    }

    private fun extractHostAddress(info: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val addrs = info.hostAddresses
            val ipv4 = addrs.firstOrNull { it is Inet4Address } ?: addrs.firstOrNull()
            if (ipv4 != null) return ipv4.hostAddress
        }
        @Suppress("DEPRECATION")
        return info.host?.hostAddress
    }

    private fun publishPeersList() {
        _discoveredPeers.value = peersMap.values
            .sortedWith(compareByDescending<DiscoveredPeer> { it.isManual }.thenBy { it.username })
    }

    private fun startPeriodicSyncLoop() {
        periodicSyncJob?.cancel()
        periodicSyncJob = scope.launch {
            while (isActive) {
                delay(currentPollDelayMs)
                if (!isForeground) continue
                val family = currentFamily ?: continue
                val result = syncFamilyWithAllPeersDetailed(family.id)
                currentPollDelayMs = if (result.hadDataChanges) {
                    BASE_POLL_INTERVAL_MS
                } else {
                    (currentPollDelayMs * 2).coerceAtMost(MAX_POLL_INTERVAL_MS)
                }
            }
        }
    }

    fun triggerImmediateSync(familyId: String) {
        currentPollDelayMs = BASE_POLL_INTERVAL_MS
        scope.launch {
            syncFamilyWithAllPeers(familyId)
        }
    }

    private data class SyncRunSummary(
        val reachablePeersCount: Int,
        val hadDataChanges: Boolean
    )

    suspend fun syncFamilyWithAllPeers(familyId: String): Int =
        syncFamilyWithAllPeersDetailed(familyId).reachablePeersCount

    private suspend fun syncFamilyWithAllPeersDetailed(familyId: String): SyncRunSummary {
        val targets = peersMap.values.filter {
            it.familyId == null || it.familyId == familyId
        }
        var reachableCount = 0
        var anyDataChange = false
        for (peer in targets) {
            when (syncWithPeerOutcome(peer, familyId)) {
                PeerSyncResult.UNCHANGED -> reachableCount++
                PeerSyncResult.SYNCED_DELTA -> {
                    reachableCount++
                    anyDataChange = true
                }
                PeerSyncResult.FAILED -> Unit
            }
        }
        return SyncRunSummary(reachableCount, anyDataChange)
    }

    suspend fun addManualPeerAndSync(host: String, port: Int, activeFamilyId: String?): Result<DiscoveredPeer> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanHost = host.trim()
                require(cleanHost.isNotEmpty()) { "Inserisci un indirizzo IP valido." }
                require(port in 1..65535) { "Porta non valida (1-65535)." }

                val pingReq = JSONObject().apply {
                    put("type", "PING_INFO")
                    put("senderProfileId", currentProfile?.profileId.orEmpty())
                    put("senderUsername", currentProfile?.username.orEmpty())
                    put("senderPort", _nodeStatus.value.localPort)
                    put("familyId", currentFamily?.id.orEmpty())
                    put("familyName", currentFamily?.name.orEmpty())
                }
                val resp = sendTcpRequest(cleanHost, port, pingReq)
                val peerProfileId = resp.optString("profileId", "$cleanHost:$port")
                val peerUsername = resp.optString("username", "Dispositivo $cleanHost")
                val peerFamilyId = resp.optString("familyId", "").takeIf { it.isNotBlank() }
                val peerFamilyName = resp.optString("familyName", "").takeIf { it.isNotBlank() }

                val peer = DiscoveredPeer(
                    serviceName = "Manual-$cleanHost",
                    hostAddress = cleanHost,
                    port = port,
                    profileId = peerProfileId,
                    username = peerUsername,
                    familyId = peerFamilyId,
                    familyName = peerFamilyName,
                    isManual = true,
                    lastSeenMillis = System.currentTimeMillis()
                )
                peersMap[peer.endpointKey] = peer
                publishPeersList()

                if (activeFamilyId != null && (peerFamilyId == null || peerFamilyId == activeFamilyId)) {
                    persistPeer(peer, activeFamilyId)
                    syncWithPeer(peer, activeFamilyId)
                }
                peer
            }
        }

    suspend fun joinViaInviteLink(rawInput: String): Result<FamilySyncSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val profile = currentProfile ?: error("Profilo locale non configurato.")
            val parsed = InviteLinkCodec.parse(rawInput)
                ?: error("Link o codice di invito non valido. Incolla il link ricevuto da un familiare.")

            val localMatch = repository.findLocalFamilyByInviteCode(parsed.inviteCode)
            if (localMatch != null) {
                val localSnapshot = repository.acceptJoinRequestLocally(
                    inviteCode = parsed.inviteCode,
                    requesterProfileId = profile.profileId,
                    requesterUsername = profile.username
                )
                if (localSnapshot != null) {
                    repository.saveJoinedFamilySnapshot(localSnapshot, profile.profileId)
                    return@runCatching localSnapshot
                }
            }

            val triedEndpoints = mutableSetOf<String>()
            val ownIp = _nodeStatus.value.localIpAddress
            val ownPort = _nodeStatus.value.localPort

            suspend fun tryCandidates(): Pair<FamilySyncSnapshot?, String?> {
                val candidates = mutableListOf<Pair<String, Int>>()
                if (!parsed.host.isNullOrBlank() && parsed.port != null) {
                    val isSelf = parsed.host == ownIp && parsed.port == ownPort
                    if (!isSelf) {
                        candidates.add(parsed.host to parsed.port)
                    }
                }
                val prioritizedPeers = peersMap.values.sortedWith(
                    compareByDescending<DiscoveredPeer> {
                        !parsed.ownerProfileId.isNullOrBlank() && it.profileId == parsed.ownerProfileId
                    }.thenByDescending {
                        !parsed.familyName.isNullOrBlank() && it.familyName.equals(parsed.familyName, ignoreCase = true)
                    }
                )
                prioritizedPeers.forEach { peer ->
                    candidates.add(peer.hostAddress to peer.port)
                }

                var lastRejectionMessage: String? = null
                for ((host, port) in candidates) {
                    val key = "$host:$port"
                    if (!triedEndpoints.add(key)) continue
                    val attempt = requestJoinFamilyViaPeer(host, port, parsed.inviteCode)
                    if (attempt.isSuccess) {
                        return attempt.getOrThrow() to null
                    }
                    val msg = attempt.exceptionOrNull()?.message
                    if (!msg.isNullOrBlank() && msg.contains("Codice invito", ignoreCase = true)) {
                        lastRejectionMessage = msg
                    }
                }
                return null to lastRejectionMessage
            }

            val (firstSnap, firstRejection) = tryCandidates()
            if (firstSnap != null) return@runCatching firstSnap

            if (peersMap.isEmpty()) {
                repeat(5) {
                    delay(300L)
                    if (peersMap.isNotEmpty()) {
                        val (retrySnap, retryRejection) = tryCandidates()
                        if (retrySnap != null) return@runCatching retrySnap
                        if (retryRejection != null) error(retryRejection)
                    }
                }
            }

            if (firstRejection != null) {
                error(firstRejection)
            }
            error(
                "Nessun dispositivo della famiglia trovato sulla rete Wi-Fi. Assicurati che entrambi siate sullo stesso Wi-Fi con SpesaVicino aperto."
            )
        }
    }

    suspend fun requestJoinFamilyViaPeer(
        host: String,
        port: Int,
        inviteCode: String
    ): Result<FamilySyncSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val profile = currentProfile ?: error("Profilo locale non configurato.")
            val cleanCode = inviteCode.trim().uppercase()
            require(cleanCode.length >= 4) { "Inserisci un codice invito valido." }

            val req = JSONObject().apply {
                put("type", "JOIN_REQUEST")
                put("senderProfileId", profile.profileId)
                put("senderUsername", profile.username)
                put("senderPort", _nodeStatus.value.localPort)
                put("inviteCode", cleanCode)
            }
            val resp = sendTcpRequest(host, port, req)
            when (resp.optString("type")) {
                "JOIN_ACCEPTED" -> {
                    val snapshot = decodeSnapshot(resp.getJSONObject("snapshot"))
                    repository.saveJoinedFamilySnapshot(snapshot, profile.profileId)
                    val peerProfileId = resp.optString("responderProfileId", "")
                    val peerUsername = resp.optString("responderUsername", "Familiare")
                    val peer = DiscoveredPeer(
                        serviceName = "Peer-${host}",
                        hostAddress = host,
                        port = port,
                        profileId = peerProfileId.ifBlank { "$host:$port" },
                        username = peerUsername,
                        familyId = snapshot.family.id,
                        familyName = snapshot.family.name,
                        isManual = true,
                        lastSeenMillis = System.currentTimeMillis()
                    )
                    peersMap[peer.endpointKey] = peer
                    publishPeersList()
                    persistPeer(peer, snapshot.family.id)
                    val digest = repository.computeFamilyDigest(snapshot.family.id)
                    if (digest != null) {
                        repository.updateKnownPeerSyncState(peer.endpointKey, digest, System.currentTimeMillis())
                    }
                    _nodeStatus.update { it.copy(lastSyncMillis = System.currentTimeMillis()) }
                    snapshot
                }
                else -> {
                    val errMsg = resp.optString("message", "Codice invito non trovato sul dispositivo selezionato.")
                    error(errMsg)
                }
            }
        }
    }

    private enum class PeerSyncResult {
        UNCHANGED,
        SYNCED_DELTA,
        FAILED
    }

    private suspend fun syncWithPeer(peer: DiscoveredPeer, familyId: String): Boolean =
        syncWithPeerOutcome(peer, familyId) != PeerSyncResult.FAILED

    private suspend fun syncWithPeerOutcome(peer: DiscoveredPeer, familyId: String): PeerSyncResult =
        withContext(Dispatchers.IO) {
            try {
                val profile = currentProfile ?: return@withContext PeerSyncResult.FAILED
                val localDigest = repository.computeFamilyDigest(familyId) ?: return@withContext PeerSyncResult.FAILED
                val knownPeer = repository.getKnownPeer(peer.endpointKey)
                val rawSince = knownPeer?.lastSyncedAtMillis ?: 0L
                val sinceMillis = if (rawSince > 0L) (rawSince - 50L).coerceAtLeast(1L) else 0L

                val pingReq = JSONObject().apply {
                    put("type", "SYNC_PING")
                    put("senderProfileId", profile.profileId)
                    put("senderUsername", profile.username)
                    put("senderPort", _nodeStatus.value.localPort)
                    put("familyId", familyId)
                    put("digest", localDigest)
                    put("sinceMillis", sinceMillis)
                }
                val pingResp = sendTcpRequest(peer.hostAddress, peer.port, pingReq)
                val now = System.currentTimeMillis()

                when (pingResp.optString("type")) {
                    "SYNC_UNCHANGED" -> {
                        persistPeer(peer, familyId)
                        repository.updateKnownPeerSyncState(peer.endpointKey, localDigest, now)
                        recordSavings(skippedInc = 1, bytesSavedInc = ESTIMATED_FULL_SNAPSHOT_BYTES)
                        peersMap[peer.endpointKey] = peer.copy(
                            familyId = familyId,
                            lastSeenMillis = now
                        )
                        publishPeersList()
                        _nodeStatus.update { it.copy(lastSyncMillis = now) }
                        PeerSyncResult.UNCHANGED
                    }

                    "SYNC_DELTA_NEEDED" -> {
                        var anyRemoteChanges = false
                        if (pingResp.has("snapshot")) {
                            val remoteDelta = decodeSnapshot(pingResp.getJSONObject("snapshot"))
                            val events = repository.mergeRemoteSnapshot(remoteDelta, profile.profileId)
                            anyRemoteChanges = events.addedItems.isNotEmpty() ||
                                events.checkedItems.isNotEmpty() ||
                                events.uncheckedItems.isNotEmpty() ||
                                events.removedLocalUser ||
                                remoteDelta.items.isNotEmpty() ||
                                remoteDelta.members.isNotEmpty()
                            onRemoteSyncEvents(familyId, events)
                        }

                        val rawServerSince = pingResp.optLong("sinceMillis", 0L)
                        val serverSinceMillis = if (rawServerSince > 0L) (rawServerSince - 50L).coerceAtLeast(1L) else 0L
                        val deltaToPush = repository.buildDeltaSnapshot(familyId, serverSinceMillis)
                        if (deltaToPush != null &&
                            (serverSinceMillis == 0L || deltaToPush.items.isNotEmpty() || deltaToPush.members.isNotEmpty() || deltaToPush.activities.isNotEmpty())
                        ) {
                            val pushReq = JSONObject().apply {
                                put("type", "SYNC_EXCHANGE")
                                put("senderProfileId", profile.profileId)
                                put("senderUsername", profile.username)
                                put("senderPort", _nodeStatus.value.localPort)
                                put("familyId", familyId)
                                put("sinceMillis", serverSinceMillis)
                                put("snapshot", encodeSnapshot(deltaToPush))
                            }
                            val ack = sendTcpRequest(peer.hostAddress, peer.port, pushReq)
                            if (ack.optString("type") == "SYNC_ACK" && ack.has("snapshot")) {
                                val remoteSnapshot = decodeSnapshot(ack.getJSONObject("snapshot"))
                                val events = repository.mergeRemoteSnapshot(remoteSnapshot, profile.profileId)
                                onRemoteSyncEvents(familyId, events)
                            }
                        }

                        val postDigest = repository.computeFamilyDigest(familyId) ?: localDigest
                        val syncDoneAt = System.currentTimeMillis()
                        persistPeer(peer, familyId)
                        repository.updateKnownPeerSyncState(peer.endpointKey, postDigest, syncDoneAt)
                        if (serverSinceMillis > 0L) {
                            recordSavings(skippedInc = 0, bytesSavedInc = 600L)
                        }
                        peersMap[peer.endpointKey] = peer.copy(
                            familyId = familyId,
                            lastSeenMillis = syncDoneAt
                        )
                        publishPeersList()
                        _nodeStatus.update { it.copy(lastSyncMillis = syncDoneAt) }
                        if (anyRemoteChanges) PeerSyncResult.SYNCED_DELTA else PeerSyncResult.UNCHANGED
                    }

                    // Fallback for legacy peer responding directly with SYNC_ACK
                    "SYNC_ACK" -> {
                        if (pingResp.has("snapshot")) {
                            val remoteSnapshot = decodeSnapshot(pingResp.getJSONObject("snapshot"))
                            val events = repository.mergeRemoteSnapshot(remoteSnapshot, profile.profileId)
                            onRemoteSyncEvents(familyId, events)
                        }
                        val postDigest = repository.computeFamilyDigest(familyId) ?: localDigest
                        persistPeer(peer, familyId)
                        repository.updateKnownPeerSyncState(peer.endpointKey, postDigest, now)
                        _nodeStatus.update { it.copy(lastSyncMillis = now) }
                        PeerSyncResult.SYNCED_DELTA
                    }

                    else -> PeerSyncResult.FAILED
                }
            } catch (e: Exception) {
                Log.d(TAG, "Sync with ${peer.endpointKey} failed: ${e.message}")
                PeerSyncResult.FAILED
            }
        }

    private suspend fun persistPeer(peer: DiscoveredPeer, familyId: String) {
        val existing = repository.getKnownPeer(peer.endpointKey)
        repository.upsertKnownPeer(
            KnownPeer(
                endpointKey = peer.endpointKey,
                profileId = peer.profileId,
                username = peer.username,
                familyId = familyId,
                familyName = peer.familyName ?: existing?.familyName,
                hostAddress = peer.hostAddress,
                port = peer.port,
                lastSyncedDigest = existing?.lastSyncedDigest,
                lastSyncedAtMillis = existing?.lastSyncedAtMillis ?: 0L,
                lastSeenMillis = System.currentTimeMillis()
            )
        )
    }

    private fun recordSavings(skippedInc: Int, bytesSavedInc: Long) {
        syncPrefs.recordEfficiencySavings(skippedInc, bytesSavedInc)
        _nodeStatus.update {
            it.copy(
                skippedNoChangeSyncs = it.skippedNoChangeSyncs + skippedInc,
                estimatedBytesSaved = it.estimatedBytesSaved + bytesSavedInc
            )
        }
    }

    private suspend fun handleIncomingConnection(client: Socket) {
        try {
            client.soTimeout = SOCKET_TIMEOUT_MS
            val remoteIp = client.inetAddress?.hostAddress
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(client.getOutputStream(), Charsets.UTF_8))

            val rawLine = reader.readLine() ?: return
            val req = P2pWireCodec.decodeWireLine(rawLine)
            val type = req.optString("type")
            val senderProfileId = req.optString("senderProfileId")
            val senderUsername = req.optString("senderUsername", "Familiare")
            val senderPort = req.optInt("senderPort", 0)
            val localProfile = currentProfile

            if (!remoteIp.isNullOrBlank() && senderPort > 0 && senderProfileId.isNotBlank() && senderProfileId != localProfile?.profileId) {
                val key = "$remoteIp:$senderPort"
                val existing = peersMap[key]
                val incomingFamilyId = req.optString("familyId").takeIf { it.isNotBlank() } ?: existing?.familyId
                val updatedPeer = DiscoveredPeer(
                    serviceName = existing?.serviceName ?: "Peer-$remoteIp",
                    hostAddress = remoteIp,
                    port = senderPort,
                    profileId = senderProfileId,
                    username = senderUsername,
                    familyId = incomingFamilyId,
                    familyName = req.optString("familyName").takeIf { it.isNotBlank() } ?: existing?.familyName,
                    isManual = existing?.isManual ?: false,
                    lastSeenMillis = System.currentTimeMillis()
                )
                peersMap[key] = updatedPeer
                publishPeersList()
                if (!incomingFamilyId.isNullOrBlank()) {
                    persistPeer(updatedPeer, incomingFamilyId)
                }
            }

            val response = when (type) {
                "PING_INFO" -> JSONObject().apply {
                    put("type", "PONG_INFO")
                    put("profileId", localProfile?.profileId.orEmpty())
                    put("username", localProfile?.username.orEmpty())
                    put("familyId", currentFamily?.id.orEmpty())
                    put("familyName", currentFamily?.name.orEmpty())
                }

                "SYNC_PING" -> {
                    val familyId = req.optString("familyId")
                    val incomingDigest = req.optString("digest")
                    val clientSinceMillis = req.optLong("sinceMillis", 0L)
                    val localDigest = repository.computeFamilyDigest(familyId)

                    if (!localDigest.isNullOrBlank() && incomingDigest == localDigest) {
                        recordSavings(skippedInc = 1, bytesSavedInc = ESTIMATED_FULL_SNAPSHOT_BYTES)
                        _nodeStatus.update { it.copy(lastSyncMillis = System.currentTimeMillis()) }
                        JSONObject().apply {
                            put("type", "SYNC_UNCHANGED")
                        }
                    } else {
                        val peerKey = if (!remoteIp.isNullOrBlank() && senderPort > 0) "$remoteIp:$senderPort" else ""
                        val rawServerSince = if (peerKey.isNotBlank()) {
                            repository.getKnownPeer(peerKey)?.lastSyncedAtMillis ?: 0L
                        } else {
                            0L
                        }
                        val serverSinceMillis = if (rawServerSince > 0L) (rawServerSince - 50L).coerceAtLeast(1L) else 0L
                        val safeClientSince = if (clientSinceMillis > 0L) (clientSinceMillis - 50L).coerceAtLeast(1L) else 0L
                        val delta = repository.buildDeltaSnapshot(familyId, safeClientSince)
                        JSONObject().apply {
                            put("type", "SYNC_DELTA_NEEDED")
                            put("sinceMillis", serverSinceMillis)
                            if (delta != null) {
                                put("snapshot", encodeSnapshot(delta))
                            }
                        }
                    }
                }

                "JOIN_REQUEST" -> {
                    val inviteCode = req.optString("inviteCode")
                    val snapshot = repository.acceptJoinRequestLocally(
                        inviteCode = inviteCode,
                        requesterProfileId = senderProfileId,
                        requesterUsername = senderUsername
                    )
                    if (snapshot != null) {
                        if (!remoteIp.isNullOrBlank() && senderPort > 0) {
                            val key = "$remoteIp:$senderPort"
                            val peer = DiscoveredPeer(
                                serviceName = "Peer-$remoteIp",
                                hostAddress = remoteIp,
                                port = senderPort,
                                profileId = senderProfileId,
                                username = senderUsername,
                                familyId = snapshot.family.id,
                                familyName = snapshot.family.name,
                                isManual = peersMap[key]?.isManual ?: false,
                                lastSeenMillis = System.currentTimeMillis()
                            )
                            peersMap[key] = peer
                            publishPeersList()
                            persistPeer(peer, snapshot.family.id)
                        }
                        triggerImmediateSync(snapshot.family.id)
                        JSONObject().apply {
                            put("type", "JOIN_ACCEPTED")
                            put("responderProfileId", localProfile?.profileId.orEmpty())
                            put("responderUsername", localProfile?.username.orEmpty())
                            put("snapshot", encodeSnapshot(snapshot))
                        }
                    } else {
                        JSONObject().apply {
                            put("type", "JOIN_REJECTED")
                            put("message", "Codice invito \"$inviteCode\" non presente su questo dispositivo.")
                        }
                    }
                }

                "SYNC_EXCHANGE" -> {
                    val familyId = req.optString("familyId")
                    val clientSinceMillis = req.optLong("sinceMillis", 0L)
                    val incomingSnapshot = decodeSnapshot(req.getJSONObject("snapshot"))
                    val localId = localProfile?.profileId.orEmpty()
                    val events = repository.mergeRemoteSnapshot(incomingSnapshot, localId)
                    onRemoteSyncEvents(familyId, events)
                    val now = System.currentTimeMillis()
                    _nodeStatus.update { it.copy(lastSyncMillis = now) }

                    val postDigest = repository.computeFamilyDigest(familyId)
                    if (!remoteIp.isNullOrBlank() && senderPort > 0 && postDigest != null) {
                        repository.updateKnownPeerSyncState("$remoteIp:$senderPort", postDigest, now)
                    }

                    val updatedDelta = if (clientSinceMillis > 0L) {
                        repository.buildDeltaSnapshot(familyId, clientSinceMillis)
                    } else {
                        repository.buildFamilySnapshot(familyId)
                    }
                    JSONObject().apply {
                        put("type", "SYNC_ACK")
                        if (updatedDelta != null) {
                            put("snapshot", encodeSnapshot(updatedDelta))
                        }
                    }
                }

                else -> JSONObject().apply {
                    put("type", "ERROR")
                    put("message", "Richiesta P2P sconosciuta")
                }
            }

            val (wireResp, saved) = P2pWireCodec.encodeWireLine(response)
            if (saved > 0L) {
                recordSavings(skippedInc = 0, bytesSavedInc = saved)
            }
            writer.write(wireResp)
            writer.write("\n")
            writer.flush()
        } catch (e: Exception) {
            Log.d(TAG, "Error handling incoming peer socket: ${e.message}")
        } finally {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun sendTcpRequest(
        host: String,
        port: Int,
        payload: JSONObject,
        timeoutMs: Int = SOCKET_TIMEOUT_MS
    ): JSONObject {
        val (wireReq, saved) = P2pWireCodec.encodeWireLine(payload)
        if (saved > 0L) {
            recordSavings(skippedInc = 0, bytesSavedInc = saved)
        }
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = timeoutMs
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            writer.write(wireReq)
            writer.write("\n")
            writer.flush()
            val responseLine = reader.readLine()
                ?: error("Nessuna risposta dal dispositivo.")
            return P2pWireCodec.decodeWireLine(responseLine)
        }
    }

    private fun resolveLocalIpv4Address(): String? {
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNetwork = cm?.activeNetwork
            val linkProps = cm?.getLinkProperties(activeNetwork)
            val linkIpv4 = linkProps?.linkAddresses
                ?.map { it.address }
                ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress
            if (!linkIpv4.isNullOrBlank()) return linkIpv4
        } catch (_: Exception) {
        }

        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        /**
         * Headless low-power background sync invoked by WorkManager under Wi-Fi + battery constraints.
         * Tries persisted Room KnownPeers directly without waking NSD multicast first, falling back
         * to a short 3.5-second bounded NSD burst only if no known peer responds.
         */
        suspend fun runHeadlessBackgroundSync(
            context: Context,
            repository: LocalFamilyRepository,
            notificationHelper: FamilyNotificationHelper,
            profile: LocalUserProfile,
            familyId: String
        ): Int = withContext(Dispatchers.IO) {
            val manager = PeerToPeerSyncManager(
                context = context.applicationContext,
                repository = repository,
                onRemoteSyncEvents = { _, events ->
                    dispatchBackgroundNotifications(notificationHelper, events)
                }
            )
            try {
                manager.currentProfile = profile
                val family = repository.buildFamilySnapshot(familyId)?.family
                manager.currentFamily = family
                manager.preloadKnownPeers(familyId)

                var synced = manager.syncFamilyWithAllPeers(familyId)
                if (synced == 0) {
                    // Brief bounded NSD burst (max 3.5s) then immediately release MulticastLock
                    manager.acquireMulticastLock()
                    try {
                        manager.startDiscoveryLocked()
                        delay(3_200L)
                        synced = manager.syncFamilyWithAllPeers(familyId)
                    } finally {
                        manager.stopDiscoveryLocked()
                        manager.releaseMulticastLock()
                    }
                }
                synced
            } finally {
                manager.shutdown()
            }
        }

        private fun dispatchBackgroundNotifications(
            notificationHelper: FamilyNotificationHelper,
            events: RemoteSyncEvents
        ) {
            events.addedItems.firstOrNull()?.let { added ->
                notificationHelper.notifyFamilyChange(
                    title = "${added.addedByName} ha aggiunto un articolo",
                    body = "${added.name} (${added.quantity} ${added.unit})",
                    notificationKey = "bg_add_${added.id}"
                )
            }
            events.checkedItems.firstOrNull()?.let { checked ->
                val actor = checked.checkedByName ?: "Un familiare"
                notificationHelper.notifyFamilyChange(
                    title = "$actor ha spuntato un articolo",
                    body = "${checked.name} (${checked.quantity} ${checked.unit})",
                    notificationKey = "bg_chk_${checked.id}"
                )
            }
        }

        fun encodeSnapshot(snapshot: FamilySyncSnapshot): JSONObject {
            return JSONObject().apply {
                put("family", JSONObject().apply {
                    put("id", snapshot.family.id)
                    put("name", snapshot.family.name)
                    put("inviteCode", snapshot.family.inviteCode)
                    put("ownerProfileId", snapshot.family.ownerProfileId)
                    put("createdAtMillis", snapshot.family.createdAtMillis)
                    put("updatedAtMillis", snapshot.family.updatedAtMillis)
                    put("deleted", snapshot.family.deleted)
                })
                put("members", JSONArray().apply {
                    snapshot.members.forEach { m ->
                        put(JSONObject().apply {
                            put("id", m.id)
                            put("familyId", m.familyId)
                            put("profileId", m.profileId)
                            put("username", m.username)
                            put("role", m.role)
                            put("joinedAtMillis", m.joinedAtMillis)
                            put("updatedAtMillis", m.updatedAtMillis)
                            put("removed", m.removed)
                        })
                    }
                })
                put("items", JSONArray().apply {
                    snapshot.items.forEach { item ->
                        put(JSONObject().apply {
                            put("id", item.id)
                            put("familyId", item.familyId)
                            put("name", item.name)
                            put("quantity", item.quantity)
                            put("unit", item.unit)
                            put("category", item.category)
                            put("note", item.note ?: JSONObject.NULL)
                            put("checked", item.checked)
                            put("addedByProfileId", item.addedByProfileId)
                            put("addedByName", item.addedByName)
                            put("checkedByProfileId", item.checkedByProfileId ?: JSONObject.NULL)
                            put("checkedByName", item.checkedByName ?: JSONObject.NULL)
                            put("createdAtMillis", item.createdAtMillis)
                            put("updatedAtMillis", item.updatedAtMillis)
                            put("deleted", item.deleted)
                        })
                    }
                })
                put("activities", JSONArray().apply {
                    snapshot.activities.forEach { act ->
                        put(JSONObject().apply {
                            put("id", act.id)
                            put("familyId", act.familyId)
                            put("itemId", act.itemId)
                            put("itemName", act.itemName)
                            put("action", act.action)
                            put("actorProfileId", act.actorProfileId)
                            put("actorName", act.actorName)
                            put("createdAtMillis", act.createdAtMillis)
                        })
                    }
                })
            }
        }

        fun decodeSnapshot(obj: JSONObject): FamilySyncSnapshot {
            val famObj = obj.getJSONObject("family")
            val family = Family(
                id = famObj.getString("id"),
                name = famObj.getString("name"),
                inviteCode = famObj.getString("inviteCode"),
                ownerProfileId = famObj.getString("ownerProfileId"),
                createdAtMillis = famObj.getLong("createdAtMillis"),
                updatedAtMillis = famObj.getLong("updatedAtMillis"),
                deleted = famObj.optBoolean("deleted", false)
            )

            val membersArr = obj.optJSONArray("members") ?: JSONArray()
            val members = buildList {
                for (i in 0 until membersArr.length()) {
                    val m = membersArr.getJSONObject(i)
                    add(
                        FamilyMember(
                            id = m.getString("id"),
                            familyId = m.getString("familyId"),
                            profileId = m.getString("profileId"),
                            username = m.getString("username"),
                            role = m.optString("role", "MEMBER"),
                            joinedAtMillis = m.optLong("joinedAtMillis", 0L),
                            updatedAtMillis = m.optLong("updatedAtMillis", 0L),
                            removed = m.optBoolean("removed", false)
                        )
                    )
                }
            }

            val itemsArr = obj.optJSONArray("items") ?: JSONArray()
            val items = buildList {
                for (i in 0 until itemsArr.length()) {
                    val itObj = itemsArr.getJSONObject(i)
                    add(
                        ShoppingItem(
                            id = itObj.getString("id"),
                            familyId = itObj.getString("familyId"),
                            name = itObj.getString("name"),
                            quantity = itObj.optLong("quantity", 1L),
                            unit = itObj.optString("unit", "pz"),
                            category = itObj.optString("category", "Altro"),
                            note = itObj.optString("note", "").takeIf { s -> s.isNotBlank() && s != "null" },
                            checked = itObj.optBoolean("checked", false),
                            addedByProfileId = itObj.optString("addedByProfileId", ""),
                            addedByName = itObj.optString("addedByName", ""),
                            checkedByProfileId = itObj.optString("checkedByProfileId", "").takeIf { s -> s.isNotBlank() && s != "null" },
                            checkedByName = itObj.optString("checkedByName", "").takeIf { s -> s.isNotBlank() && s != "null" },
                            createdAtMillis = itObj.optLong("createdAtMillis", 0L),
                            updatedAtMillis = itObj.optLong("updatedAtMillis", 0L),
                            deleted = itObj.optBoolean("deleted", false)
                        )
                    )
                }
            }

            val actArr = obj.optJSONArray("activities") ?: JSONArray()
            val activities = buildList {
                for (i in 0 until actArr.length()) {
                    val a = actArr.getJSONObject(i)
                    add(
                        FamilyActivity(
                            id = a.getString("id"),
                            familyId = a.getString("familyId"),
                            itemId = a.getString("itemId"),
                            itemName = a.getString("itemName"),
                            action = a.optString("action", "ADDED"),
                            actorProfileId = a.optString("actorProfileId", ""),
                            actorName = a.optString("actorName", ""),
                            createdAtMillis = a.optLong("createdAtMillis", 0L)
                        )
                    )
                }
            }

            return FamilySyncSnapshot(
                family = family,
                members = members,
                items = items,
                activities = activities
            )
        }
    }
}
