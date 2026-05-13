package com.sharewave.app.network

import com.google.gson.Gson
import com.sharewave.app.models.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.*
import java.net.Socket

class RoomClient(
    private val hostIp: String,
    private val hostPort: Int,
    private val selfPeer: Peer,
    private val joinPayloadBuilder: ((isHost: Boolean) -> String)? = null
) {
    private val gson = Gson()
    private var socket: Socket? = null
    private var reader: BufferedReader? = null
    private var writer: PrintWriter? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile private var manualDisconnect = false

    private val _events = MutableSharedFlow<ClientEvent>(replay = 0, extraBufferCapacity = 64)
    val events: SharedFlow<ClientEvent> = _events

    sealed class ClientEvent {
        object Connected : ClientEvent()
        object Disconnected : ClientEvent()
        data class MessageReceived(val message: NetworkMessage) : ClientEvent()
        data class Error(val message: String) : ClientEvent()
        data class Reconnecting(val attempt: Int, val maxAttempts: Int) : ClientEvent()
        object ReconnectFailed : ClientEvent()
        object KickedByHost : ClientEvent()
    }

    fun connect() {
        manualDisconnect = false
        scope.launch {
            var retries = 0
            val maxRetries = 5
            while (isActive && retries < maxRetries && !manualDisconnect) {
                try {
                    val newSocket = Socket(hostIp, hostPort).also {
                        it.keepAlive = true; it.tcpNoDelay = true; it.soTimeout = 0
                    }
                    socket = newSocket
                    reader = BufferedReader(InputStreamReader(socket!!.getInputStream()))
                    writer = PrintWriter(BufferedWriter(OutputStreamWriter(socket!!.getOutputStream())), true)

                    // Send JOIN with avatar payload
                    val payload = joinPayloadBuilder?.invoke(false) ?: ""
                    sendRaw(NetworkMessage(MessageType.JOIN_ROOM, selfPeer.id, selfPeer.name, payload))

                    _events.emit(ClientEvent.Connected)
                    retries = 0

                    while (isActive && !manualDisconnect) {
                        val line = try { reader?.readLine() } catch (e: IOException) { null }
                        if (line == null) break
                        try {
                            val msg = gson.fromJson(line, NetworkMessage::class.java)
                            when (msg.type) {
                                MessageType.KICK_PEER -> {
                                    if (msg.payload.isNotEmpty()) {
                                        _events.emit(ClientEvent.KickedByHost)
                                        manualDisconnect = true; break
                                    }
                                }
                                MessageType.HOST_DISCONNECT -> {
                                    _events.emit(ClientEvent.MessageReceived(msg))
                                    break
                                }
                                else -> _events.emit(ClientEvent.MessageReceived(msg))
                            }
                        } catch (e: Exception) { }
                    }

                    try { socket?.close() } catch (e: Exception) { }
                    socket = null

                    if (isActive && !manualDisconnect) {
                        retries++
                        _events.emit(ClientEvent.Reconnecting(retries, maxRetries))
                        delay(2000L * retries)
                    }
                } catch (e: Exception) {
                    try { socket?.close() } catch (ex: Exception) { }
                    socket = null
                    retries++
                    if (retries < maxRetries && isActive && !manualDisconnect) {
                        _events.emit(ClientEvent.Reconnecting(retries, maxRetries))
                        delay(2000L * retries)
                    } else if (!manualDisconnect) {
                        _events.emit(ClientEvent.Error("Could not connect: ${e.message}"))
                        break
                    }
                }
            }
            if (isActive && !manualDisconnect && retries >= maxRetries)
                _events.emit(ClientEvent.ReconnectFailed)
            if (!manualDisconnect) _events.emit(ClientEvent.Disconnected)
        }
    }

    suspend fun ensureConnected(retries: Int = 3): Boolean {
        if (isConnected()) return true
        repeat(retries) { attempt ->
            try {
                val newSocket = Socket(hostIp, hostPort).also { it.keepAlive = true; it.tcpNoDelay = true }
                socket = newSocket
                reader = BufferedReader(InputStreamReader(socket!!.getInputStream()))
                writer = PrintWriter(BufferedWriter(OutputStreamWriter(socket!!.getOutputStream())), true)
                val payload = joinPayloadBuilder?.invoke(false) ?: ""
                sendRaw(NetworkMessage(MessageType.JOIN_ROOM, selfPeer.id, selfPeer.name, payload))
                _events.emit(ClientEvent.Connected)
                return true
            } catch (e: Exception) { delay(1000L * (attempt + 1)) }
        }
        return false
    }

    private fun sendRaw(message: NetworkMessage) {
        try { writer?.println(gson.toJson(message)) } catch (e: Exception) { }
    }

    fun sendMessage(message: NetworkMessage) {
        scope.launch {
            try { writer?.println(gson.toJson(message)) }
            catch (e: Exception) { _events.emit(ClientEvent.Error("Send failed: ${e.message}")) }
        }
    }

    fun disconnect() {
        manualDisconnect = true
        try { sendRaw(NetworkMessage(MessageType.LEAVE_ROOM, selfPeer.id, selfPeer.name)) } catch (e: Exception) { }
        scope.cancel()
        try { socket?.close() } catch (e: Exception) { }
    }

    fun isConnected() = socket?.isConnected == true && socket?.isClosed == false
}
