package com.breasyclick.auth

import com.breasyclick.BuildConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

class AuthRepository(private val store: SessionStore) {
    private val json = Json { ignoreUnknownKeys = true }

    private class HttpError(val code: Int, override val message: String) : IllegalStateException(message)

    fun currentSession(): AuthSession? = store.load()
    fun isLoggedIn(): Boolean = currentSession()?.isValid() == true

    fun signOutLocal() = store.clear()

    /** Acesso local apenas para builds DEBUG, sem backend. Nunca disponível em release. */
    fun signInDebugLocal(): Result<AuthSession> = runCatching {
        check(BuildConfig.DEBUG) { "Acesso de teste disponível apenas em DEBUG." }
        val session = AuthSession(
            accessToken = "debug-local-session",
            refreshToken = "",
            expiresAt = System.currentTimeMillis() / 1000L + 10L * 365 * 24 * 3600,
            user = AuthUser(id = "debug-local-user", email = "debug@localhost")
        )
        store.save(session)
        session
    }

    fun loginWithPassword(email: String, password: String): Result<AuthSession> = runCatching {
        requireConfigured()
        val body = buildJsonObject {
            put("email", JsonPrimitive(email))
            put("password", JsonPrimitive(password))
        }.toString()
        val res = post("/auth/v1/token?grant_type=password", body, auth = false)
        val session = parseSession(res).copy(user = parseUser(res) ?: fetchUser(parseToken(res)))
        store.save(session)
        session
    }

    fun signUpWithPassword(email: String, password: String): Result<AuthSession> = runCatching {
        requireConfigured()
        val body = buildJsonObject {
            put("email", JsonPrimitive(email))
            put("password", JsonPrimitive(password))
        }.toString()
        val res = post("/auth/v1/signup", body, auth = false)
        val root = json.parseToJsonElement(res).jsonObject
        val session = when {
            root.containsKey("access_token") -> parseSession(res)
            root["session"] != null -> parseSession(root["session"].toString())
            else -> AuthSession(user = parseUser(res))
        }
        if (session.isValid()) store.save(session)
        session
    }

    fun resetPassword(email: String): Result<Unit> = runCatching {
        requireConfigured()
        val body = buildJsonObject { put("email", JsonPrimitive(email)) }.toString()
        post("/auth/v1/recover", body, auth = false)
        Unit
    }

    fun refreshIfNeeded(): Result<AuthSession?> = runCatching {
        val session = store.load() ?: return@runCatching null
        if (!session.isExpired()) return@runCatching session
        if (session.refreshToken.isBlank()) { store.clear(); return@runCatching null }
        requireConfigured()
        val body = buildJsonObject { put("refresh_token", JsonPrimitive(session.refreshToken)) }.toString()
        val res = try {
            post("/auth/v1/token?grant_type=refresh_token", body, auth = false)
        } catch (e: HttpError) {
            if (e.code == 400 || e.code == 401) {
                store.clear()
                return@runCatching null
            }
            throw e
        }
        val refreshed = parseSession(res).let { it.copy(user = it.user ?: session.user ?: fetchUser(it.accessToken)) }
        store.save(refreshed)
        refreshed
    }

    fun handleOAuthCallback(uriFragmentOrQuery: String): Result<AuthSession> = runCatching {
        // Supabase returns tokens in URL fragment: #access_token=...&refresh_token=...&expires_at=...
        val params = parseParams(uriFragmentOrQuery)
        val access = params["access_token"] ?: error("access_token ausente")
        val refresh = params["refresh_token"].orEmpty()
        val expiresAt = params["expires_at"]?.toLongOrNull() ?: 0L
        val expiresIn = params["expires_in"]?.toLongOrNull() ?: 0L
        val user = fetchUser(access)
        val session = AuthSession(accessToken = access, refreshToken = refresh, expiresAt = expiresAt, expiresIn = expiresIn, user = user)
        store.save(session)
        session
    }

    fun googleOAuthUrl(): String {
        requireConfigured()
        val redirect = java.net.URLEncoder.encode(AuthConfig.redirectUri(), "UTF-8")
        return "${AuthConfig.supabaseUrl}/auth/v1/authorize?provider=google&redirect_to=$redirect"
    }

