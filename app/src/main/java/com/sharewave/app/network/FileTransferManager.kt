package com.sharewave.app.network

import android.content.Context
import com.sharewave.app.models.FileItem
import com.sharewave.app.utils.FileUtils
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.*
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

class FileTransferManager(private val context: Context) {

    private var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _transferEvents = MutableSharedFlow<TransferEvent>(
        replay = 1,
        extraBufferCapacity = 512,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    val transferEvents: SharedFlow<TransferEvent> = _transferEvents

    // Track active send sockets and receive sockets by transferId for cancellation
    private val activeSendSockets = ConcurrentHashMap<String, ServerSocket>()
    private val activeReceiveSockets = ConcurrentHashMap<String, Socket>()
    // Track cancelled transfers
    private val cancelledTransfers = ConcurrentHashMap.newKeySet<String>()

    sealed class TransferEvent {
        data class SendProgress(val transferId: String, val progress: Int) : TransferEvent()
        data class ReceiveProgress(val transferId: String, val progress: Int) : TransferEvent()
        data class SendComplete(val transferId: String) : TransferEvent()
        data class ReceiveComplete(val transferId: String, val savedPath: String) : TransferEvent()
        data class Error(val transferId: String, val message: String) : TransferEvent()
        data class ReceiveStarted(val transferId: String, val fileName: String, val fileSize: Long) : TransferEvent()
        data class Cancelled(val transferId: String) : TransferEvent()
    }

    fun sendFile(fileItem: FileItem, transferId: String): Int {
        if (!scope.isActive) {
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }
        cancelledTransfers.remove(transferId)

        return try {
            val serverSocket = ServerSocket(0)
            val port = serverSocket.localPort
            activeSendSockets[transferId] = serverSocket

            scope.launch {
                sendFileInternal(serverSocket, fileItem, transferId)
                activeSendSockets.remove(transferId)
            }
            port
        } catch (e: Exception) {
            scope.launch {
                _transferEvents.emit(TransferEvent.Error(transferId, "Cannot open port: ${e.message}"))
            }
            -1
        }
    }

    private suspend fun sendFileInternal(
        serverSocket: ServerSocket,
        fileItem: FileItem,
        transferId: String
    ) {
        var socket: Socket? = null
        try {
            serverSocket.soTimeout = 60000
            socket = serverSocket.accept()
            socket.sendBufferSize = CHUNK_SIZE * 2

            if (cancelledTransfers.contains(transferId)) {
                _transferEvents.emit(TransferEvent.Cancelled(transferId))
                return
            }

            val uri = fileItem.uri ?: android.net.Uri.parse(fileItem.path)
            val inputStream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open file")

            val output = BufferedOutputStream(socket.getOutputStream(), CHUNK_SIZE)

            val header = "${fileItem.name}|${fileItem.size}\n"
            output.write(header.toByteArray(Charsets.UTF_8))
            output.flush()

            val buffer = ByteArray(CHUNK_SIZE)
            var sent = 0L
            val total = fileItem.size

            inputStream.use { input ->
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } > 0) {
                    if (cancelledTransfers.contains(transferId)) {
                        _transferEvents.emit(TransferEvent.Cancelled(transferId))
                        return
                    }
                    output.write(buffer, 0, bytesRead)
                    sent += bytesRead
                    val progress = if (total > 0) ((sent * 100) / total).toInt().coerceIn(0, 100) else 50
                    _transferEvents.emit(TransferEvent.SendProgress(transferId, progress))
                }
            }

            output.flush()
            _transferEvents.emit(TransferEvent.SendComplete(transferId))

        } catch (e: Exception) {
            if (cancelledTransfers.contains(transferId)) {
                _transferEvents.emit(TransferEvent.Cancelled(transferId))
            } else {
                _transferEvents.emit(TransferEvent.Error(transferId, "Send failed: ${e.message}"))
            }
        } finally {
            try { socket?.close() } catch (_: Exception) {}
            try { serverSocket.close() } catch (_: Exception) {}
        }
    }

    fun receiveFile(senderIp: String, senderPort: Int, transferId: String) {
        if (!scope.isActive) {
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }
        cancelledTransfers.remove(transferId)

        scope.launch {
            delay(500)
            receiveFileInternal(senderIp, senderPort, transferId)
        }
    }

    private suspend fun receiveFileInternal(
        senderIp: String,
        senderPort: Int,
        transferId: String
    ) {
        var socket: Socket? = null
        var outputStream: FileOutputStream? = null
        var tempFile: File? = null
        try {
            socket = Socket()
            socket.receiveBufferSize = CHUNK_SIZE * 2
            socket.connect(InetSocketAddress(senderIp, senderPort), 30000)
            socket.soTimeout = 60000
            activeReceiveSockets[transferId] = socket

            if (cancelledTransfers.contains(transferId)) {
                _transferEvents.emit(TransferEvent.Cancelled(transferId))
                return
            }

            val input = BufferedInputStream(socket.getInputStream(), CHUNK_SIZE)

            val header = readLine(input)
            val parts = header.split("|")
            val fileName = parts[0].trim()
            val fileSize = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: -1L

            if (fileName.isEmpty()) throw IOException("Empty filename in header")

            _transferEvents.emit(TransferEvent.ReceiveStarted(transferId, fileName, fileSize))

            val dir = FileUtils.getReceivedFilesDir(context)
            tempFile = File(dir, "${transferId}_${fileName}")
            outputStream = FileOutputStream(tempFile)

            val buffer = ByteArray(CHUNK_SIZE)
            var received = 0L
            var bytesRead: Int

            while (input.read(buffer).also { bytesRead = it } > 0) {
                if (cancelledTransfers.contains(transferId)) {
                    _transferEvents.emit(TransferEvent.Cancelled(transferId))
                    return
                }
                outputStream.write(buffer, 0, bytesRead)
                received += bytesRead
                val progress = if (fileSize > 0) {
                    ((received * 100) / fileSize).toInt().coerceIn(0, 100)
                } else {
                    minOf((received / 10240).toInt(), 99)
                }
                _transferEvents.emit(TransferEvent.ReceiveProgress(transferId, progress))
            }

            outputStream.flush()
            // Rename to final name
            val finalFile = File(dir, fileName)
            val dest = if (finalFile.exists()) File(dir, "${System.currentTimeMillis()}_$fileName") else finalFile
            tempFile.renameTo(dest)
            tempFile = null

            _transferEvents.emit(TransferEvent.ReceiveComplete(transferId, dest.absolutePath))

        } catch (e: Exception) {
            tempFile?.delete()
            if (cancelledTransfers.contains(transferId)) {
                _transferEvents.emit(TransferEvent.Cancelled(transferId))
            } else {
                _transferEvents.emit(TransferEvent.Error(transferId, "Receive failed: ${e.message}"))
            }
        } finally {
            activeReceiveSockets.remove(transferId)
            try { outputStream?.close() } catch (_: Exception) {}
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    fun cancelTransfer(transferId: String) {
        cancelledTransfers.add(transferId)
        // Close any active sockets immediately
        activeSendSockets[transferId]?.let {
            try { it.close() } catch (_: Exception) {}
            activeSendSockets.remove(transferId)
        }
        activeReceiveSockets[transferId]?.let {
            try { it.close() } catch (_: Exception) {}
            activeReceiveSockets.remove(transferId)
        }
        scope.launch {
            _transferEvents.emit(TransferEvent.Cancelled(transferId))
        }
    }

    private fun readLine(input: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    fun cancel() {
        scope.cancel()
        activeSendSockets.values.forEach { try { it.close() } catch (_: Exception) {} }
        activeReceiveSockets.values.forEach { try { it.close() } catch (_: Exception) {} }
        activeSendSockets.clear()
        activeReceiveSockets.clear()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    companion object {
        const val CHUNK_SIZE = 65536
    }
}
