package com.sharewave.app.activities

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.sharewave.app.R
import com.sharewave.app.ShareWaveApplication
import com.sharewave.app.databinding.ActivityMainBinding
import com.sharewave.app.network.RoomViewModel
import com.sharewave.app.utils.PrefsManager

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: RoomViewModel by lazy { (application as ShareWaveApplication).getRoomViewModel() }
    private lateinit var prefs: PrefsManager

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.values.all { it }
        if (!allGranted) {
            Toast.makeText(this, "Some permissions denied. App may not work fully.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PrefsManager(this)
        requestRequiredPermissions()
        setupUI()
        checkAndAskName()
    }

    private fun setupUI() {
        binding.btnCreateRoom.setOnClickListener { showCreateRoomDialog() }
        binding.btnJoinRoom.setOnClickListener { showJoinRoomOptions() }
        binding.btnEditName.setOnClickListener { showEditNameDialog() }

        // Populate how-it-works steps
        populateHowItWorksSteps()

        viewModel.connectionStatus.observe(this) { status ->
            when (status) {
                RoomViewModel.ConnectionStatus.CONNECTED_HOST,
                RoomViewModel.ConnectionStatus.CONNECTED_CLIENT -> {
                    navigateToRoom()
                }
                else -> {}
            }
        }

        viewModel.snackbarMessage.observe(this) { msg ->
            if (!msg.isNullOrEmpty()) {
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }

        updateNameDisplay()
    }

    private fun updateNameDisplay() {
        val name = prefs.userName.ifEmpty { "Set your name" }
        binding.tvYourName.text = name
        binding.tvDeviceInfo.text = "ID: ${prefs.userId.take(8)}"
    }

    private fun checkAndAskName() {
        if (prefs.userName.isEmpty()) {
            showEditNameDialog()
        }
    }

    private fun showEditNameDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_input, null)
        val editText = view.findViewById<TextInputEditText>(R.id.etInput)
        editText.setText(prefs.userName)
        editText.hint = "Your display name"

        MaterialAlertDialogBuilder(this)
            .setTitle("Your Name")
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                val name = editText.text?.toString()?.trim() ?: ""
                if (name.isNotEmpty()) {
                    viewModel.updateSelfName(name)
                    updateNameDisplay()
                } else {
                    Toast.makeText(this, "Name cannot be empty", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCreateRoomDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_input, null)
        val editText = view.findViewById<TextInputEditText>(R.id.etInput)
        editText.setText(prefs.lastRoomName.ifEmpty { "Room ${(100..999).random()}" })
        editText.hint = "Room name"

        MaterialAlertDialogBuilder(this)
            .setTitle("Create Room")
            .setView(view)
            .setPositiveButton("Create") { _, _ ->
                val name = editText.text?.toString()?.trim() ?: ""
                if (name.isNotEmpty()) {
                    if (prefs.userName.isEmpty()) {
                        Toast.makeText(this, "Please set your name first", Toast.LENGTH_SHORT).show()
                        showEditNameDialog()
                        return@setPositiveButton
                    }
                    runOnUiThread {
                        viewModel.createRoom(name)
                    }
                } else {
                    Toast.makeText(this, "Room name cannot be empty", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showJoinRoomOptions() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Join Room")
            .setItems(arrayOf("Scan QR Code", "Enter IP Manually")) { _, which ->
                if (prefs.userName.isEmpty()) {
                    Toast.makeText(this, "Please set your name first", Toast.LENGTH_SHORT).show()
                    showEditNameDialog()
                    return@setItems
                }
                when (which) {
                    0 -> startActivity(Intent(this, QRScanActivity::class.java))
                    1 -> showManualJoinDialog()
                }
            }
            .show()
    }

    private fun showManualJoinDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_manual_join, null)
        val etIp = view.findViewById<TextInputEditText>(R.id.etIpAddress)
        val etPort = view.findViewById<TextInputEditText>(R.id.etPort)

        MaterialAlertDialogBuilder(this)
            .setTitle("Join Room Manually")
            .setView(view)
            .setPositiveButton("Join") { _, _ ->
                val ip = etIp.text?.toString()?.trim() ?: ""
                val portStr = etPort.text?.toString()?.trim() ?: ""
                if (ip.isNotEmpty() && portStr.isNotEmpty()) {
                    val port = portStr.toIntOrNull()
                    if (port == null || port !in 1..65535) {
                        Toast.makeText(this, "Invalid port", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    val room = com.sharewave.app.models.Room(
                        id = java.util.UUID.randomUUID().toString(),
                        name = "Remote Room",
                        hostIp = ip,
                        port = port
                    )
                    viewModel.joinRoom(room)
                } else {
                    Toast.makeText(this, "Please fill in all fields", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun populateHowItWorksSteps() {
        val steps = listOf(
            Pair("1", "One device creates a room"),
            Pair("2", "Others scan the QR code or enter IP"),
            Pair("3", "Share files instantly — no internet!")
        )
        val stepViews = listOf(binding.step1, binding.step2, binding.step3)
        steps.forEachIndexed { i, (num, text) ->
            stepViews[i].tvStepNumber.text = num.toString()
            stepViews[i].tvStepText.text = text
        }
        // Update avatar initial when name changes
        val initial = prefs.userName.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        binding.root.findViewById<android.widget.TextView>(R.id.tvAvatarInitial)?.text = initial
    }

    private fun navigateToRoom() {
        val intent = Intent(this, RoomActivity::class.java)
        startActivity(intent)
    }

    private fun requestRequiredPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.READ_MEDIA_IMAGES)
            permissions.add(Manifest.permission.READ_MEDIA_VIDEO)
            permissions.add(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            permissions.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }

        val toRequest = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (toRequest.isNotEmpty()) {
            permissionLauncher.launch(toRequest.toTypedArray())
        }
    }
}