    fun logout(): Result<Unit> = runCatching {
        val session = store.load()
        if (session != null && AuthConfig.isConfigured()) {
            runCatching { post("/auth/v1/logout", "{}", auth = true, token = session.accessToken) }
        }
        store.clear()
    }

    /** Solicita exclusão de conta via Edge Function `/functions/v1/delete-account`. */
    fun requestAccountDeletion(): Result<Unit> = runCatching {
        requireConfigured()
        val session = store.load() ?: error("Usuário não autenticado.")
        post("/functions/v1/delete-account", "{}", auth = true, token = session.accessToken)
        store.clear()
    }

    private fun fetchUser(accessToken: String): AuthUser? = runCatching {
        val conn = open("/auth/v1/user", "GET", auth = true, token = accessToken)
        try {
            val res = read(conn)
            parseUser(res)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun parseSession(raw: String): AuthSession {
        val root = json.parseToJsonElement(raw).jsonObject
        val access = root["access_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val refresh = root["refresh_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val expiresAt = root["expires_at"]?.jsonPrimitive?.longOrNull ?: 0L
        val expiresIn = root["expires_in"]?.jsonPrimitive?.longOrNull ?: 0L
        val user = parseUser(raw)
        if (access.isBlank()) {
            val msg = root["error_description"]?.jsonPrimitive?.contentOrNull
                ?: root["msg"]?.jsonPrimitive?.contentOrNull
                ?: root["error"]?.jsonPrimitive?.contentOrNull
                ?: "Resposta de autenticação inválida"
            error(msg)
        }
        return AuthSession(accessToken = access, refreshToken = refresh, expiresAt = expiresAt, expiresIn = expiresIn, user = user)
    }

    private fun parseUser(raw: String): AuthUser? = runCatching {
        val root = json.parseToJsonElement(raw).jsonObject
        val userObj: JsonObject = root["user"]?.jsonObject ?: if (root.containsKey("id") && root.containsKey("email")) root else return null
        val id = userObj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val email = userObj["email"]?.jsonPrimitive?.contentOrNull
        AuthUser(id = id, email = email)
    }.getOrNull()

    private fun parseToken(raw: String): String = parseSession(raw).accessToken

    private fun post(path: String, body: String, auth: Boolean, token: String? = null): String {
        val conn = open(path, "POST", auth, token)
        try {
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            return read(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun open(path: String, method: String, auth: Boolean, token: String? = null): HttpURLConnection {
        val url = URL(AuthConfig.supabaseUrl + path)
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("apikey", AuthConfig.supabaseAnonKey)
            setRequestProperty("Content-Type", "application/json")
            val bearer = token ?: store.load()?.accessToken
            if (auth && !bearer.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $bearer")
            } else if (AuthConfig.supabaseAnonKey.startsWith("eyJ")) {
                // Compatibilidade apenas com anon keys JWT legadas.
                // Chaves sb_publishable_... não são JWT e devem ir somente em apikey.
                setRequestProperty("Authorization", "Bearer ${AuthConfig.supabaseAnonKey}")
            }
        }
    }

    private fun read(conn: HttpURLConnection): String {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
        if (code !in 200..299) {
            val msg = runCatching {
                val root = json.parseToJsonElement(text).jsonObject
                root["error_description"]?.jsonPrimitive?.contentOrNull
                    ?: root["msg"]?.jsonPrimitive?.contentOrNull
                    ?: root["message"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            throw HttpError(code, msg ?: "Erro de autenticação ($code)")
        }
        return text
    }

    private fun parseParams(raw: String): Map<String, String> {
        val s = raw.trim().removePrefix("#").removePrefix("?")
        if (s.isBlank()) return emptyMap()
        return s.split("&").mapNotNull {
            val idx = it.indexOf('=')
            if (idx <= 0) null else java.net.URLDecoder.decode(it.substring(0, idx), "UTF-8") to java.net.URLDecoder.decode(it.substring(idx + 1), "UTF-8")
        }.toMap()
    }

    private fun requireConfigured() {
        check(AuthConfig.isConfigured()) { "Autenticação não configurada (SUPABASE_URL / SUPABASE_ANON_KEY)." }
    }
}