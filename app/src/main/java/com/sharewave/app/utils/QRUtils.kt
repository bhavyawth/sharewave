package com.sharewave.app.utils

import android.graphics.Bitmap
import com.google.gson.Gson
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.sharewave.app.models.Room

object QRUtils {

    private val gson = Gson()

    fun generateQRBitmap(room: Room, size: Int = 512): Bitmap? {
        return try {
            val content = gson.toJson(room)
            val hints = mapOf(EncodeHintType.MARGIN to 1)
            val writer = QRCodeWriter()
            val matrix = writer.encode(content, BarcodeFormat.QR_CODE, size, size, hints)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
            for (x in 0 until size) {
                for (y in 0 until size) {
                    bmp.setPixel(x, y, if (matrix[x, y]) 0xFF1A1A2E.toInt() else 0xFFF5F5F5.toInt())
                }
            }
            bmp
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun decodeRoomFromQR(content: String): Room? {
        return try {
            gson.fromJson(content, Room::class.java)
        } catch (e: Exception) {
            // Maybe it's a legacy ip:port format
            try {
                val parts = content.split(":")
                if (parts.size >= 2) {
                    Room(
                        id = java.util.UUID.randomUUID().toString(),
                        name = "Scanned Room",
                        hostIp = parts[0],
                        port = parts[1].toInt()
                    )
                } else null
            } catch (e2: Exception) {
                null
            }
        }
    }
}
