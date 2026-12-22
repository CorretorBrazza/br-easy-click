package com.breasyclick.auth

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SessionStore(context: Context) {
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "breasyclick_auth_encrypted",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val key = "session"

    fun save(session: AuthSession?) {
        val e = prefs.edit()
        if (session == null) e.remove(key) else e.putString(key, json.encodeToString(session))
        e.apply()
    }

    fun load(): AuthSession? {
        val raw = prefs.getString(key, null) ?: return null
        return runCatching { json.decodeFromString<AuthSession>(raw) }.getOrNull()
    }

    fun clear() = save(null)
}