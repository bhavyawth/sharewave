package com.sharewave.app.activities

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.sharewave.app.R
import com.sharewave.app.ShareWaveApplication
import com.sharewave.app.adapters.PeerAdapter
import com.sharewave.app.adapters.TransferAdapter
import com.sharewave.app.databinding.ActivityRoomBinding
import com.sharewave.app.models.FileItem
import com.sharewave.app.models.IncomingFileOffer
import com.sharewave.app.models.Peer
import com.sharewave.app.network.RoomViewModel
import com.sharewave.app.utils.FileUtils
import com.sharewave.app.utils.QRUtils

class RoomActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRoomBinding
    private val viewModel: RoomViewModel by lazy { (application as ShareWaveApplication).getRoomViewModel() }
    private lateinit var peerAdapter: PeerAdapter
    private lateinit var transferAdapter: TransferAdapter
    private var selectedPeer: Peer? = null
    private var wasConnected: Boolean = false
    private var isPickingFile: Boolean = false
    private var lastTransferInitiatedTime: Long = 0

    private val filePicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        try {
            uri?.let { handleSelectedFile(it) }
        } finally {
            isPickingFile = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRoomBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)

        setupRecyclerViews()
        observeViewModel()
        setupButtons()
    }

    private fun setupRecyclerViews() {
        peerAdapter = PeerAdapter { peer ->
            selectedPeer = peer
            showPeerOptions(peer)
        }
        binding.rvPeers.apply {
            layoutManager = LinearLayoutManager(this@RoomActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = peerAdapter
        }

        transferAdapter = TransferAdapter { transfer ->
            if (transfer.status == com.sharewave.app.models.TransferStatus.COMPLETED && !transfer.isSending) {
                val file = java.io.File(transfer.fileItem.path)
                if (!file.exists()) {
                    Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show()
                    return@TransferAdapter
                }
                val mimeType = android.webkit.MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
                val intent = Intent(this, FilePreviewActivity::class.java).apply {
                    putExtra(FilePreviewActivity.EXTRA_FILE_PATH, file.absolutePath)
                    putExtra(FilePreviewActivity.EXTRA_FILE_NAME, file.name)
                    putExtra(FilePreviewActivity.EXTRA_MIME_TYPE, mimeType)
                }
                startActivity(intent)
            }
        }
        binding.rvTransfers.apply {
            layoutManager = LinearLayoutManager(this@RoomActivity)
            adapter = transferAdapter
        }
    }

    private fun observeViewModel() {
        viewModel.peers.observe(this) { peers ->
            peerAdapter.submitList(peers)
            binding.tvPeerCount.text = "${peers.size} device${if (peers.size != 1) "s" else ""} connected"
            binding.tvNoPeers.visibility = if (peers.size <= 1) View.VISIBLE else View.GONE
        }

        viewModel.transfers.observe(this) { transfers ->
            transferAdapter.submitList(transfers)
            binding.tvNoTransfers.visibility = if (transfers.isEmpty()) View.VISIBLE else View.GONE
            // Track when transfers are active - update timestamp on any transfer state change
            if (transfers.any { it.status == com.sharewave.app.models.TransferStatus.IN_PROGRESS || it.status == com.sharewave.app.models.TransferStatus.PENDING }) {
                lastTransferInitiatedTime = System.currentTimeMillis()
            }
        }

        viewModel.connectionStatus.observe(this) { status ->
            when (status) {
                RoomViewModel.ConnectionStatus.CONNECTED_HOST -> {
                    binding.chipStatus.text = "Hosting"
                    binding.chipStatus.setChipBackgroundColorResource(R.color.status_host)
                    wasConnected = true
                }
                RoomViewModel.ConnectionStatus.CONNECTED_CLIENT -> {
                    binding.chipStatus.text = "Connected"
                    binding.chipStatus.setChipBackgroundColorResource(R.color.status_connected)
                    wasConnected = true
                }
                RoomViewModel.ConnectionStatus.CONNECTING -> {
                    binding.chipStatus.text = "Connecting…"
                    binding.chipStatus.setChipBackgroundColorResource(R.color.status_connecting)
                }
                RoomViewModel.ConnectionStatus.DISCONNECTED -> {
                    binding.chipStatus.text = "Disconnected"
                    binding.chipStatus.setChipBackgroundColorResource(R.color.status_disconnected)
                    // Never auto-finish, let user leave manually
                }
                else -> {}
            }
        }

        viewModel.currentRoom.observe(this) { room ->
            room?.let {
                supportActionBar?.title = it.name
                binding.tvRoomInfo.text = "${it.hostIp}:${it.port}"
            }
        }

        viewModel.snackbarMessage.observe(this) { msg ->
            if (!msg.isNullOrEmpty()) {
                Snackbar.make(binding.root, msg, Snackbar.LENGTH_SHORT).show()
            }
        }

        viewModel.incomingFileOffer.observe(this) { offer ->
            offer?.let { fileOffer ->
                showIncomingFileDialog(fileOffer)
            }
        }
    }

    private fun setupButtons() {
        binding.fabSendFile.setOnClickListener {
            if (viewModel.peers.value.let { it != null && it.size > 1 }) {
                showPeerPickerForSend()
            } else {
                Toast.makeText(this, "No other devices connected yet", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnShowQR.setOnClickListener {
            showQRDialog()
        }
    }

    private fun showPeerOptions(peer: Peer) {
        if (peer.id == viewModel.getSelfPeer().id) return
        MaterialAlertDialogBuilder(this)
            .setTitle(peer.name)
            .setItems(arrayOf("Send File")) { _, which ->
                when (which) {
                    0 -> {
                        selectedPeer = peer
                        isPickingFile = true
                        filePicker.launch("*/*")
                    }
                }
            }
            .show()
    }

    private fun showPeerPickerForSend() {
        val peers = viewModel.peers.value?.filter {
            it.id != viewModel.getSelfPeer().id
        } ?: return

        if (peers.isEmpty()) {
            Toast.makeText(this, "No other devices in room", Toast.LENGTH_SHORT).show()
            return
        }

        val names = peers.map { it.name }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Send File To")
            .setItems(names) { _, which ->
                selectedPeer = peers[which]
                isPickingFile = true
                filePicker.launch("*/*")
            }
            .show()
    }

    private fun handleSelectedFile(uri: Uri) {
        val peer = selectedPeer ?: run {
            Toast.makeText(this, "No peer selected", Toast.LENGTH_SHORT).show()
            return
        }
        val fileItem = FileUtils.getFileItemFromUri(this, uri) ?: run {
            Toast.makeText(this, "Cannot read file", Toast.LENGTH_SHORT).show()
            return
        }
        val transferId = java.util.UUID.randomUUID().toString()
        viewModel.offerFile(fileItem, peer.id, transferId)
        Toast.makeText(this, "Sending ${fileItem.name} to ${peer.name}...", Toast.LENGTH_SHORT).show()
    }

    private fun showIncomingFileDialog(offer: com.sharewave.app.models.IncomingFileOffer) {
        val fileItem = offer.fileItem
        val peerName = viewModel.peers.value?.find { it.id == offer.peerId }?.name ?: "Unknown"
        MaterialAlertDialogBuilder(this)
            .setTitle("Incoming File")
            .setMessage("$peerName wants to send:\n\n${fileItem.name}\n${fileItem.formattedSize()}")
            .setPositiveButton("Accept") { _, _ ->
                viewModel.acceptFileOffer(offer)
            }
            .setNegativeButton("Decline") { _, _ ->
                viewModel.rejectFileOffer()
            }
            .setCancelable(false)
            .show()
    }

    private fun showQRDialog() {
        val room = viewModel.currentRoom.value ?: return
        val bitmap = QRUtils.generateQRBitmap(room) ?: return

        val dialogView = layoutInflater.inflate(R.layout.dialog_qr_code, null)
        val imageView = dialogView.findViewById<android.widget.ImageView>(R.id.ivQrCode)
        val tvInfo = dialogView.findViewById<android.widget.TextView>(R.id.tvQrInfo)
        imageView.setImageBitmap(bitmap)
        tvInfo.text = "Room: ${room.name}\n${room.hostIp}:${room.port}"

        MaterialAlertDialogBuilder(this)
            .setTitle("Share Room QR")
            .setView(dialogView)
            .setPositiveButton("Done", null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.room_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_leave -> {
                showLeaveConfirmation()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun showLeaveConfirmation() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Leave Room?")
            .setMessage("You will be disconnected from the room.")
            .setPositiveButton("Leave") { _, _ ->
                viewModel.leaveRoom()
                finish()
            }
            .setNegativeButton("Stay", null)
            .show()
    }

    override fun onBackPressed() {
        showLeaveConfirmation()
    }

    private fun getLastTransferTime(): Long {
        return lastTransferInitiatedTime
    }
}
