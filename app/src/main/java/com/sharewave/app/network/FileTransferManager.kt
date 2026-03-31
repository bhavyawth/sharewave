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

class FileTransferManager(private val context: Context) {

    // Fresh scope per transfer - never gets stale
    private var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _transferEvents = MutableSharedFlow<TransferEvent>(
        replay = 1,
        extraBufferCapacity = 512,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    val transferEvents: SharedFlow<TransferEvent> = _transferEvents

    sealed class TransferEvent {
        data class SendProgress(val transferId: String, val progress: Int) : TransferEvent()
        data class ReceiveProgress(val transferId: String, val progress: Int) : TransferEvent()
        data class SendComplete(val transferId: String) : TransferEvent()
        data class ReceiveComplete(val transferId: String, val savedPath: String) : TransferEvent()
        data class Error(val transferId: String, val message: String) : TransferEvent()
        data class ReceiveStarted(val transferId: String, val fileName: String, val fileSize: Long) : TransferEvent()
    }

    fun sendFile(fileItem: FileItem, transferId: String): Int {
        // Ensure scope is active
        if (!scope.isActive) {
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }

        return try {
            val serverSocket = ServerSocket(0)
            val port = serverSocket.localPort

            scope.launch {
                sendFileInternal(serverSocket, fileItem, transferId)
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

            val uri = fileItem.uri ?: android.net.Uri.parse(fileItem.path)
            val inputStream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open file")

            val output = BufferedOutputStream(socket.getOutputStream(), CHUNK_SIZE)

            // Header: name|size\n
            val header = "${fileItem.name}|${fileItem.size}\n"
            output.write(header.toByteArray(Charsets.UTF_8))
            output.flush()

            val buffer = ByteArray(CHUNK_SIZE)
            var sent = 0L
            val total = fileItem.size

            inputStream.use { input ->
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } > 0) {
                    output.write(buffer, 0, bytesRead)
                    sent += bytesRead
                    val progress = if (total > 0) ((sent * 100) / total).toInt().coerceIn(0, 100) else 50
                    _transferEvents.emit(TransferEvent.SendProgress(transferId, progress))
                }
            }

            output.flush()
            _transferEvents.emit(TransferEvent.SendComplete(transferId))

        } catch (e: Exception) {
            _transferEvents.emit(TransferEvent.Error(transferId, "Send failed: ${e.message}"))
        } finally {
            try { socket?.close() } catch (_: Exception) {}
            try { serverSocket.close() } catch (_: Exception) {}
        }
    }

    fun receiveFile(senderIp: String, senderPort: Int, transferId: String) {
        // Ensure scope is active
        if (!scope.isActive) {
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }

        scope.launch {
            // Small delay to let sender's ServerSocket be ready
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
        try {
            socket = Socket()
            socket.receiveBufferSize = CHUNK_SIZE * 2
            socket.connect(InetSocketAddress(senderIp, senderPort), 30000)
            socket.soTimeout = 60000

            val input = BufferedInputStream(socket.getInputStream(), CHUNK_SIZE)

            // Read header: name|size\n
            val header = readLine(input)
            val parts = header.split("|")
            val fileName = parts[0].trim()
            val fileSize = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: -1L

            if (fileName.isEmpty()) throw IOException("Empty filename in header")

            _transferEvents.emit(TransferEvent.ReceiveStarted(transferId, fileName, fileSize))

            val dir = FileUtils.getReceivedFilesDir(context)
            val file = File(dir, fileName)
            outputStream = FileOutputStream(file)

            val buffer = ByteArray(CHUNK_SIZE)
            var received = 0L
            var bytesRead: Int

            while (input.read(buffer).also { bytesRead = it } > 0) {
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
            _transferEvents.emit(TransferEvent.ReceiveComplete(transferId, file.absolutePath))

        } catch (e: Exception) {
            _transferEvents.emit(TransferEvent.Error(transferId, "Receive failed: ${e.message}"))
        } finally {
            try { outputStream?.close() } catch (_: Exception) {}
            try { socket?.close() } catch (_: Exception) {}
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
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    companion object {
        const val CHUNK_SIZE = 65536
    }
}