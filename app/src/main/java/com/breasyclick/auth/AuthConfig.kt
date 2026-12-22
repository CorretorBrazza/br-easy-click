package com.breasyclick.auth

import com.breasyclick.BuildConfig

object AuthConfig {
    val supabaseUrl: String get() = BuildConfig.SUPABASE_URL.trimEnd('/')
    val supabaseAnonKey: String get() = BuildConfig.SUPABASE_ANON_KEY
    val redirectScheme: String get() = BuildConfig.AUTH_REDIRECT_SCHEME
    val redirectHost: String get() = BuildConfig.AUTH_REDIRECT_HOST

    fun isConfigured(): Boolean = supabaseUrl.isNotBlank() && supabaseAnonKey.isNotBlank()

    fun redirectUri(): String = "$redirectScheme://$redirectHost/callback"
}