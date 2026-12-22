package com.breasyclick.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AuthUser(
    val id: String = "",
    val email: String? = null
)

@Serializable
data class AuthSession(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("expires_at") val expiresAt: Long = 0L,
    @SerialName("expires_in") val expiresIn: Long = 0L,
    val user: AuthUser? = null
) {
    fun isExpired(nowSec: Long = System.currentTimeMillis() / 1000L): Boolean =
        expiresAt > 0 && nowSec >= (expiresAt - 30)

    fun isValid(): Boolean = accessToken.isNotBlank()
}