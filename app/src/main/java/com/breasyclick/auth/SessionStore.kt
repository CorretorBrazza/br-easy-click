package com.breasyclick.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber

class SessionStore(context: Context) {
    private val prefsName = "breasyclick_auth_encrypted"
    private val prefs: SharedPreferences = createEncryptedPrefs(context, prefsName)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val key = "session"

    private fun createEncryptedPrefs(context: Context, name: String): SharedPreferences {
        fun build(): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                name,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
        return runCatching { build() }.getOrElse { err ->
            Timber.e(err, "EncryptedSharedPreferences corrompido; recriando")
            runCatching { context.deleteSharedPreferences(name) }
            runCatching { build() }.getOrElse {
                context.getSharedPreferences(name + "_fallback", Context.MODE_PRIVATE)
            }
        }
    }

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