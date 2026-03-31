package com.sharewave.app.network

import kotlinx.coroutines.delay 
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.sharewave.app.models.*
import com.sharewave.app.utils.NetworkUtils
import com.sharewave.app.utils.PrefsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class RoomViewModel(application: Application) : AndroidViewModel(application) {

    private val gson = Gson()
    private val prefs = PrefsManager(application)

    val peers = MutableLiveData<List<Peer>>(emptyList())
    val connectionStatus = MutableLiveData(ConnectionStatus.DISCONNECTED)
    val transfers = MutableLiveData<List<TransferInfo>>(emptyList())
    val snackbarMessage = MutableLiveData<String>()
    val incomingFileOffer = MutableLiveData<IncomingFileOffer?>()  // Complete file offer with transfer details
    val currentRoom = MutableLiveData<Room?>()

    private var server: RoomServer? = null
    private var client: RoomClient? = null
    val fileTransferManager = FileTransferManager(application)

    private val _peerList = mutableListOf<Peer>()
    private val _transfers = mutableListOf<TransferInfo>()
    private var isTransferring = false

    private var selfPeer: Peer = Peer(
        id = prefs.userId,
        name = prefs.userName.ifEmpty { "Device-${prefs.userId.take(4)}" },
        ip = NetworkUtils.getLocalIpAddress(application),
        port = 0,
        isConnected = true
    )

    enum class ConnectionStatus {
        DISCONNECTED, CONNECTING, CONNECTED_HOST, CONNECTED_CLIENT
    }

    init {
        viewModelScope.launch {
            fileTransferManager.transferEvents.collect { event ->
                handleTransferEvent(event)
            }
        }
    }

    fun updateSelfName(name: String) {
        prefs.userName = name
        selfPeer = selfPeer.copy(name = name)
    }

    fun getSelfPeer() = selfPeer

    // ======= HOST =======
    fun createRoom(roomName: String): Room {
        val port = NetworkUtils.generateRoomPort()
        val ip = NetworkUtils.getLocalIpAddress(getApplication())
        val room = Room(
            id = UUID.randomUUID().toString(),
            name = roomName,
            hostIp = ip,
            port = port
        )
        selfPeer = selfPeer.copy(ip = ip, isHost = true)
        _peerList.clear()
        _peerList.add(selfPeer)
        peers.postValue(_peerList.toList())
        _transfers.clear()
        transfers.postValue(emptyList())

        server = RoomServer(port, selfPeer)
        server!!.start()
        // Wait a moment for server to initialize before marking as connected
        viewModelScope.launch {
            delay(500)
            currentRoom.postValue(room)
            connectionStatus.postValue(ConnectionStatus.CONNECTED_HOST)
            prefs.lastRoomName = roomName
        }

        viewModelScope.launch {
            server!!.events.collect { event ->
                handleServerEvent(event)
            }
        }


        return room
    }

    // ======= CLIENT =======
    fun joinRoom(room: Room) {
        connectionStatus.postValue(ConnectionStatus.CONNECTING)
        currentRoom.postValue(room)

        if (currentRoom.value?.id != room.id) {
            _transfers.clear()
            transfers.postValue(emptyList())
        }

        val ip = NetworkUtils.getLocalIpAddress(getApplication())
        selfPeer = selfPeer.copy(ip = ip, isHost = false)

        client = RoomClient(room.hostIp, room.port, selfPeer)
        client!!.connect()

        viewModelScope.launch {
            client!!.events.collect { event ->
                handleClientEvent(event)
            }
        }

    }

    private suspend fun handleServerEvent(event: RoomServer.ServerEvent) {
        withContext(Dispatchers.Main) {
            when (event) {
                is RoomServer.ServerEvent.PeerJoined -> {
                    if (_peerList.none { it.id == event.peer.id }) {
                        _peerList.add(event.peer)
                        peers.value = _peerList.toList()
                    }
                    snackbarMessage.value = "${event.peer.name} joined the room"
                    // Send host info back to the new client so they can see host in peer list
                    server?.sendTo(event.peer.id, NetworkMessage(
                        type = MessageType.JOIN_ROOM,
                        senderId = selfPeer.id,
                        senderName = selfPeer.name,
                        payload = "host"
                    ))
                }
                is RoomServer.ServerEvent.PeerLeft -> {
                    val peer = _peerList.find { it.id == event.peerId }
                    _peerList.removeAll { it.id == event.peerId }
                    peers.value = _peerList.toList()
                    peer?.let { snackbarMessage.value = "${it.name} left the room" }
                }
                is RoomServer.ServerEvent.MessageReceived -> {
                    processIncomingMessage(event.message)
                }
                is RoomServer.ServerEvent.Error -> {
                    snackbarMessage.value = "Server error: ${event.message}"
                }
            }
        }
    }

    private suspend fun handleClientEvent(event: RoomClient.ClientEvent) {
        withContext(Dispatchers.Main) {
            when (event) {
                is RoomClient.ClientEvent.Connected -> {
                    connectionStatus.value = ConnectionStatus.CONNECTED_CLIENT
                    _peerList.clear()
                    _peerList.add(selfPeer)
                    peers.value = _peerList.toList()
                    snackbarMessage.value = "Connected to room!"
                }
                is RoomClient.ClientEvent.Disconnected -> {
                    // Check for actual active transfers
//                    val hasActiveTransfer = _transfers.any {
//                        it.status == TransferStatus.IN_PROGRESS || it.status == TransferStatus.PENDING
//                    }
//                    if (!hasActiveTransfer) {
//                        connectionStatus.value = ConnectionStatus.DISCONNECTED
//                        snackbarMessage.value = "Disconnected from room"
//                    }
                }
                is RoomClient.ClientEvent.MessageReceived -> {
                    processIncomingMessage(event.message)
                }
                is RoomClient.ClientEvent.Error -> {
                    // CRITICAL FIX: Do NOT disconnect during file transfer
                    // Check both PENDING and IN_PROGRESS transfers
//                    val hasActiveTransfer = _transfers.any {
//                        it.status == TransferStatus.IN_PROGRESS || it.status == TransferStatus.PENDING
//                    }
//                    if (!hasActiveTransfer) {
//                        connectionStatus.value = ConnectionStatus.DISCONNECTED
//                        snackbarMessage.value = "Connection error: ${event.message}"
//                    } else {
//                        snackbarMessage.value = "Connection error (retrying): ${event.message}"
//                    }
                    snackbarMessage.value = "Network hiccup: ${event.message}"
                }
            }
        }
    }

    private fun processIncomingMessage(msg: NetworkMessage) {
        when (msg.type) {
            MessageType.PEER_LIST -> {
                // Update peer list from host
                try {
                    val ids = gson.fromJson(msg.payload, Array<String>::class.java).toList()
                    // Just note we got a peer list; individual peers were added via JOIN events on host side
                } catch (e: Exception) { /* ignore */ }
            }
            MessageType.JOIN_ROOM -> {
                // Skip if it's our own message
                if (msg.senderId == selfPeer.id) return

                // Remove any placeholder host entry first
                _peerList.removeAll { it.id.startsWith("host_") }

                // First JOIN_ROOM received on client side = host introducing itself
                val isHostPeer = connectionStatus.value == ConnectionStatus.CONNECTED_CLIENT
                        && msg.payload == "host"

                val peer = Peer(
                    id = msg.senderId,
                    name = msg.senderName,
                    ip = if (msg.payload != "host") msg.payload else "",
                    port = 0,
                    isConnected = true,
                    isHost = isHostPeer
                )

                if (_peerList.none { it.id == peer.id }) {
                    _peerList.add(peer)
                    peers.postValue(_peerList.toList())
                }

                // Only show snackbar for other clients joining, not host intro
                if (!isHostPeer) {
                    snackbarMessage.postValue("${msg.senderName} joined")
                }
            }
            MessageType.LEAVE_ROOM -> {
                _peerList.removeAll { it.id == msg.senderId }
                peers.postValue(_peerList.toList())
                snackbarMessage.postValue("${msg.senderName} left")
            }
            MessageType.FILE_OFFER -> {
                // Separate delimiters for robustness: JSON|||ID|||IP|||PORT
                try {
                    val delimiter = "|||"
                    val parts = msg.payload.split(delimiter)
                    if (parts.size >= 4) {
                        val fileJson = parts[0].trim()
                        val transferId = parts[1].trim()
                        val senderIp = parts[2].trim()
                        val portStr = parts[3].trim()

                        val fileItem = gson.fromJson(fileJson, FileItem::class.java)
                        val port = portStr.toIntOrNull() ?: throw NumberFormatException("Invalid port: $portStr")

                        incomingFileOffer.postValue(IncomingFileOffer(
                            peerId = msg.senderId,
                            fileItem = fileItem,
                            transferId = transferId,
                            senderIp = senderIp,
                            port = port
                        ))
                    } else {
                        snackbarMessage.postValue("File offer missing required data")
                    }
                } catch (e: Exception) {
                    snackbarMessage.postValue("Failed to parse file offer: ${e.message}")
                }
            }
            MessageType.FILE_ACCEPT -> {
                // Receiver accepted the file offer
                try {
                    val transferId = msg.payload.trim()
                    // Find the sender's transfer and mark it as acknowledged
                    _transfers.find { it.transferId == transferId && it.isSending }?.let {
                        // Transfer was accepted by receiver, now waiting for connection
                        snackbarMessage.postValue("${msg.senderName} accepted the file")
                    }
                } catch (e: Exception) { /* ignore */ }
            }
            else -> { /* handle others */ }
        }
    }

    // ======= FILE SENDING =======
    fun offerFile(fileItem: FileItem, toPeerId: String, transferId: String) {
        // Verify peer exists
        val peer = _peerList.find { it.id == toPeerId } ?: run {
            snackbarMessage.postValue("Peer not found")
            return
        }

        val transfer = TransferInfo(
            fileItem = fileItem,
            peerId = toPeerId,
            peerName = peer.name,
            isSending = true,
            transferId = transferId,
            status = TransferStatus.PENDING
        )
        addTransfer(transfer)
// Mark as in progress immediately so UI shows activity
        viewModelScope.launch(Dispatchers.Main) {
            updateTransferStatus(transferId, TransferStatus.IN_PROGRESS)
        }
        val port = fileTransferManager.sendFile(fileItem, transferId)
        if (port == -1) {
            updateTransferStatus(transferId, TransferStatus.FAILED, "Could not open transfer socket")
            return
        }

        // Refresh IP before sending offer (in case network changed)
        selfPeer = selfPeer.copy(ip = NetworkUtils.getLocalIpAddress(getApplication()))
        val selfIp = selfPeer.ip

        if (selfIp == "0.0.0.0" || selfIp.isEmpty()) {
            snackbarMessage.postValue("Cannot send: WiFi IP not available. Connect to WiFi first.")
            updateTransferStatus(transferId, TransferStatus.FAILED, "No WiFi IP")
            return
        }
        val fileJson = gson.toJson(fileItem)
        val payload = "$fileJson|||$transferId|||$selfIp|||$port"

        val msg = NetworkMessage(
            type = MessageType.FILE_OFFER,
            senderId = selfPeer.id,
            senderName = selfPeer.name,
            payload = payload
        )

        broadcastOrSend(toPeerId, msg)
    }

    fun acceptFileOffer(offer: IncomingFileOffer) {
        val transfer = TransferInfo(
            fileItem = offer.fileItem,
            peerId = offer.peerId,
            peerName = _peerList.find { it.id == offer.peerId }?.name ?: "Unknown",
            isSending = false,
            transferId = offer.transferId,
            status = TransferStatus.PENDING
        )
        addTransfer(transfer)
        
        // Actually start the file transfer (connects to sender's ServerSocket)
        fileTransferManager.receiveFile(offer.senderIp, offer.port, offer.transferId)
        
        // Clear the offer from UI
        incomingFileOffer.postValue(null)

        // Send FILE_ACCEPT message back (simple acknowledgment)
        val msg = NetworkMessage(
            type = MessageType.FILE_ACCEPT,
            senderId = selfPeer.id,
            senderName = selfPeer.name,
            payload = offer.transferId  // Just send back the transfer ID
        )
        broadcastOrSend(offer.peerId, msg)
    }

    fun rejectFileOffer() {
        incomingFileOffer.postValue(null)
    }

    private fun broadcastOrSend(peerId: String, msg: NetworkMessage) {
        if (connectionStatus.value == ConnectionStatus.CONNECTED_HOST) {
            server?.sendTo(peerId, msg) ?: server?.broadcast(msg)
        } else {
            client?.sendMessage(msg)
        }
    }
    private suspend fun handleTransferEvent(event: FileTransferManager.TransferEvent) {
        withContext(Dispatchers.Main) {
            when (event) {
                is FileTransferManager.TransferEvent.SendProgress -> {
                    val idx = _transfers.indexOfFirst { it.transferId == event.transferId }
                    if (idx >= 0) {
                        _transfers[idx] = _transfers[idx].copy(
                            status = TransferStatus.IN_PROGRESS,
                            progress = event.progress
                        )
                        transfers.postValue(_transfers.toList())
                    }
                }
                is FileTransferManager.TransferEvent.ReceiveProgress -> {
                    val idx = _transfers.indexOfFirst { it.transferId == event.transferId }
                    if (idx >= 0) {
                        _transfers[idx] = _transfers[idx].copy(
                            status = TransferStatus.IN_PROGRESS,
                            progress = event.progress
                        )
                        transfers.postValue(_transfers.toList())
                    }
                }
                is FileTransferManager.TransferEvent.SendComplete -> {
                    val idx = _transfers.indexOfFirst { it.transferId == event.transferId }
                    if (idx >= 0) {
                        _transfers[idx] = _transfers[idx].copy(
                            status = TransferStatus.COMPLETED,
                            progress = 100
                        )
                        transfers.postValue(_transfers.toList())
                    }
                    snackbarMessage.value = "File sent successfully!"
                }
                is FileTransferManager.TransferEvent.ReceiveComplete -> {
                    // Update the fileItem path to the saved local path
                    _transfers.find { it.transferId == event.transferId }?.let { transfer ->
                        val updatedFileItem = transfer.fileItem.copy(path = event.savedPath)
                        val index = _transfers.indexOf(transfer)
                        _transfers[index] = transfer.copy(
                            fileItem = updatedFileItem,
                            status = TransferStatus.COMPLETED,
                            progress = 100
                        )
                        transfers.postValue(_transfers.toList())
                    }
                    snackbarMessage.value = "File received!"
                    cleanupIfNeeded()
                }
                is FileTransferManager.TransferEvent.Error -> {
                    updateTransferStatus(event.transferId, TransferStatus.FAILED, event.message)
                    snackbarMessage.value = "Transfer error: ${event.message}"
                    cleanupIfNeeded()
                }
                is FileTransferManager.TransferEvent.ReceiveStarted -> {
                    updateTransferStatus(event.transferId, TransferStatus.IN_PROGRESS)
                    snackbarMessage.value = "Receiving: ${event.fileName}"
                }
            }
        }
    }

    private fun addTransfer(transfer: TransferInfo) {
        _transfers.add(transfer)
        transfers.postValue(_transfers.toList())
    }

    private fun updateTransferProgress(id: String, progress: Int) {
        val idx = _transfers.indexOfFirst { it.transferId == id }
        if (idx >= 0) {
            _transfers[idx] = _transfers[idx].copy(
                progress = minOf(progress, 100),
                status = TransferStatus.IN_PROGRESS
            )
            transfers.postValue(_transfers.toList())
        }
    }

    private fun updateTransferStatus(id: String, status: TransferStatus, error: String? = null) {
        val idx = _transfers.indexOfFirst { it.transferId == id }
        if (idx >= 0) {
            _transfers[idx] = _transfers[idx].copy(
                status = status,
                errorMessage = error,
                progress = if (status == TransferStatus.COMPLETED) 100 else _transfers[idx].progress
            )
            transfers.postValue(_transfers.toList())
        }
    }
    
    private fun cleanupIfNeeded() {
        if (_transfers.size > 20) {
            val toKeep = _transfers.sortedByDescending { it.fileItem.id }.take(20)
            _transfers.clear()
            _transfers.addAll(toKeep)
        }
    }

    fun leaveRoom() {
        client?.disconnect()
        server?.stop()
        client = null
        server = null
        _peerList.clear()
        peers.postValue(emptyList())
        currentRoom.postValue(null)
        connectionStatus.postValue(ConnectionStatus.DISCONNECTED)
        fileTransferManager.cancel()
    }

    override fun onCleared() {
        super.onCleared()
//        leaveRoom()
    }
}
