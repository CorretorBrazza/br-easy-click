package com.breasyclick.auth

import android.content.Context
import com.breasyclick.BuildConfig
import com.breasyclick.data.PrefsStore
import com.breasyclick.model.Plan
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import timber.log.Timber
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Entitlement por conta (cache local + leitura opcional do backend).
 * Play Billing concede PRO; PLUS vem do backend/entitlement da conta.
 * Em builds DEBUG existe override de teste para validar o fluxo Plus.
 */
class EntitlementStore(
    context: Context,
    private val prefsStore: PrefsStore,
    private val sessionStore: SessionStore
) {
    private val prefs = context.getSharedPreferences("breasyclick_entitlement", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Serializable
    data class CachedEntitlement(
        val userId: String = "",
        val plan: Plan = Plan.FREE,
        val expiresAt: Long = 0L,
        val updatedAt: Long = 0L
    )

    fun cached(userId: String): CachedEntitlement? {
        if (userId.isBlank()) return null
        val raw = prefs.getString("ent_$userId", null) ?: return null
        return runCatching { json.decodeFromString<CachedEntitlement>(raw) }.getOrNull()
    }

    /** Plano efetivo considerando debug, Play/local Pro e entitlement de conta. */
    fun effectivePlan(userId: String, localPro: Boolean): Plan {
        if (BuildConfig.DEBUG && prefsStore.isDebugPlus()) return Plan.PLUS
        val ent = cached(userId)
        val activeEntPlan = if (ent != null && (ent.expiresAt <= 0L || ent.expiresAt > System.currentTimeMillis())) {
            ent.plan
        } else {
            Plan.FREE
        }
        if (activeEntPlan == Plan.PLUS) return Plan.PLUS
        if (BuildConfig.DEBUG && prefsStore.isDebugPaid() || localPro) return Plan.PRO
        return activeEntPlan
    }

    /** Atualiza o cache a partir do backend; falha de rede mantém o cache (offline OK). */
    fun refresh(): Result<CachedEntitlement?> = runCatching {
        val session = sessionStore.load() ?: return@runCatching null
        val userId = session.user?.id ?: return@runCatching cached("")
        if (!AuthConfig.isConfigured() || session.accessToken.isBlank()) return@runCatching cached(userId)
        val url = "${AuthConfig.supabaseUrl}/rest/v1/entitlements?select=plan,expires_at&user_id=eq.$userId&limit=1"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("apikey", AuthConfig.supabaseAnonKey)
            setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            setRequestProperty("Accept", "application/json")
        }
        val code: Int
        val text: String
        try {
            code = conn.responseCode
            text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
        } finally {
            conn.disconnect()
        }
        if (code !in 200..299) {
            Timber.w("Entitlement refresh falhou (%s): %s", code, text)
            return@runCatching cached(userId)
        }
        val row = json.parseToJsonElement(text).jsonArray.firstOrNull()?.jsonObject ?: return@runCatching cached(userId)
        val planName = row["plan"]?.jsonPrimitive?.contentOrNull?.uppercase()
        val plan = when (planName) {
            "PLUS" -> Plan.PLUS
            "PRO" -> Plan.PRO
            else -> Plan.FREE
        }
        val expiresRaw = row["expires_at"]?.jsonPrimitive
        val expiresAtMs = parseExpiresAt(expiresRaw?.contentOrNull, expiresRaw?.longOrNull)
        val ent = CachedEntitlement(
            userId = userId,
            plan = plan,
            expiresAt = expiresAtMs,
            updatedAt = System.currentTimeMillis()
        )
        prefs.edit().putString("ent_$userId", json.encodeToString(ent)).apply()
        ent
    }

    private fun parseExpiresAt(raw: String?, asLong: Long?): Long {
        if (asLong != null && asLong > 0L) {
            // Normaliza epoch em segundos para milissegundos.
            return if (asLong < 100_000_000_000L) asLong * 1000L else asLong
        }
        if (raw.isNullOrBlank()) return 0L
        return runCatching { java.time.Instant.parse(raw).toEpochMilli() }
            .recoverCatching { java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
            .getOrDefault(0L)
    }
}
