package com.breasyclick.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.breasyclick.App
import com.breasyclick.BuildConfig
import com.breasyclick.R
import com.breasyclick.auth.AuthConfig
import com.breasyclick.auth.AuthSession
import com.breasyclick.util.applySystemBarInsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {

    private val container get() = (application as App).container
    private val auth get() = container.authRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        applySystemBarInsets(findViewById(R.id.loginRoot))

        if (auth.isLoggedIn()) {
            goMain(); return
        }

        val email = findViewById<EditText>(R.id.inputEmail)
        val pass = findViewById<EditText>(R.id.inputPassword)
        val status = findViewById<TextView>(R.id.txtAuthStatus)
        val hint = findViewById<TextView>(R.id.txtAuthHint)

        hint.text = if (AuthConfig.isConfigured()) {
            "Sua sessão permanece ativa neste dispositivo."
        } else {
            "Login online indisponível nesta versão."
        }

        // DEBUG button (visible only in debug builds)
        findViewById<Button>(R.id.btnDebugDemo).visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE
        findViewById<Button>(R.id.btnDebugDemo).setOnClickListener {
            runAuth(status, "Entrando em modo teste (DEBUG)...") {
                auth.signInDebugLocal().map { "Entrando..." }
            }
        }

        findViewById<Button>(R.id.btnLogin).setOnClickListener {
            val e = email.text.toString().trim()
            val p = pass.text.toString()
            if (e.isBlank() || p.isBlank()) { toast("Informe e-mail e senha."); return@setOnClickListener }
            runAuth(status, "Entrando...") {
                auth.loginWithPassword(e, p).map { "Entrando..." }
            }
        }

        findViewById<Button>(R.id.btnSignUp).setOnClickListener {
            val e = email.text.toString().trim()
            val p = pass.text.toString()
            if (e.isBlank() || p.isBlank()) { toast("Informe e-mail e senha."); return@setOnClickListener }
            if (p.length < 6) { toast("A senha precisa ter pelo menos 6 caracteres."); return@setOnClickListener }
            runAuth(status, "Criando conta...") {
                auth.signUpWithPassword(e, p).map { session: AuthSession ->
                    if (session.isValid()) "Criando conta..."
                    else "Conta criada! Verifique seu e-mail para confirmar antes de entrar."
                }
            }
        }

        findViewById<Button>(R.id.btnForgotPassword).setOnClickListener {
            val e = email.text.toString().trim()
            if (e.isBlank()) { toast("Informe seu e-mail primeiro."); return@setOnClickListener }
            status.text = "Enviando link de recuperação..."
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) { auth.resetPassword(e) }
                status.text = result.fold(
                    onSuccess = { "Link de recuperação enviado para $e." },
                    onFailure = { "Erro: ${it.message}" }
                )
            }
        }

        findViewById<Button>(R.id.btnGoogle).setOnClickListener {
            if (!AuthConfig.isConfigured()) { toast("Configure o Supabase primeiro."); return@setOnClickListener }
            runCatching {
                val url = auth.googleOAuthUrl()
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }.onFailure { toast("Falha ao abrir Google: ${it.message}") }
        }

        handleCallbackIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleCallbackIntent(intent)
    }

    private fun handleCallbackIntent(intent: Intent?) {
        val data = intent?.data ?: return
        val expected = "${AuthConfig.redirectScheme}://${AuthConfig.redirectHost}"
        if (!data.toString().startsWith(expected)) return
        val payload = data.fragment ?: data.query ?: return
        val status = findViewById<TextView>(R.id.txtAuthStatus)
        runAuth(status, "Concluindo login com Google...") {
            auth.handleOAuthCallback(payload).map { "Concluindo login..." }
        }
    }

    private fun runAuth(status: TextView, loading: String, block: () -> Result<String>) {
        status.text = loading
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { block() }
            result.onSuccess { message ->
                status.text = message
                if (auth.isLoggedIn()) {
                    withContext(Dispatchers.IO) { container.entitlementStore.refresh() }
                    container.refreshPlan()
                    goMain()
                } else {
                    toast(message)
                }
            }.onFailure {
                val errMsg = "Erro: ${it.message}"
                status.text = errMsg
                toast(errMsg)
            }
        }
    }

    private fun goMain() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
