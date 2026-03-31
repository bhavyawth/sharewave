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

class RoomServer(
    private val port: Int,
    private val hostPeer: Peer
) {
    private val gson = Gson()
    private var serverSocket: ServerSocket? = null
    private val clients = ConcurrentHashMap<String, ClientHandler>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _events = MutableSharedFlow<ServerEvent>(replay = 0, extraBufferCapacity = 64)
    val events: SharedFlow<ServerEvent> = _events

    sealed class ServerEvent {
        data class PeerJoined(val peer: Peer) : ServerEvent()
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

            val peer = Peer(
                id = joinMsg.senderId,
                name = joinMsg.senderName,
                ip = socket.inetAddress.hostAddress ?: "",
                port = socket.port,
                isConnected = true
            )

            clients[peer.id] = handler
            _events.emit(ServerEvent.PeerJoined(peer))

            // Send host's peer info to the newly connected client
            handler.sendMessage(NetworkMessage(
                type = MessageType.JOIN_ROOM,
                senderId = hostPeer.id,
                senderName = hostPeer.name
            ))

            // Send updated peer list to all
            broadcastPeerList()

            // Listen for messages from this client
            while (socket.isConnected && !socket.isClosed) {
                val msg = handler.readMessage() ?: break
                when (msg.type) {
                    MessageType.LEAVE_ROOM -> break
                    MessageType.PING -> handler.sendMessage(
                        NetworkMessage(MessageType.PONG, hostPeer.id, hostPeer.name)
                    )
                    else -> {
                        _events.emit(ServerEvent.MessageReceived(msg, peer.id))
                        // Relay to target or broadcast
                        relayMessage(msg, peer.id)
                    }
                }
            }
        } catch (e: Exception) {
            // Client disconnected
        } finally {
            val peerId = clients.entries.find { it.value == handler }?.key
            peerId?.let {
                clients.remove(it)
                _events.emit(ServerEvent.PeerLeft(it))
                broadcastPeerList()
            }
            handler.close()
        }
    }

    private fun relayMessage(message: NetworkMessage, fromPeerId: String) {
        scope.launch {
            clients.forEach { (id, handler) ->
                if (id != fromPeerId) {
                    try { handler.sendMessage(message) } catch (e: Exception) { /* ignore */ }
                }
            }
        }
    }

    private fun broadcastPeerList() {
        scope.launch {
            val allPeers = mutableListOf(hostPeer)
            clients.forEach { (id, _) ->
                // minimal peer info from events - we track names in ServerEvent
            }
            val listMsg = NetworkMessage(
                type = MessageType.PEER_LIST,
                senderId = hostPeer.id,
                senderName = hostPeer.name,
                payload = gson.toJson(clients.keys.toList())
            )
            clients.values.forEach {
                try { it.sendMessage(listMsg) } catch (e: Exception) { /* ignore */ }
            }
        }
    }

    fun broadcast(message: NetworkMessage) {
        scope.launch {
            clients.values.forEach {
                try { it.sendMessage(message) } catch (e: Exception) { /* ignore */ }
            }
        }
    }

    fun sendTo(peerId: String, message: NetworkMessage) {
        scope.launch {
            clients[peerId]?.sendMessage(message)
        }
    }

    fun getConnectedCount() = clients.size

    fun stop() {
        scope.cancel()
        clients.values.forEach { it.close() }
        clients.clear()
        serverSocket?.close()
    }
}

class ClientHandler(private val socket: Socket) {
    private val reader: BufferedReader
    private val writer: PrintWriter

    init {
        reader = BufferedReader(InputStreamReader(socket.getInputStream()))
        writer = PrintWriter(BufferedWriter(OutputStreamWriter(socket.getOutputStream())), true)
    }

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
        writer.println(gson.toJson(message))
    }

    fun close() {
        try { socket.close() } catch (e: Exception) { /* ignore */ }
    }
}
