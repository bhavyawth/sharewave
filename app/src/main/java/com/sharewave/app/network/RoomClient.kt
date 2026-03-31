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
    private val selfPeer: Peer
) {
    private val gson = Gson()
    private var socket: Socket? = null
    private var reader: BufferedReader? = null
    private var writer: PrintWriter? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _events = MutableSharedFlow<ClientEvent>(replay = 0, extraBufferCapacity = 64)
    val events: SharedFlow<ClientEvent> = _events

    sealed class ClientEvent {
        object Connected : ClientEvent()
        object Disconnected : ClientEvent()
        data class MessageReceived(val message: NetworkMessage) : ClientEvent()
        data class Error(val message: String) : ClientEvent()
    }

    fun connect() {
        scope.launch {
            var retries = 0
            val maxRetries = 5

            while (isActive && retries < maxRetries) {
                try {
                    val newSocket = Socket(hostIp, hostPort)
                    newSocket.keepAlive = true
                    newSocket.soTimeout = 0
                    newSocket.setPerformancePreferences(0, 1, 0)
                    newSocket.tcpNoDelay = true
                    socket = newSocket
                    reader = BufferedReader(InputStreamReader(socket!!.getInputStream()))
                    writer = PrintWriter(BufferedWriter(OutputStreamWriter(socket!!.getOutputStream())), true)

                    sendMessage(NetworkMessage(
                        type = MessageType.JOIN_ROOM,
                        senderId = selfPeer.id,
                        senderName = selfPeer.name
                    ))

                    _events.emit(ClientEvent.Connected)
                    retries = 0

                    // Listen for messages - null means connection closed
                    while (isActive) {
                        val line = try {
                            reader?.readLine()
                        } catch (e: java.io.IOException) {
                            null // treat any IO error as disconnect
                        }

                        if (line == null) {
                            // Connection truly closed, break inner loop to trigger reconnect
                            break
                        }

                        try {
                            val msg = gson.fromJson(line, NetworkMessage::class.java)
                            _events.emit(ClientEvent.MessageReceived(msg))
                        } catch (e: Exception) {
                            // malformed message, skip
                        }
                    }

                    // If we get here, connection dropped - close cleanly
                    try { socket?.close() } catch (e: Exception) { }
                    socket = null

                    // Only emit error if still active (not a manual disconnect)
                    if (isActive) {
                        retries++
                        _events.emit(ClientEvent.Error("Connection lost, retrying ($retries/$maxRetries)..."))
                        delay(2000L * retries) // 2s, 4s, 6s, 8s, 10s
                    }

                } catch (e: Exception) {
                    try { socket?.close() } catch (ex: Exception) { }
                    socket = null
                    retries++
                    if (retries < maxRetries && isActive) {
                        _events.emit(ClientEvent.Error("Failed to connect, retrying ($retries/$maxRetries)..."))
                        delay(2000L * retries)
                    } else {
                        _events.emit(ClientEvent.Error("Could not connect: ${e.message}"))
                        break
                    }
                }
            }

            if (isActive) {
                _events.emit(ClientEvent.Disconnected)
            }
        }
    }

    fun sendMessage(message: NetworkMessage) {
        scope.launch {
            try {
                writer?.println(gson.toJson(message))
            } catch (e: Exception) {
                _events.emit(ClientEvent.Error("Send failed: ${e.message}"))
            }
        }
    }

    fun disconnect() {
        sendMessage(NetworkMessage(
            type = MessageType.LEAVE_ROOM,
            senderId = selfPeer.id,
            senderName = selfPeer.name
        ))
        scope.cancel()
        socket?.close()
    }

    fun isConnected() = socket?.isConnected == true && socket?.isClosed == false
}
