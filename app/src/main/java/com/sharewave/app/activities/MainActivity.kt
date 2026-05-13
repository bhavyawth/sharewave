package com.sharewave.app.activities

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.sharewave.app.R
import com.sharewave.app.ShareWaveApplication
import com.sharewave.app.adapters.RoomAdapter
import com.sharewave.app.databinding.ActivityMainBinding
import com.sharewave.app.models.Room
import com.sharewave.app.network.RoomViewModel
import com.sharewave.app.utils.NetworkUtils
import com.sharewave.app.utils.PrefsManager
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: RoomViewModel by lazy { (application as ShareWaveApplication).getRoomViewModel() }
    private lateinit var prefs: PrefsManager
    private lateinit var roomAdapter: RoomAdapter

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* proceed regardless */ }

    private val profilePicPicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> uri?.let { saveProfilePicture(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = PrefsManager(this)
        requestRequiredPermissions()
        setupUI()
        setupNearbyRooms()
        if (prefs.userName.isEmpty()) showEditNameDialog()
    }

    override fun onResume() {
        super.onResume()
        loadSelfAvatar()
        updateNameDisplay()
        viewModel.discoveryService.startDiscovery()
    }

    override fun onPause() {
        super.onPause()
        viewModel.discoveryService.stopDiscovery()
    }

    private fun loadSelfAvatar() {
        val path = prefs.profilePicturePath
        if (path.isNotEmpty()) {
            val file = File(path)
            if (file.exists()) {
                try {
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null) {
                        binding.ivMainAvatar.setImageBitmap(bmp)
                        binding.ivMainAvatar.visibility = View.VISIBLE
                        binding.tvAvatarInitial.visibility = View.GONE
                        return
                    }
                } catch (_: Exception) {}
            }
        }
        binding.ivMainAvatar.visibility = View.GONE
        binding.tvAvatarInitial.visibility = View.VISIBLE
        binding.tvAvatarInitial.text = prefs.userName.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    }

    private fun setupNearbyRooms() {
        roomAdapter = RoomAdapter { room ->
            if (prefs.userName.isEmpty()) { showEditNameDialog(); return@RoomAdapter }
            viewModel.joinRoom(room)
        }
        binding.rvNearbyRooms.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = roomAdapter
        }
        lifecycleScope.launch {
            viewModel.discoveryService.discoveredRooms.collect { rooms ->
                runOnUiThread {
                    val reachable = rooms.filter { it.isReachable }
                    binding.layoutNearbyRooms.visibility = if (reachable.isEmpty()) View.GONE else View.VISIBLE
                    if (reachable.isNotEmpty()) {
                        binding.tvNoNearbyRooms.visibility = View.GONE
                        roomAdapter.submitList(reachable)
                    }
                    binding.pbDiscovery.visibility = View.GONE
                }
            }
        }
    }

    private fun setupUI() {
        binding.btnCreateRoom.setOnClickListener { showCreateRoomDialog() }
        binding.btnJoinRoom.setOnClickListener { showJoinRoomOptions() }
        binding.btnEditName.setOnClickListener { showEditNameDialog() }

        // Avatar tap → profile options (name + photo)
        binding.cardAvatarTap.setOnClickListener { showProfileOptions() }

        populateHowItWorksSteps()

        viewModel.connectionStatus.observe(this) { status ->
            when (status) {
                RoomViewModel.ConnectionStatus.CONNECTED_HOST,
                RoomViewModel.ConnectionStatus.CONNECTED_CLIENT -> navigateToRoom()
                else -> {}
            }
        }

        viewModel.snackbarMessage.observe(this) { msg ->
            if (!msg.isNullOrEmpty()) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        updateNameDisplay()
    }

    private fun updateNameDisplay() {
        binding.tvYourName.text = prefs.userName.ifEmpty { "Tap to set name" }
        val ip = NetworkUtils.getLocalIpAddress(this)
        binding.tvDeviceInfo.text = "IP: $ip"
    }

    private fun showProfileOptions() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Your Profile")
            .setItems(arrayOf("Change Name", "Change Photo", "Remove Photo")) { _, which ->
                when (which) {
                    0 -> showEditNameDialog()
                    1 -> profilePicPicker.launch("image/*")
                    2 -> {
                        viewModel.updateProfilePicture("")
                        prefs.profilePicturePath = ""
                        loadSelfAvatar()
                    }
                }
            }.show()
    }

    private fun saveProfilePicture(uri: android.net.Uri) {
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
            prefs.profilePicturePath = file.absolutePath
            loadSelfAvatar()
            Toast.makeText(this, "Photo updated!", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to save photo", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showEditNameDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_input, null)
        val et = view.findViewById<TextInputEditText>(R.id.etInput)
        et.setText(prefs.userName)
        et.hint = "Your display name"
        MaterialAlertDialogBuilder(this)
            .setTitle("Your Name")
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                val name = et.text?.toString()?.trim() ?: ""
                if (name.isNotEmpty()) {
                    viewModel.updateSelfName(name)
                    updateNameDisplay()
                    loadSelfAvatar()
                } else Toast.makeText(this, "Name can't be empty", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showCreateRoomDialog() {
        if (prefs.userName.isEmpty()) { showEditNameDialog(); return }
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_input, null)
        val et = view.findViewById<TextInputEditText>(R.id.etInput)
        et.setText(prefs.lastRoomName.ifEmpty { "Room ${(100..999).random()}" })
        et.hint = "Room name"
        MaterialAlertDialogBuilder(this)
            .setTitle("Create Room")
            .setView(view)
            .setPositiveButton("Create") { _, _ ->
                val name = et.text?.toString()?.trim() ?: ""
                if (name.isNotEmpty()) viewModel.createRoom(name)
                else Toast.makeText(this, "Room name can't be empty", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showJoinRoomOptions() {
        if (prefs.userName.isEmpty()) { showEditNameDialog(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("Join Room")
            .setItems(arrayOf("Scan QR Code", "Enter IP Manually")) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, QRScanActivity::class.java))
                    1 -> showManualJoinDialog()
                }
            }.show()
    }

    private fun showManualJoinDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_manual_join, null)
        val etIp = view.findViewById<TextInputEditText>(R.id.etIpAddress)
        val etPort = view.findViewById<TextInputEditText>(R.id.etPort)
        MaterialAlertDialogBuilder(this)
            .setTitle("Join Room")
            .setView(view)
            .setPositiveButton("Join") { _, _ ->
                val ip = etIp.text?.toString()?.trim() ?: ""
                val port = etPort.text?.toString()?.trim()?.toIntOrNull()
                if (ip.isNotEmpty() && port != null && port in 1..65535) {
                    viewModel.joinRoom(Room(
                        id = java.util.UUID.randomUUID().toString(),
                        name = "Remote Room", hostIp = ip, port = port
                    ))
                } else Toast.makeText(this, "Invalid IP or port", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun populateHowItWorksSteps() {
        listOf(
            Triple(binding.step1, "1", "One device creates a room"),
            Triple(binding.step2, "2", "Others scan the QR or enter IP"),
            Triple(binding.step3, "3", "Share files — no internet needed")
        ).forEach { (v, n, t) ->
            v.tvStepNumber.text = n
            v.tvStepText.text = t
        }
    }

    private fun navigateToRoom() {
        startActivity(Intent(this, RoomActivity::class.java))
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.VIBRATE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms += listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.POST_NOTIFICATIONS
            )
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P)
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        val needed = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
    }
}
