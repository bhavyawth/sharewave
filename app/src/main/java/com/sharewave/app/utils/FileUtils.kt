package com.sharewave.app.utils

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.sharewave.app.models.FileItem
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

object FileUtils {

    fun getFileItemFromUri(context: Context, uri: Uri): FileItem? {
        return try {
            val cr = context.contentResolver
            val mimeType = cr.getType(uri) ?: getMimeTypeFromUri(uri) ?: "*/*"
            var name = "unknown_file"
            var size = 0L

            cr.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                }
            }

            FileItem(
                name = name,
                path = uri.toString(),
                size = size,
                mimeType = mimeType,
                uri = uri
            )
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun getMimeTypeFromUri(uri: Uri): String? {
        val extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString())
        return if (extension != null) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
        } else null
    }

    fun saveReceivedFile(context: Context, fileName: String, inputStream: InputStream): File? {
        return try {
            val dir = File(context.getExternalFilesDir(null), "ShareWave/Received")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, sanitizeFileName(fileName))
            FileOutputStream(file).use { out ->
                inputStream.copyTo(out)
            }
            file
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun getReceivedFilesDir(context: Context): File {
        val dir = File(context.getExternalFilesDir(null), "ShareWave/Received")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[^a-zA-Z0-9._\\-]"), "_")
    }

    fun getFileIcon(mimeType: String): Int {
        return when {
            mimeType.startsWith("image/") -> android.R.drawable.ic_menu_gallery
            mimeType.startsWith("video/") -> android.R.drawable.ic_media_play
            mimeType.startsWith("audio/") -> android.R.drawable.ic_media_play
            mimeType == "application/pdf" -> android.R.drawable.ic_menu_agenda
            mimeType.contains("zip") || mimeType.contains("rar") -> android.R.drawable.ic_menu_save
            mimeType.contains("word") || mimeType.contains("document") -> android.R.drawable.ic_menu_edit
            else -> android.R.drawable.ic_menu_save
        }
    }
}
