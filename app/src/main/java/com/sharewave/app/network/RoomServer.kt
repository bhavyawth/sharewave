package com.sharewave.app.network

import com.google.gson.Gson
import com.sharewave.app.models.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.*
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

class RoomServer(private val port: Int, private val hostPeer: Peer) {

    private val gson = Gson()
    private var serverSocket: ServerSocket? = null
    private val clients = ConcurrentHashMap<String, ClientHandler>()
    private val peerNames = ConcurrentHashMap<String, String>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _events = MutableSharedFlow<ServerEvent>(replay = 0, extraBufferCapacity = 64)
    val events: SharedFlow<ServerEvent> = _events

    sealed class ServerEvent {
        data class PeerJoined(val peer: Peer, val avatarBase64: String? = null) : ServerEvent()
        data class PeerLeft(val peerId: String) : ServerEvent()
        data class MessageReceived(val message: NetworkMessage, val fromPeerId: String) : ServerEvent()
        data class Error(val message: String) : ServerEvent()
    }

    fun start() {
        scope.launch {
            try {
                serverSocket = ServerSocket(port)
                while (isActive) {
                    val socket = serverSocket?.accept() ?: break
                    launch { handleNewClient(socket) }
                }
            } catch (e: Exception) {
                if (isActive) _events.emit(ServerEvent.Error(e.message ?: "Server error"))
            }
        }
    }

    private suspend fun handleNewClient(socket: Socket) {
        val handler = ClientHandler(socket)
        try {
            val joinMsg = handler.readMessage() ?: return
            if (joinMsg.type != MessageType.JOIN_ROOM) return

            // Parse PeerInfo from payload (may include avatar)
            val gson2 = Gson()
            var peerName = joinMsg.senderName
            var peerIp = socket.inetAddress.hostAddress ?: ""
            var avatarBase64: String? = null

            try {
                val info = gson2.fromJson(joinMsg.payload, PeerInfo::class.java)
                peerName = info.name
                if (info.ip.isNotEmpty()) peerIp = info.ip
                avatarBase64 = info.avatarBase64
            } catch (e: Exception) { /* legacy join, no payload */ }

            val peer = Peer(
                id = joinMsg.senderId, name = peerName, ip = peerIp,
                port = socket.port, isConnected = true
            )

            clients[peer.id] = handler
            peerNames[peer.id] = peer.name
            _events.emit(ServerEvent.PeerJoined(peer, avatarBase64))

            broadcastPeerList()

            while (socket.isConnected && !socket.isClosed) {
                val msg = handler.readMessage() ?: break
                when (msg.type) {
                    MessageType.LEAVE_ROOM -> break
                    MessageType.PING -> handler.sendMessage(NetworkMessage(MessageType.PONG, hostPeer.id, hostPeer.name))
                    else -> {
                        _events.emit(ServerEvent.MessageReceived(msg, peer.id))
                        relayMessage(msg, peer.id)
                    }
                }
            }
        } catch (e: Exception) { /* client dropped */ }
        finally {
            val peerId = clients.entries.find { it.value == handler }?.key
            peerId?.let {
                clients.remove(it); peerNames.remove(it)
                _events.emit(ServerEvent.PeerLeft(it))
                broadcastPeerList()
            }
            handler.close()
        }
    }

    fun kickPeer(peerId: String) {
        scope.launch {
            val handler = clients[peerId] ?: return@launch
            try {
                handler.sendMessage(NetworkMessage(MessageType.KICK_PEER, hostPeer.id, hostPeer.name, "You were removed by the host"))
                delay(200)
            } catch (e: Exception) { }
            clients.remove(peerId); peerNames.remove(peerId)
            handler.close()
            _events.emit(ServerEvent.PeerLeft(peerId))
            broadcastPeerList()
        }
    }

    private fun relayMessage(message: NetworkMessage, fromPeerId: String) {
        scope.launch {
            clients.forEach { (id, handler) ->
                if (id != fromPeerId) try { handler.sendMessage(message) } catch (e: Exception) { }
            }
        }
    }

    private fun broadcastPeerList() {
        scope.launch {
            val msg = NetworkMessage(MessageType.PEER_LIST, hostPeer.id, hostPeer.name, Gson().toJson(clients.keys.toList()))
            clients.values.forEach { try { it.sendMessage(msg) } catch (e: Exception) { } }
        }
    }

    fun broadcast(message: NetworkMessage) {
        scope.launch { clients.values.forEach { try { it.sendMessage(message) } catch (e: Exception) { } } }
    }

    fun sendTo(peerId: String, message: NetworkMessage) {
        scope.launch { clients[peerId]?.sendMessage(message) }
    }

    fun getConnectedCount() = clients.size

    fun stop() {
        try {
            val msg = NetworkMessage(MessageType.HOST_DISCONNECT, hostPeer.id, hostPeer.name, "Host closed the room")
            clients.values.forEach { try { it.sendMessage(msg) } catch (e: Exception) { } }
        } catch (e: Exception) { }
        scope.cancel()
        clients.values.forEach { it.close() }
        clients.clear()
        serverSocket?.close()
    }
}

class ClientHandler(private val socket: Socket) {
    private val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
    private val writer = PrintWriter(BufferedWriter(OutputStreamWriter(socket.getOutputStream())), true)
    private val gson = Gson()

    fun readMessage(): NetworkMessage? {
        return try {
            val line = reader.readLine() ?: return null
            gson.fromJson(line, NetworkMessage::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun sendMessage(message: NetworkMessage) {
        try { writer.println(gson.toJson(message)) } catch (e: Exception) { }
    }

    fun close() { try { socket.close() } catch (e: Exception) { } }
}
