package com.breasyclick.auth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.contentOrNull
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

class AuthRepository(private val store: SessionStore) {
    private val json = Json { ignoreUnknownKeys = true }

    fun currentSession(): AuthSession? = store.load()
    fun isLoggedIn(): Boolean = currentSession()?.isValid() == true

    fun signOutLocal() = store.clear()

    fun loginWithPassword(email: String, password: String): Result<AuthSession> = runCatching {
        requireConfigured()
        val body = """{"email":${q(email)},"password":${q(password)}}"""
        val res = post("/auth/v1/token?grant_type=password", body, auth = false)
        val session = parseSession(res).copy(user = parseUser(res) ?: fetchUser(parseToken(res)))
        store.save(session)
        session
    }

    fun signUpWithPassword(email: String, password: String): Result<AuthSession> = runCatching {
        requireConfigured()
        val body = """{"email":${q(email)},"password":${q(password)}}"""
        val res = post("/auth/v1/signup", body, auth = false)
        val root = json.parseToJsonElement(res).jsonObject
        val session = root["session"]?.let { parseSession(it.toString()) }
            ?: AuthSession(user = parseUser(res))
        if (session.isValid()) store.save(session)
        session
    }

    fun resetPassword(email: String): Result<Unit> = runCatching {
        requireConfigured()
        post("/auth/v1/recover", """{"email":${q(email)}}""", auth = false)
        Unit
    }

    fun refreshIfNeeded(): Result<AuthSession?> = runCatching {
        val session = store.load() ?: return@runCatching null
        if (!session.isExpired()) return@runCatching session
        if (session.refreshToken.isBlank()) { store.clear(); return@runCatching null }
        requireConfigured()
        val body = """{"refresh_token":${q(session.refreshToken)}}"""
        val res = post("/auth/v1/token?grant_type=refresh_token", body, auth = false)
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

    private fun fetchUser(accessToken: String): AuthUser? = runCatching {
        val conn = open("/auth/v1/user", "GET", auth = true, token = accessToken)
        val res = read(conn)
        parseUser(res)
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
        conn.doOutput = true
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return read(conn)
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
            if (auth && !bearer.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $bearer")
            else setRequestProperty("Authorization", "Bearer ${AuthConfig.supabaseAnonKey}")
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
            error(msg ?: "Erro de autenticação ($code)")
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

    private fun q(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}