package com.sharewave.app.activities

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.sharewave.app.R
import com.sharewave.app.ShareWaveApplication
import com.sharewave.app.databinding.ActivityQrScanBinding
import com.sharewave.app.network.RoomViewModel
import com.sharewave.app.utils.QRUtils

class QRScanActivity : AppCompatActivity() {

    private lateinit var binding: ActivityQrScanBinding
    private val viewModel: RoomViewModel by lazy { (application as ShareWaveApplication).getRoomViewModel() }
    private var scanned = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityQrScanBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Scan QR Code"

        binding.barcodeScanner.decodeContinuous(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult?) {
                if (scanned || result == null) return
                scanned = true
                val content = result.text ?: return
                val room = QRUtils.decodeRoomFromQR(content)
                if (room != null) {
                    viewModel.joinRoom(room)
                    finish()
                } else {
                    Toast.makeText(this@QRScanActivity, "Invalid QR code", Toast.LENGTH_SHORT).show()
                    scanned = false
                }
            }
        })

        viewModel.connectionStatus.observe(this) { status ->
            when (status) {
                RoomViewModel.ConnectionStatus.CONNECTED_CLIENT -> {
                    startActivity(Intent(this, RoomActivity::class.java))
                    finish()
                }
                RoomViewModel.ConnectionStatus.DISCONNECTED -> {
                    if (scanned) {
                        Toast.makeText(this, "Connection failed", Toast.LENGTH_SHORT).show()
                        scanned = false
                    }
                }
                else -> {}
            }
        }
    }

    override fun onResume() {
        super.onResume()
        binding.barcodeScanner.resume()
    }

    override fun onPause() {
        super.onPause()
        binding.barcodeScanner.pause()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
