package com.sharewave.app.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.bumptech.glide.Glide
import com.sharewave.app.databinding.ActivityFilePreviewBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class FilePreviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFilePreviewBinding

    companion object {
        const val EXTRA_FILE_PATH = "extra_file_path"
        const val EXTRA_FILE_NAME = "extra_file_name"
        const val EXTRA_MIME_TYPE = "extra_mime_type"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFilePreviewBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val filePath = intent.getStringExtra(EXTRA_FILE_PATH) ?: run { finish(); return }
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: File(filePath).name
        val mimeType = intent.getStringExtra(EXTRA_MIME_TYPE) ?: "*/*"

        supportActionBar?.title = fileName
        binding.tvFileName.text = fileName
        binding.tvMimeType.text = mimeType

        val file = File(filePath)
        if (file.exists()) {
            binding.tvFileSize.text = formatSize(file.length())
            binding.tvLastModified.text = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
                .format(Date(file.lastModified()))
        }

        when {
            mimeType.startsWith("image/") -> {
                binding.ivPreview.visibility = View.VISIBLE
                binding.tvNoPreview.visibility = View.GONE
                Glide.with(this).load(file).into(binding.ivPreview)
            }
            else -> {
                binding.ivPreview.visibility = View.GONE
                binding.tvNoPreview.visibility = View.VISIBLE
                binding.tvNoPreview.text = "No preview available\nfor this file type"
            }
        }

        binding.btnOpen.setOnClickListener { openFile(file, mimeType) }
        binding.btnShare.setOnClickListener { shareFile(file, mimeType) }
    }

    private fun openFile(file: File, mimeType: String) {
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Open with"))
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "No app found to open this file", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareFile(file: File, mimeType: String) {
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share via"))
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Cannot share file", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
        else -> "${bytes / (1024 * 1024 * 1024)} GB"
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }
}
