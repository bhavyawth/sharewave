package com.sharewave.app.activities

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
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
import com.sharewave.app.models.TransferStatus
import com.sharewave.app.network.ConnectionForegroundService
import com.sharewave.app.network.RoomViewModel
import com.sharewave.app.utils.FileUtils
import com.sharewave.app.utils.QRUtils
import java.io.File
import java.io.FileOutputStream

class RoomActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRoomBinding
    private val viewModel: RoomViewModel by lazy { (application as ShareWaveApplication).getRoomViewModel() }
    private lateinit var peerAdapter: PeerAdapter
    private lateinit var transferAdapter: TransferAdapter
    private var selectedPeer: Peer? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { handleSelectedFile(it) }
    }

    private val profilePicPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { saveProfilePicture(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRoomBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        setupRecyclerViews()
        observeViewModel()
        setupButtons()
    }

    override fun onResume() {
        super.onResume()
        loadSelfAvatar()
    }

    override fun onStart() {
        super.onStart()
        // Stop foreground service when app is visible — user is actively using it
        ConnectionForegroundService.stop(this)
    }

    override fun onStop() {
        super.onStop()
        // Start foreground service when app goes background (e.g. file picker)
        // Only if we're actually connected
        val status = viewModel.connectionStatus.value
        if (status == RoomViewModel.ConnectionStatus.CONNECTED_HOST ||
            status == RoomViewModel.ConnectionStatus.CONNECTED_CLIENT) {
            val roomName = viewModel.currentRoom.value?.name ?: "Room"
            ConnectionForegroundService.start(this, roomName)
        }
    }

    private fun setupRecyclerViews() {
        buildPeerAdapter()

        transferAdapter = TransferAdapter(
            onItemClick = { transfer ->
                if (transfer.status == TransferStatus.COMPLETED && !transfer.isSending) {
                    openReceivedFile(transfer.fileItem.path)
                }
            },
            onCancelClick = { transfer ->
                if (transfer.status == TransferStatus.IN_PROGRESS || transfer.status == TransferStatus.PENDING) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Cancel Transfer?")
                        .setMessage("Stop transferring ${transfer.fileItem.name}?")
                        .setPositiveButton("Stop") { _, _ -> viewModel.cancelTransfer(transfer.transferId) }
                        .setNegativeButton("Keep going", null)
                        .show()
                }
            }
        )
        binding.rvTransfers.apply {
            layoutManager = LinearLayoutManager(this@RoomActivity)
            adapter = transferAdapter
        }
    }

    private fun buildPeerAdapter() {
        val self = viewModel.getSelfPeer()
        val isHost = viewModel.isHostRole.value == true
        peerAdapter = PeerAdapter(
            selfId = self.id,
            isHost = isHost,
            onPeerClick = { peer -> if (peer.id != self.id) showPeerOptions(peer) },
            onKickClick = { peer ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Remove ${peer.name}?")
                    .setMessage("This will disconnect them from the room.")
                    .setPositiveButton("Remove") { _, _ -> viewModel.kickPeer(peer.id) }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )
        binding.rvPeers.apply {
            layoutManager = LinearLayoutManager(this@RoomActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = peerAdapter
        }
    }

    private fun observeViewModel() {
        viewModel.isHostRole.observe(this) {
            buildPeerAdapter()
            viewModel.peers.value?.let { p -> peerAdapter.submitList(p) }
        }

        viewModel.peers.observe(this) { peers ->
            peerAdapter.submitList(peers)
            binding.tvPeerCount.text = "${peers.size} online"
            binding.tvNoPeers.visibility = if (peers.size <= 1) View.VISIBLE else View.GONE
        }

        viewModel.transfers.observe(this) { transfers ->
            transferAdapter.submitList(transfers)
            binding.tvNoTransfers.visibility = if (transfers.isEmpty()) View.VISIBLE else View.GONE
            binding.tvTransferCount.text = if (transfers.isEmpty()) "" else "${transfers.size} transfer${if (transfers.size != 1) "s" else ""}"
        }

        viewModel.connectionStatus.observe(this) { status ->
            when (status) {
                RoomViewModel.ConnectionStatus.CONNECTED_HOST -> {
                    binding.chipStatus.text = "● Hosting"
                    binding.chipStatus.setChipBackgroundColorResource(R.color.chip_host_bg)
                    binding.chipStatus.setTextColor(getColor(R.color.status_host))
                }
                RoomViewModel.ConnectionStatus.CONNECTED_CLIENT -> {
                    binding.chipStatus.text = "● Connected"
                    binding.chipStatus.setChipBackgroundColorResource(R.color.chip_connected_bg)
                    binding.chipStatus.setTextColor(getColor(R.color.status_connected))
                }
                RoomViewModel.ConnectionStatus.CONNECTING -> {
                    binding.chipStatus.text = "○ Connecting…"
                    binding.chipStatus.setChipBackgroundColorResource(R.color.chip_warn_bg)
                    binding.chipStatus.setTextColor(getColor(R.color.status_connecting))
                }
                RoomViewModel.ConnectionStatus.RECONNECTING -> {
                    binding.chipStatus.text = "↺ Reconnecting…"
                    binding.chipStatus.setChipBackgroundColorResource(R.color.chip_warn_bg)
                    binding.chipStatus.setTextColor(getColor(R.color.status_connecting))
                }
                RoomViewModel.ConnectionStatus.DISCONNECTED -> {
                    binding.chipStatus.text = "○ Disconnected"
                    binding.chipStatus.setChipBackgroundColorResource(R.color.chip_error_bg)
                    binding.chipStatus.setTextColor(getColor(R.color.status_disconnected))
                }
                else -> {}
            }
        }

        viewModel.currentRoom.observe(this) { room ->
            room?.let {
                binding.tvRoomName.text = it.name
                binding.tvRoomIp.text = "${it.hostIp}:${it.port}"
            }
        }

        viewModel.snackbarMessage.observe(this) { msg ->
            if (!msg.isNullOrEmpty()) {
                Snackbar.make(binding.root, msg, Snackbar.LENGTH_SHORT)
                    .setBackgroundTint(getColor(R.color.card_bg))
                    .setTextColor(getColor(R.color.text_primary))
                    .show()
            }
        }

        viewModel.incomingFileOffer.observe(this) { offer ->
            offer?.let { showIncomingFileDialog(it) }
        }

        viewModel.kickedEvent.observe(this) { kicked ->
            if (kicked == true) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Removed from Room")
                    .setMessage("The host removed you from this room.")
                    .setPositiveButton("OK") { _, _ -> viewModel.leaveRoom(); finish() }
                    .setCancelable(false).show()
            }
        }

        viewModel.hostDisconnectedEvent.observe(this) { failed ->
            if (failed == true) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Host Disconnected")
                    .setMessage("Could not reconnect. The room is no longer available.")
                    .setPositiveButton("Leave") { _, _ -> viewModel.leaveRoom(); finish() }
                    .setCancelable(false).show()
            }
        }
    }

    private fun setupButtons() {
        binding.fabSendFile.setOnClickListener {
            val peers = viewModel.peers.value?.filter { it.id != viewModel.getSelfPeer().id }
            if (peers.isNullOrEmpty()) {
                Snackbar.make(binding.root, "No other devices connected yet", Snackbar.LENGTH_SHORT).show()
            } else {
                showPeerPickerForSend()
            }
        }

        binding.btnShowQR.setOnClickListener { showQRDialog() }

        // Avatar click → profile picture options
        binding.ivSelfAvatarContainer.setOnClickListener { showProfileOptions() }
    }

    private fun showPeerOptions(peer: Peer) {
        val options = buildList {
            add("📁  Send File")
            add("📳  Send Vibration")
            if (viewModel.isHostRole.value == true) add("🚫  Remove from Room")
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(peer.name)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> { selectedPeer = peer; filePicker.launch("*/*") }
                    1 -> viewModel.sendVibration(peer.id)
                    2 -> MaterialAlertDialogBuilder(this)
                        .setTitle("Remove ${peer.name}?")
                        .setPositiveButton("Remove") { _, _ -> viewModel.kickPeer(peer.id) }
                        .setNegativeButton("Cancel", null).show()
                }
            }.show()
    }

    private fun showPeerPickerForSend() {
        val self = viewModel.getSelfPeer()
        val peers = viewModel.peers.value?.filter { it.id != self.id } ?: return
        if (peers.size == 1) {
            selectedPeer = peers[0]
            filePicker.launch("*/*")
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Send File To")
            .setItems(peers.map { it.name }.toTypedArray()) { _, which ->
                selectedPeer = peers[which]; filePicker.launch("*/*")
            }.show()
    }

    private fun handleSelectedFile(uri: Uri) {
        val peer = selectedPeer ?: run {
            Toast.makeText(this, "No peer selected", Toast.LENGTH_SHORT).show(); return
        }
        val fileItem = FileUtils.getFileItemFromUri(this, uri) ?: run {
            Toast.makeText(this, "Cannot read file", Toast.LENGTH_SHORT).show(); return
        }
        viewModel.offerFile(fileItem, peer.id, java.util.UUID.randomUUID().toString())
    }

    private fun showIncomingFileDialog(offer: IncomingFileOffer) {
        val peerName = viewModel.peers.value?.find { it.id == offer.peerId }?.name ?: "Someone"
        MaterialAlertDialogBuilder(this)
            .setTitle("📥  Incoming File")
            .setMessage("$peerName wants to send:\n\n${offer.fileItem.name}\n${offer.fileItem.formattedSize()}")
            .setPositiveButton("Accept") { _, _ -> viewModel.acceptFileOffer(offer) }
            .setNegativeButton("Decline") { _, _ -> viewModel.rejectFileOffer() }
            .setCancelable(false).show()
    }

    private fun showQRDialog() {
        val room = viewModel.currentRoom.value ?: return
        val bitmap = QRUtils.generateQRBitmap(room) ?: return
        val dialogView = layoutInflater.inflate(R.layout.dialog_qr_code, null)
        dialogView.findViewById<android.widget.ImageView>(R.id.ivQrCode).setImageBitmap(bitmap)
        dialogView.findViewById<android.widget.TextView>(R.id.tvQrInfo).text =
            "${room.name}\n${room.hostIp}:${room.port}"
        MaterialAlertDialogBuilder(this)
            .setTitle("Share Room")
            .setView(dialogView)
            .setPositiveButton("Done", null).show()
    }

    private fun showProfileOptions() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Your Profile")
            .setItems(arrayOf("Change Name", "Change Photo", "Remove Photo")) { _, which ->
                when (which) {
                    0 -> showChangeNameDialog()
                    1 -> profilePicPicker.launch("image/*")
                    2 -> {
                        viewModel.updateProfilePicture("")
                        loadSelfAvatar()
                    }
                }
            }.show()
    }

    private fun showChangeNameDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_input, null)
        val et = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.etInput)
        et.setText(viewModel.getSelfPeer().name)
        MaterialAlertDialogBuilder(this)
            .setTitle("Your Name")
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                val name = et.text?.toString()?.trim() ?: ""
                if (name.isNotEmpty()) { viewModel.updateSelfName(name); loadSelfAvatar() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun saveProfilePicture(uri: Uri) {
        try {
            val bmp = BitmapFactory.decodeStream(contentResolver.openInputStream(uri)) ?: return
            val max = 256
            val scaled = if (bmp.width > max || bmp.height > max) {
                val s = max.toFloat() / maxOf(bmp.width, bmp.height)
                Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true)
            } else bmp
            val dir = File(filesDir, "avatars").also { it.mkdirs() }
            val file = File(dir, "profile_${System.currentTimeMillis()}.jpg")
            FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            viewModel.updateProfilePicture(file.absolutePath)
            loadSelfAvatar()
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to save photo", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadSelfAvatar() {
        val self = viewModel.getSelfPeer()
        val path = self.profilePicturePath
        if (!path.isNullOrEmpty()) {
            val file = File(path)
            if (file.exists()) {
                try {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null) {
                        binding.ivSelfAvatar.setImageBitmap(bmp)
                        binding.ivSelfAvatar.visibility = View.VISIBLE
                        binding.tvSelfInitial.visibility = View.GONE
                        return
                    }
                } catch (_: Exception) {}
            }
        }
        binding.ivSelfAvatar.visibility = View.GONE
        binding.tvSelfInitial.visibility = View.VISIBLE
        binding.tvSelfInitial.text = self.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    }

    private fun openReceivedFile(path: String) {
        val file = File(path)
        if (!file.exists()) { Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show(); return }
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
        startActivity(Intent(this, FilePreviewActivity::class.java).apply {
            putExtra(FilePreviewActivity.EXTRA_FILE_PATH, file.absolutePath)
            putExtra(FilePreviewActivity.EXTRA_FILE_NAME, file.name)
            putExtra(FilePreviewActivity.EXTRA_MIME_TYPE, mime)
        })
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.room_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
        R.id.action_leave -> { showLeaveConfirmation(); true }
        else -> super.onOptionsItemSelected(item)
    }

    private fun showLeaveConfirmation() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Leave Room?")
            .setMessage("You'll be disconnected from the room.")
            .setPositiveButton("Leave") { _, _ ->
                ConnectionForegroundService.stop(this)
                viewModel.leaveRoom()
                finish()
            }
            .setNegativeButton("Stay", null).show()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() = showLeaveConfirmation()

    override fun onDestroy() {
        super.onDestroy()
        // If activity is destroyed without explicit leave (e.g. system kill), stop service
        if (isFinishing) ConnectionForegroundService.stop(this)
    }
}
