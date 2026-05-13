package com.sharewave.app.utils

import android.content.Context
import android.content.SharedPreferences

class PrefsManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("sharewave_prefs", Context.MODE_PRIVATE)

    var userName: String
        get() = prefs.getString(KEY_USER_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_USER_NAME, value).apply()

    var userId: String
        get() {
            var id = prefs.getString(KEY_USER_ID, null)
            if (id == null) {
                id = java.util.UUID.randomUUID().toString().take(8)
                prefs.edit().putString(KEY_USER_ID, id).apply()
            }
            return id
        }
        set(value) = prefs.edit().putString(KEY_USER_ID, value).apply()

    var lastRoomName: String
        get() = prefs.getString(KEY_LAST_ROOM, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_ROOM, value).apply()

    // Profile picture stored as absolute file path
    var profilePicturePath: String
        get() = prefs.getString(KEY_PROFILE_PIC, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PROFILE_PIC, value).apply()

    companion object {
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_LAST_ROOM = "last_room"
        private const val KEY_PROFILE_PIC = "profile_picture_path"
    }
}
