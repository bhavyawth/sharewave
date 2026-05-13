package com.sharewave.app.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.sharewave.app.R
import com.sharewave.app.ShareWaveApplication
import com.sharewave.app.databinding.ActivityFileTransferBinding
import com.sharewave.app.models.FileItem
import com.sharewave.app.models.Peer
import com.sharewave.app.models.TransferStatus
import com.sharewave.app.network.FileTransferManager
import com.sharewave.app.network.RoomViewModel
import kotlinx.coroutines.launch
import java.io.File

class FileTransferActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFileTransferBinding
    private val viewModel: RoomViewModel by lazy { (application as ShareWaveApplication).getRoomViewModel() }

    private lateinit var fileItem: FileItem
    private lateinit var peer: Peer
    private var transferId: String = ""
    private var savedFilePath: String = ""

    companion object {
        const val EXTRA_FILE_ITEM = "extra_file_item"
        const val EXTRA_PEER = "extra_peer"
        const val EXTRA_IS_RECEIVING = "extra_is_receiving"
        const val EXTRA_SENDER_IP = "extra_sender_ip"
        const val EXTRA_SENDER_PORT = "extra_sender_port"
        const val EXTRA_FILE_NAME = "extra_file_name"
        const val EXTRA_FILE_SIZE = "extra_file_size"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFileTransferBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val isReceiving = intent.getBooleanExtra(EXTRA_IS_RECEIVING, false)

        if (isReceiving) {
            setupReceive()
        } else {
            fileItem = intent.getSerializableExtra(EXTRA_FILE_ITEM) as? FileItem ?: run {
                Toast.makeText(this, "Invalid file", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            peer = intent.getSerializableExtra(EXTRA_PEER) as? Peer ?: run {
                Toast.makeText(this, "Invalid peer", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            setupSend()
        }

        observeTransferEvents()
    }

    private fun setupSend() {
        supportActionBar?.title = "Sending File"
        binding.tvFileName.text = fileItem.name
        binding.tvFileSize.text = fileItem.formattedSize()
        binding.tvPeerName.text = "To: ${peer.name}"
        binding.tvStatus.text = "Waiting for receiver…"
        binding.progressBar.progress = 0

        // Show image preview if applicable
        if (fileItem.isImage && fileItem.uri != null) {
            binding.ivPreview.visibility = View.VISIBLE
            Glide.with(this).load(fileItem.uri).into(binding.ivPreview)
        } else {
            binding.ivPreview.visibility = View.GONE
        }

        binding.ivFileIcon.setImageResource(
            if (fileItem.isImage) R.drawable.ic_image
            else if (fileItem.isVideo) R.drawable.ic_video
            else if (fileItem.isAudio) R.drawable.ic_audio
            else R.drawable.ic_file
        )

        transferId = java.util.UUID.randomUUID().toString()
        binding.progressBar.isIndeterminate = true

        // Offer file via ViewModel - this handles sending the offer message + starting the file transfer server
        viewModel.offerFile(fileItem, peer.id, transferId)

        binding.btnCancel.setOnClickListener { finish() }
        binding.btnDone.visibility = View.GONE
    }

    private fun setupReceive() {
        val senderIp = intent.getStringExtra(EXTRA_SENDER_IP) ?: ""
        val senderPort = intent.getIntExtra(EXTRA_SENDER_PORT, 0)
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: "incoming_file"
        val fileSize = intent.getLongExtra(EXTRA_FILE_SIZE, 0)

        supportActionBar?.title = "Receiving File"
        binding.tvFileName.text = fileName
        binding.tvFileSize.text = FileItem("", fileName, "", fileSize, "*/*").formattedSize()
        binding.tvPeerName.text = "From: $senderIp"
        binding.tvStatus.text = "Connecting…"
        binding.progressBar.progress = 0
        binding.ivPreview.visibility = View.GONE
        binding.ivFileIcon.setImageResource(R.drawable.ic_file)

        transferId = java.util.UUID.randomUUID().toString()
        viewModel.fileTransferManager.receiveFile(senderIp, senderPort, transferId)

        binding.btnCancel.setOnClickListener { finish() }
        binding.btnDone.visibility = View.GONE
    }

    private fun observeTransferEvents() {
        lifecycleScope.launch {
            viewModel.fileTransferManager.transferEvents.collect { event ->
                when (event) {
                    is FileTransferManager.TransferEvent.SendProgress -> {
                        if (event.transferId == transferId) {
                            runOnUiThread {
                                binding.progressBar.isIndeterminate = false
                                binding.progressBar.progress = event.progress
                                binding.tvStatus.text = "Sending… ${event.progress}%"
                                binding.tvProgressPercent.text = "${event.progress}%"
                            }
                        }
                    }
                    is FileTransferManager.TransferEvent.ReceiveProgress -> {
                        if (event.transferId == transferId) {
                            runOnUiThread {
                                binding.progressBar.isIndeterminate = false
                                binding.progressBar.progress = event.progress
                                binding.tvStatus.text = "Receiving… ${event.progress}%"
                                binding.tvProgressPercent.text = "${event.progress}%"
                            }
                        }
                    }
                    is FileTransferManager.TransferEvent.SendComplete -> {
                        if (event.transferId == transferId) {
                            runOnUiThread {
                                binding.progressBar.progress = 100
                                binding.tvStatus.text = "✓ Sent successfully!"
                                binding.tvProgressPercent.text = "100%"
                                binding.btnCancel.visibility = View.GONE
                                binding.btnDone.visibility = View.VISIBLE
                                binding.lottieSuccess.visibility = View.VISIBLE
                                val fadeIn = android.view.animation.AnimationUtils.loadAnimation(this@FileTransferActivity, android.R.anim.fade_in)
                                binding.lottieSuccess.startAnimation(fadeIn)
                            }
                        }
                    }
                    is FileTransferManager.TransferEvent.ReceiveComplete -> {
                        if (event.transferId == transferId) {
                            savedFilePath = event.savedPath
                            runOnUiThread {
                                binding.progressBar.progress = 100
                                binding.tvStatus.text = "✓ Received!\nSaved to: ${event.savedPath}"
                                binding.tvProgressPercent.text = "100%"
                                binding.btnCancel.visibility = View.GONE
                                binding.btnDone.visibility = View.VISIBLE
                                binding.lottieSuccess.visibility = View.VISIBLE
                                val fadeIn = android.view.animation.AnimationUtils.loadAnimation(this@FileTransferActivity, android.R.anim.fade_in)
                                binding.lottieSuccess.startAnimation(fadeIn)

                                // Show image preview for received image
                                val file = File(event.savedPath)
                                val mimeType = MimeTypeMap.getSingleton()
                                    .getMimeTypeFromExtension(file.extension.lowercase()) ?: ""
                                if (mimeType.startsWith("image/")) {
                                    binding.ivPreview.visibility = View.VISIBLE
                                    Glide.with(this@FileTransferActivity).load(file).into(binding.ivPreview)
                                }

                                binding.btnDone.setOnClickListener {
                                    val previewIntent = Intent(
                                        this@FileTransferActivity,
                                        FilePreviewActivity::class.java
                                    ).apply {
                                        putExtra(FilePreviewActivity.EXTRA_FILE_PATH, event.savedPath)
                                        putExtra(FilePreviewActivity.EXTRA_FILE_NAME, file.name)
                                        putExtra(FilePreviewActivity.EXTRA_MIME_TYPE, mimeType)
                                    }
                                    startActivity(previewIntent)
                                }
                            }
                        }
                    }
                    is FileTransferManager.TransferEvent.Error -> {
                        if (event.transferId == transferId) {
                            runOnUiThread {
                                binding.tvStatus.text = "✗ Error: ${event.message}"
                                binding.progressBar.isIndeterminate = false
                                binding.btnCancel.text = "Close"
                            }
                        }
                    }
                    is FileTransferManager.TransferEvent.ReceiveStarted -> {
                        if (event.transferId == transferId) {
                            runOnUiThread {
                                binding.tvFileName.text = event.fileName
                                binding.tvStatus.text = "Receiving ${event.fileName}…"
                            }
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressed()
        return true
    }
}
