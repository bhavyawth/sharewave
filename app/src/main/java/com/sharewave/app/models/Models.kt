package com.sharewave.app.models

import java.io.Serializable

data class Room(
    val id: String,
    val name: String,
    val hostIp: String,
    val port: Int,
    val createdAt: Long = System.currentTimeMillis()
) : Serializable

data class Peer(
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    var isConnected: Boolean = false,
    var isHost: Boolean = false
) : Serializable

data class FileItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val name: String,
    val path: String,
    val size: Long,
    val mimeType: String,
    @Transient val uri: android.net.Uri? = null
) : Serializable {
    val isImage: Boolean get() = mimeType.startsWith("image/")
    val isVideo: Boolean get() = mimeType.startsWith("video/")
    val isAudio: Boolean get() = mimeType.startsWith("audio/")

    fun formattedSize(): String {
        return when {
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> "${size / 1024} KB"
            size < 1024 * 1024 * 1024 -> "${size / (1024 * 1024)} MB"
            else -> "${size / (1024 * 1024 * 1024)} GB"
        }
    }
}

data class TransferInfo(
    val fileItem: FileItem,
    val peerId: String,
    val peerName: String,
    val isSending: Boolean,
    val transferId: String = java.util.UUID.randomUUID().toString(),
    val progress: Int = 0,
    val status: TransferStatus = TransferStatus.PENDING,
    val errorMessage: String? = null
)

data class IncomingFileOffer(
    val peerId: String,
    val fileItem: FileItem,
    val transferId: String,
    val senderIp: String,
    val port: Int
)

enum class TransferStatus {
    PENDING, IN_PROGRESS, COMPLETED, FAILED, CANCELLED
}

data class NetworkMessage(
    val type: MessageType,
    val senderId: String,
    val senderName: String,
    val payload: String = ""
)

enum class MessageType {
    JOIN_ROOM,
    LEAVE_ROOM,
    PEER_LIST,
    FILE_OFFER,
    FILE_ACCEPT,
    FILE_REJECT,
    FILE_CHUNK,
    FILE_COMPLETE,
    PING,
    PONG
}
