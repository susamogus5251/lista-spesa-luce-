package com.example.p2p

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.example.data.local.LocalFamilyRepository
import com.example.model.DiscoveredPeer
import com.example.model.Family
import com.example.model.FamilyActivity
import com.example.model.FamilyMember
import com.example.model.FamilySyncSnapshot
import com.example.model.LocalUserProfile
import com.example.model.P2pNodeStatus
import com.example.model.RemoteSyncEvents
import com.example.model.ShoppingItem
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "PeerToPeerSync"
private const val SERVICE_TYPE = "_spesavicino._tcp."
private const val SOCKET_TIMEOUT_MS = 8000
private const val PERIODIC_SYNC_MS = 12_000L

class PeerToPeerSyncManager(
    context: Context,
    private val repository: LocalFamilyRepository,
    private val onRemoteSyncEvents: (familyId: String, events: RemoteSyncEvents) -> Unit
) {
    private val appContext = context.applicationContext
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

    private val peersMap = ConcurrentHashMap<String, DiscoveredPeer>()

    private val _discoveredPeers = MutableStateFlow<List<DiscoveredPeer>>(emptyList())
    val discoveredPeers: StateFlow<List<DiscoveredPeer>> = _discoveredPeers.asStateFlow()

    private val _nodeStatus = MutableStateFlow(P2pNodeStatus())
    val nodeStatus: StateFlow<P2pNodeStatus> = _nodeStatus.asStateFlow()

    fun start(profile: LocalUserProfile, family: Family?) {
        currentProfile = profile
        currentFamily = family

        if (serverSocket == null || serverSocket?.isClosed == true) {
            startTcpServer()
        } else {
            refreshNsdRegistration()
        }

        if (periodicSyncJob == null || periodicSyncJob?.isActive != true) {
            startPeriodicSyncLoop()
        }
    }

    fun updateActiveState(profile: LocalUserProfile, family: Family?) {
        val changedIdentity = currentProfile?.profileId != profile.profileId ||
            currentProfile?.username != profile.username ||
            currentFamily?.id != family?.id ||
            currentFamily?.name != family?.name
        currentProfile = profile
        currentFamily = family
        if (changedIdentity && _nodeStatus.value.localPort > 0) {
            refreshNsdRegistration()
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
                            "Nodo P2P attivo su $localIp:$port"
                        } else {
                            "Nodo P2P in ascolto sulla porta $port"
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
        if (port <= 0) return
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

                            // Auto-sync if peer belongs to active family
                            val activeFam = currentFamily
                            if (activeFam != null && peerFamilyId == activeFam.id) {
                                scope.launch { syncWithPeer(peer, activeFam.id) }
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
                delay(PERIODIC_SYNC_MS)
                val family = currentFamily ?: continue
                syncFamilyWithAllPeers(family.id)
            }
        }
    }

    fun triggerImmediateSync(familyId: String) {
        scope.launch {
            syncFamilyWithAllPeers(familyId)
        }
    }

    suspend fun syncFamilyWithAllPeers(familyId: String): Int {
        val targets = peersMap.values.filter {
            it.familyId == null || it.familyId == familyId
        }
        var syncedCount = 0
        for (peer in targets) {
            if (syncWithPeer(peer, familyId)) {
                syncedCount++
            }
        }
        return syncedCount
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
                    syncWithPeer(peer, activeFamilyId)
                }
                peer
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
            require(cleanCode.length >= 6) { "Inserisci un codice invito valido." }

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

    private suspend fun syncWithPeer(peer: DiscoveredPeer, familyId: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val profile = currentProfile ?: return@withContext false
                val snapshot = repository.buildFamilySnapshot(familyId) ?: return@withContext false
                val req = JSONObject().apply {
                    put("type", "SYNC_EXCHANGE")
                    put("senderProfileId", profile.profileId)
                    put("senderUsername", profile.username)
                    put("senderPort", _nodeStatus.value.localPort)
                    put("familyId", familyId)
                    put("snapshot", encodeSnapshot(snapshot))
                }
                val resp = sendTcpRequest(peer.hostAddress, peer.port, req)
                if (resp.optString("type") == "SYNC_ACK" && resp.has("snapshot")) {
                    val remoteSnapshot = decodeSnapshot(resp.getJSONObject("snapshot"))
                    val events = repository.mergeRemoteSnapshot(remoteSnapshot, profile.profileId)
                    onRemoteSyncEvents(familyId, events)
                    peersMap[peer.endpointKey] = peer.copy(
                        familyId = remoteSnapshot.family.id,
                        familyName = remoteSnapshot.family.name,
                        lastSeenMillis = System.currentTimeMillis()
                    )
                    publishPeersList()
                    _nodeStatus.update { it.copy(lastSyncMillis = System.currentTimeMillis()) }
                    true
                } else {
                    false
                }
            } catch (e: Exception) {
                Log.d(TAG, "Sync with ${peer.endpointKey} failed: ${e.message}")
                false
            }
        }

    private suspend fun handleIncomingConnection(client: Socket) {
        try {
            client.soTimeout = SOCKET_TIMEOUT_MS
            val remoteIp = client.inetAddress?.hostAddress
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(client.getOutputStream(), Charsets.UTF_8))

            val rawLine = reader.readLine() ?: return
            val req = JSONObject(rawLine)
            val type = req.optString("type")
            val senderProfileId = req.optString("senderProfileId")
            val senderUsername = req.optString("senderUsername", "Familiare")
            val senderPort = req.optInt("senderPort", 0)
            val localProfile = currentProfile

            if (!remoteIp.isNullOrBlank() && senderPort > 0 && senderProfileId.isNotBlank() && senderProfileId != localProfile?.profileId) {
                val key = "$remoteIp:$senderPort"
                val existing = peersMap[key]
                peersMap[key] = DiscoveredPeer(
                    serviceName = existing?.serviceName ?: "Peer-$remoteIp",
                    hostAddress = remoteIp,
                    port = senderPort,
                    profileId = senderProfileId,
                    username = senderUsername,
                    familyId = req.optString("familyId").takeIf { it.isNotBlank() } ?: existing?.familyId,
                    familyName = req.optString("familyName").takeIf { it.isNotBlank() } ?: existing?.familyName,
                    isManual = existing?.isManual ?: false,
                    lastSeenMillis = System.currentTimeMillis()
                )
                publishPeersList()
            }

            val response = when (type) {
                "PING_INFO" -> JSONObject().apply {
                    put("type", "PONG_INFO")
                    put("profileId", localProfile?.profileId.orEmpty())
                    put("username", localProfile?.username.orEmpty())
                    put("familyId", currentFamily?.id.orEmpty())
                    put("familyName", currentFamily?.name.orEmpty())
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
                            peersMap[key] = DiscoveredPeer(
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
                            publishPeersList()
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
                    val incomingSnapshot = decodeSnapshot(req.getJSONObject("snapshot"))
                    val localId = localProfile?.profileId.orEmpty()
                    val events = repository.mergeRemoteSnapshot(incomingSnapshot, localId)
                    onRemoteSyncEvents(familyId, events)
                    _nodeStatus.update { it.copy(lastSyncMillis = System.currentTimeMillis()) }

                    val updatedLocal = repository.buildFamilySnapshot(familyId)
                    JSONObject().apply {
                        put("type", "SYNC_ACK")
                        if (updatedLocal != null) {
                            put("snapshot", encodeSnapshot(updatedLocal))
                        }
                    }
                }

                else -> JSONObject().apply {
                    put("type", "ERROR")
                    put("message", "Richiesta P2P sconosciuta")
                }
            }

            writer.write(response.toString())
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

    private fun sendTcpRequest(host: String, port: Int, payload: JSONObject): JSONObject {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), SOCKET_TIMEOUT_MS)
            socket.soTimeout = SOCKET_TIMEOUT_MS
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            writer.write(payload.toString())
            writer.write("\n")
            writer.flush()
            val responseLine = reader.readLine()
                ?: error("Nessuna risposta dal dispositivo $host:$port.")
            return JSONObject(responseLine)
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

    private fun encodeSnapshot(snapshot: FamilySyncSnapshot): JSONObject {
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

    private fun decodeSnapshot(obj: JSONObject): FamilySyncSnapshot {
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
