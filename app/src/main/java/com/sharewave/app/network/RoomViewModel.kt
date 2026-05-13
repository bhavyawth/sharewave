package com.sharewave.app.network

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.sharewave.app.models.*
import com.sharewave.app.utils.NetworkUtils
import com.sharewave.app.utils.PrefsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class RoomViewModel(application: Application) : AndroidViewModel(application) {

    private val gson = Gson()
    private val prefs = PrefsManager(application)

    val peers = MutableLiveData<List<Peer>>(emptyList())
    val connectionStatus = MutableLiveData(ConnectionStatus.DISCONNECTED)
    val transfers = MutableLiveData<List<TransferInfo>>(emptyList())
    val snackbarMessage = MutableLiveData<String>()
    val incomingFileOffer = MutableLiveData<IncomingFileOffer?>()
    val currentRoom = MutableLiveData<Room?>()
    val isHostRole = MutableLiveData(false)
    val vibrateSignal = MutableLiveData<String>()
    val hostDisconnectedEvent = MutableLiveData<Boolean>()
    val kickedEvent = MutableLiveData<Boolean>()

    private var server: RoomServer? = null
    private var client: RoomClient? = null
    private var serverEventJob: kotlinx.coroutines.Job? = null
    private var clientEventJob: kotlinx.coroutines.Job? = null
    val fileTransferManager = FileTransferManager(application)
    val discoveryService = RoomDiscoveryService(application)

    private val _peerList = mutableListOf<Peer>()
    private val _transfers = mutableListOf<TransferInfo>()
    private val lastVibrateTimestamps = mutableMapOf<String, Long>()
    private val VIBRATE_COOLDOWN_MS = 5000L

    // Cache of peerId -> saved avatar file path (for remote peers)
    private val remoteAvatarCache = mutableMapOf<String, String>()

    private var selfPeer: Peer = Peer(
        id = prefs.userId,
        name = prefs.userName.ifEmpty { "Device-${prefs.userId.take(4)}" },
        ip = NetworkUtils.getLocalIpAddress(application),
        port = 0, isConnected = true,
        profilePicturePath = prefs.profilePicturePath.ifEmpty { null }
    )

    enum class ConnectionStatus {
        DISCONNECTED, CONNECTING, CONNECTED_HOST, CONNECTED_CLIENT, RECONNECTING
    }

    init {
        viewModelScope.launch {
            fileTransferManager.transferEvents.collect { event -> handleTransferEvent(event) }
        }
        viewModelScope.launch {
            discoveryService.discoveredRooms.collectLatest { }
        }
    }

    fun updateSelfName(name: String) {
        prefs.userName = name
        selfPeer = selfPeer.copy(name = name)
        val idx = _peerList.indexOfFirst { it.id == selfPeer.id }
        if (idx >= 0) { _peerList[idx] = selfPeer; peers.postValue(_peerList.toList()) }
    }

    fun updateProfilePicture(path: String) {
        prefs.profilePicturePath = path
        selfPeer = selfPeer.copy(profilePicturePath = path.ifEmpty { null })
        val idx = _peerList.indexOfFirst { it.id == selfPeer.id }
        if (idx >= 0) { _peerList[idx] = selfPeer; peers.postValue(_peerList.toList()) }
        // Broadcast new avatar to all peers in room
        broadcastAvatarIfConnected()
    }

    fun getSelfPeer() = selfPeer

    // ── encode self avatar as tiny base64 for network ────────────────────────
    private fun encodeSelfAvatar(): String? {
        val path = selfPeer.profilePicturePath ?: return null
        return try {
            val file = File(path)
            if (!file.exists()) return null
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            // Shrink to 64px max
            val max = 64
            val scaled = if (bmp.width > max || bmp.height > max) {
                val s = max.toFloat() / maxOf(bmp.width, bmp.height)
                Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true)
            } else bmp
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 60, baos)
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) { null }
    }

    // ── decode remote peer avatar and save to cache file ────────────────────
    private fun decodeAndCachePeerAvatar(peerId: String, base64: String): String? {
        return try {
            val bytes = Base64.decode(base64, Base64.NO_WRAP)
            val dir = File(getApplication<Application>().filesDir, "peer_avatars")
            dir.mkdirs()
            val file = File(dir, "${peerId}.jpg")
            file.writeBytes(bytes)
            remoteAvatarCache[peerId] = file.absolutePath
            file.absolutePath
        } catch (e: Exception) { null }
    }

    private fun broadcastAvatarIfConnected() {
        val avatarBase64 = encodeSelfAvatar() ?: return
        val msg = NetworkMessage(
            type = MessageType.PEER_AVATAR,
            senderId = selfPeer.id,
            senderName = selfPeer.name,
            payload = avatarBase64
        )
        viewModelScope.launch {
            when (connectionStatus.value) {
                ConnectionStatus.CONNECTED_HOST -> server?.broadcast(msg)
                ConnectionStatus.CONNECTED_CLIENT -> client?.sendMessage(msg)
                else -> {}
            }
        }
    }

    private fun buildJoinPayload(isHost: Boolean): String {
        val avatarBase64 = encodeSelfAvatar()
        val info = PeerInfo(
            id = selfPeer.id,
            name = selfPeer.name,
            ip = selfPeer.ip,
            isHost = isHost,
            avatarBase64 = avatarBase64
        )
        return gson.toJson(info)
    }

    // ── HOST ──────────────────────────────────────────────────────────────────
    fun createRoom(roomName: String): Room {
        val port = NetworkUtils.generateRoomPort()
        val ip = NetworkUtils.getLocalIpAddress(getApplication())
        val room = Room(id = UUID.randomUUID().toString(), name = roomName, hostIp = ip, port = port)

        selfPeer = selfPeer.copy(ip = ip, isHost = true)
        _peerList.clear(); _peerList.add(selfPeer)
        peers.postValue(_peerList.toList())
        _transfers.clear(); transfers.postValue(emptyList())
        isHostRole.postValue(true)

        server = RoomServer(port, selfPeer)
        server!!.start()

        viewModelScope.launch {
            delay(500)
            currentRoom.postValue(room)
            connectionStatus.postValue(ConnectionStatus.CONNECTED_HOST)
            prefs.lastRoomName = roomName
            discoveryService.registerRoom(room, selfPeer.name)
        }

        serverEventJob = viewModelScope.launch {
            server!!.events.collect { event -> handleServerEvent(event) }
        }
        return room
    }

    // ── CLIENT ────────────────────────────────────────────────────────────────
    fun joinRoom(room: Room) {
        connectionStatus.postValue(ConnectionStatus.CONNECTING)
        currentRoom.postValue(room)
        isHostRole.postValue(false)
        _transfers.clear(); transfers.postValue(emptyList())

        val ip = NetworkUtils.getLocalIpAddress(getApplication())
        selfPeer = selfPeer.copy(ip = ip, isHost = false)

        client = RoomClient(room.hostIp, room.port, selfPeer, ::buildJoinPayload)
        client!!.connect()

        clientEventJob = viewModelScope.launch {
            client!!.events.collect { event -> handleClientEvent(event) }
        }
    }

    private suspend fun handleServerEvent(event: RoomServer.ServerEvent) {
        withContext(Dispatchers.Main) {
            when (event) {
                is RoomServer.ServerEvent.PeerJoined -> {
                    // Decode avatar if present
                    var peer = event.peer
                    val cachedPath = event.avatarBase64?.let { decodeAndCachePeerAvatar(peer.id, it) }
                    if (cachedPath != null) peer = peer.copy(profilePicturePath = cachedPath)

                    if (_peerList.none { it.id == peer.id }) {
                        _peerList.add(peer)
                        peers.value = _peerList.toList()
                    }
                    snackbarMessage.value = "${peer.name} joined"

                    // Send host info back with avatar
                    server?.sendTo(peer.id, NetworkMessage(
                        type = MessageType.JOIN_ROOM,
                        senderId = selfPeer.id,
                        senderName = selfPeer.name,
                        payload = buildJoinPayload(true)
                    ))
                }
                is RoomServer.ServerEvent.PeerLeft -> {
                    val p = _peerList.find { it.id == event.peerId }
                    _peerList.removeAll { it.id == event.peerId }
                    peers.value = _peerList.toList()
                    p?.let { snackbarMessage.value = "${it.name} left" }
                }
                is RoomServer.ServerEvent.MessageReceived -> processIncomingMessage(event.message)
                is RoomServer.ServerEvent.Error -> snackbarMessage.value = "Server: ${event.message}"
            }
        }
    }

    private suspend fun handleClientEvent(event: RoomClient.ClientEvent) {
        withContext(Dispatchers.Main) {
            when (event) {
                is RoomClient.ClientEvent.Connected -> {
                    connectionStatus.value = ConnectionStatus.CONNECTED_CLIENT
                    _peerList.clear(); _peerList.add(selfPeer)
                    peers.value = _peerList.toList()
                    snackbarMessage.value = "Connected!"
                }
                is RoomClient.ClientEvent.Disconnected ->
                    connectionStatus.value = ConnectionStatus.DISCONNECTED
                is RoomClient.ClientEvent.Reconnecting -> {
                    connectionStatus.value = ConnectionStatus.RECONNECTING
                    snackbarMessage.value = "Reconnecting… (${event.attempt}/${event.maxAttempts})"
                }
                is RoomClient.ClientEvent.ReconnectFailed -> {
                    connectionStatus.value = ConnectionStatus.DISCONNECTED
                    snackbarMessage.value = "Could not reconnect. Please rejoin."
                    hostDisconnectedEvent.value = true
                    // ── FIX 3: remove this room from discovered list immediately ──
                    currentRoom.value?.let { room ->
                        discoveryService.removeRoom(room.id.take(8))
                    }
                }
                is RoomClient.ClientEvent.KickedByHost -> {
                    connectionStatus.value = ConnectionStatus.DISCONNECTED
                    kickedEvent.value = true
                    _peerList.clear(); peers.value = emptyList()
                    // Also remove from discovered list
                    currentRoom.value?.let { discoveryService.removeRoom(it.id.take(8)) }
                }
                is RoomClient.ClientEvent.MessageReceived -> processIncomingMessage(event.message)
                is RoomClient.ClientEvent.Error -> snackbarMessage.value = "Network: ${event.message}"
            }
        }
    }

    private fun processIncomingMessage(msg: NetworkMessage) {
        when (msg.type) {
            MessageType.PEER_LIST -> { }
            MessageType.JOIN_ROOM -> {
                if (msg.senderId == selfPeer.id) return
                try {
                    val info = gson.fromJson(msg.payload, PeerInfo::class.java)
                    val avatarPath = info.avatarBase64?.let { decodeAndCachePeerAvatar(info.id, it) }
                    val peer = Peer(
                        id = info.id, name = info.name, ip = info.ip,
                        port = 0, isConnected = true, isHost = info.isHost,
                        profilePicturePath = avatarPath
                    )
                    val idx = _peerList.indexOfFirst { it.id == peer.id }
                    if (idx >= 0) _peerList[idx] = peer else _peerList.add(peer)
                    peers.postValue(_peerList.toList())
                    if (!info.isHost) snackbarMessage.postValue("${info.name} joined")
                } catch (e: Exception) {
                    // Fallback: legacy plain payload
                    val isHostPeer = connectionStatus.value == ConnectionStatus.CONNECTED_CLIENT && msg.payload == "host"
                    val peer = Peer(id = msg.senderId, name = msg.senderName, ip = "", port = 0, isConnected = true, isHost = isHostPeer)
                    if (_peerList.none { it.id == peer.id }) { _peerList.add(peer); peers.postValue(_peerList.toList()) }
                }
            }
            MessageType.PEER_AVATAR -> {
                // Another peer updated their avatar
                val path = decodeAndCachePeerAvatar(msg.senderId, msg.payload) ?: return
                val idx = _peerList.indexOfFirst { it.id == msg.senderId }
                if (idx >= 0) {
                    _peerList[idx] = _peerList[idx].copy(profilePicturePath = path)
                    peers.postValue(_peerList.toList())
                }
            }
            MessageType.LEAVE_ROOM -> {
                _peerList.removeAll { it.id == msg.senderId }
                peers.postValue(_peerList.toList())
                snackbarMessage.postValue("${msg.senderName} left")
            }
            MessageType.HOST_DISCONNECT -> {
                snackbarMessage.postValue("Host disconnected. Reconnecting…")
                connectionStatus.postValue(ConnectionStatus.RECONNECTING)
            }
            MessageType.FILE_OFFER -> {
                try {
                    val parts = msg.payload.split("|||")
                    if (parts.size >= 4) {
                        val fileItem = gson.fromJson(parts[0].trim(), FileItem::class.java)
                        incomingFileOffer.postValue(IncomingFileOffer(
                            peerId = msg.senderId, fileItem = fileItem,
                            transferId = parts[1].trim(),
                            senderIp = parts[2].trim(),
                            port = parts[3].trim().toIntOrNull() ?: return
                        ))
                    }
                } catch (e: Exception) { snackbarMessage.postValue("Failed to parse file offer") }
            }
            MessageType.FILE_ACCEPT -> {
                val transferId = msg.payload.trim()
                if (_transfers.any { it.transferId == transferId && it.isSending })
                    snackbarMessage.postValue("${msg.senderName} accepted the file")
            }
            MessageType.VIBRATE -> {
                snackbarMessage.postValue("📳 ${msg.senderName} sent a vibration!")
                vibrateSignal.postValue(msg.senderId)
                triggerVibration()
            }
            MessageType.KICK_PEER -> {
                kickedEvent.postValue(true)
                connectionStatus.postValue(ConnectionStatus.DISCONNECTED)
                currentRoom.value?.let { discoveryService.removeRoom(it.id.take(8)) }
            }
            else -> { }
        }
    }

    fun sendVibration(toPeerId: String) {
        val now = System.currentTimeMillis()
        if ((now - (lastVibrateTimestamps[toPeerId] ?: 0L)) < VIBRATE_COOLDOWN_MS) {
            snackbarMessage.postValue("Please wait before vibrating again"); return
        }
        lastVibrateTimestamps[toPeerId] = now
        broadcastOrSend(toPeerId, NetworkMessage(MessageType.VIBRATE, selfPeer.id, selfPeer.name, toPeerId))
        triggerVibration()
    }

    private fun triggerVibration() {
        try {
            val app: Application = getApplication()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager)
                    .defaultVibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0,100,50,100,50,200), -1))
            } else {
                @Suppress("DEPRECATION")
                val v = app.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    v.vibrate(VibrationEffect.createWaveform(longArrayOf(0,100,50,100,50,200), -1))
                else @Suppress("DEPRECATION") v.vibrate(longArrayOf(0,100,50,100,50,200), -1)
            }
        } catch (e: Exception) { }
    }

    fun kickPeer(peerId: String) {
        if (connectionStatus.value != ConnectionStatus.CONNECTED_HOST) return
        server?.kickPeer(peerId)
    }

    fun offerFile(fileItem: FileItem, toPeerId: String, transferId: String) {
        val peer = _peerList.find { it.id == toPeerId } ?: run {
            snackbarMessage.postValue("Peer not found"); return
        }
        viewModelScope.launch {
            if (connectionStatus.value == ConnectionStatus.CONNECTED_CLIENT) {
                val connected = withContext(Dispatchers.IO) { client?.ensureConnected() ?: false }
                if (!connected) {
                    withContext(Dispatchers.Main) {
                        snackbarMessage.value = "Not connected. Please reconnect."
                        connectionStatus.value = ConnectionStatus.DISCONNECTED
                    }; return@launch
                }
            }
            withContext(Dispatchers.Main) {
                addTransfer(TransferInfo(fileItem, toPeerId, peer.name, true, transferId, 0, TransferStatus.PENDING))
            }
            val port = withContext(Dispatchers.IO) { fileTransferManager.sendFile(fileItem, transferId) }
            if (port == -1) { updateTransferStatus(transferId, TransferStatus.FAILED, "Could not open socket"); return@launch }
            withContext(Dispatchers.Main) { updateTransferStatus(transferId, TransferStatus.IN_PROGRESS) }

            selfPeer = selfPeer.copy(ip = NetworkUtils.getLocalIpAddress(getApplication()))
            if (selfPeer.ip == "0.0.0.0" || selfPeer.ip.isEmpty()) {
                snackbarMessage.postValue("No WiFi IP"); updateTransferStatus(transferId, TransferStatus.FAILED, "No WiFi"); return@launch
            }
            val payload = "${gson.toJson(fileItem)}|||$transferId|||${selfPeer.ip}|||$port"
            withContext(Dispatchers.Main) {
                broadcastOrSend(toPeerId, NetworkMessage(MessageType.FILE_OFFER, selfPeer.id, selfPeer.name, payload))
            }
        }
    }

    fun cancelTransfer(transferId: String) {
        fileTransferManager.cancelTransfer(transferId)
        val idx = _transfers.indexOfFirst { it.transferId == transferId }
        if (idx >= 0) { _transfers[idx] = _transfers[idx].copy(status = TransferStatus.CANCELLED); transfers.postValue(_transfers.toList()) }
    }

    fun acceptFileOffer(offer: IncomingFileOffer) {
        addTransfer(TransferInfo(offer.fileItem, offer.peerId,
            _peerList.find { it.id == offer.peerId }?.name ?: "Unknown",
            false, offer.transferId, 0, TransferStatus.PENDING))
        fileTransferManager.receiveFile(offer.senderIp, offer.port, offer.transferId)
        incomingFileOffer.postValue(null)
        broadcastOrSend(offer.peerId, NetworkMessage(MessageType.FILE_ACCEPT, selfPeer.id, selfPeer.name, offer.transferId))
    }

    fun rejectFileOffer() { incomingFileOffer.postValue(null) }

    private fun broadcastOrSend(peerId: String, msg: NetworkMessage) {
        when (connectionStatus.value) {
            ConnectionStatus.CONNECTED_HOST -> server?.sendTo(peerId, msg) ?: server?.broadcast(msg)
            else -> client?.sendMessage(msg)
        }
    }

    private suspend fun handleTransferEvent(event: FileTransferManager.TransferEvent) {
        withContext(Dispatchers.Main) {
            when (event) {
                is FileTransferManager.TransferEvent.SendProgress -> updateTransferProgress(event.transferId, event.progress, TransferStatus.IN_PROGRESS)
                is FileTransferManager.TransferEvent.ReceiveProgress -> updateTransferProgress(event.transferId, event.progress, TransferStatus.IN_PROGRESS)
                is FileTransferManager.TransferEvent.SendComplete -> { updateTransferProgress(event.transferId, 100, TransferStatus.COMPLETED); snackbarMessage.value = "File sent!" }
                is FileTransferManager.TransferEvent.ReceiveComplete -> {
                    val idx = _transfers.indexOfFirst { it.transferId == event.transferId }
                    if (idx >= 0) {
                        _transfers[idx] = _transfers[idx].copy(fileItem = _transfers[idx].fileItem.copy(path = event.savedPath), status = TransferStatus.COMPLETED, progress = 100)
                        transfers.postValue(_transfers.toList())
                    }
                    snackbarMessage.value = "File received!"
                }
                is FileTransferManager.TransferEvent.Error -> { updateTransferStatus(event.transferId, TransferStatus.FAILED, event.message); snackbarMessage.value = "Error: ${event.message}" }
                is FileTransferManager.TransferEvent.ReceiveStarted -> { updateTransferStatus(event.transferId, TransferStatus.IN_PROGRESS); snackbarMessage.value = "Receiving: ${event.fileName}" }
                is FileTransferManager.TransferEvent.Cancelled -> updateTransferStatus(event.transferId, TransferStatus.CANCELLED)
            }
        }
    }

    private fun addTransfer(t: TransferInfo) {
        if (_transfers.none { it.transferId == t.transferId }) {
            _transfers.add(0, t)
            if (_transfers.size > 50) _transfers.removeAt(_transfers.size - 1)
            transfers.postValue(_transfers.toList())
        }
    }

    private fun updateTransferProgress(id: String, progress: Int, status: TransferStatus) {
        val idx = _transfers.indexOfFirst { it.transferId == id }
        if (idx >= 0) { _transfers[idx] = _transfers[idx].copy(progress = progress.coerceIn(0,100), status = status); transfers.postValue(_transfers.toList()) }
    }

    private fun updateTransferStatus(id: String, status: TransferStatus, error: String? = null) {
        val idx = _transfers.indexOfFirst { it.transferId == id }
        if (idx >= 0) {
            _transfers[idx] = _transfers[idx].copy(status = status, errorMessage = error,
                progress = if (status == TransferStatus.COMPLETED) 100 else _transfers[idx].progress)
            transfers.postValue(_transfers.toList())
        }
    }

    fun leaveRoom() {
        discoveryService.unregister()
        discoveryService.stopDiscovery()
        client?.disconnect()
        server?.stop()
        client = null; server = null
        _peerList.clear(); peers.postValue(emptyList())
        currentRoom.postValue(null)
        connectionStatus.postValue(ConnectionStatus.DISCONNECTED)
        isHostRole.postValue(false)
        kickedEvent.postValue(false)
        hostDisconnectedEvent.postValue(false)
        serverEventJob?.cancel(); clientEventJob?.cancel()
        serverEventJob = null; clientEventJob = null
        fileTransferManager.cancel()
    }

    override fun onCleared() { super.onCleared() }
}
