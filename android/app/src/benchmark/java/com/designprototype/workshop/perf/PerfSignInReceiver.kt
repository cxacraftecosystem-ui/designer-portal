package com.designprototype.workshop.perf

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.designprototype.workshop.data.TokenStore
import com.designprototype.workshop.data.UserDto
import kotlinx.serialization.json.Json

class PerfSignInReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = TokenStore(context.applicationContext)
        val token = intent.getStringExtra("token")
        val user = intent.getStringExtra("user")
        if (token.isNullOrBlank() || user.isNullOrBlank()) {
            store.clear()
            resultCode = 2
            return
        }
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        store.setToken(token)
        store.setUser(json.decodeFromString(UserDto.serializer(), user))
        context.getSharedPreferences("fieldrepo_prefs", Context.MODE_PRIVATE).edit().putBoolean("walkthrough_seen", true).apply()
        resultCode = 1
    }
}
