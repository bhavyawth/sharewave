package com.sharewave.app

import android.app.Application
import com.sharewave.app.network.RoomViewModel

class ShareWaveApplication : Application() {

    companion object {
        lateinit var instance: ShareWaveApplication
            private set
    }

    private lateinit var _roomViewModel: RoomViewModel

    override fun onCreate() {
        super.onCreate()
        instance = this
        _roomViewModel = RoomViewModel(this)
    }

    fun getRoomViewModel(): RoomViewModel = _roomViewModel
}
