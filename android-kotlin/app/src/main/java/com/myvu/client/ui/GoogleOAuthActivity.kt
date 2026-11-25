package com.myvu.client.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.myvu.client.core.GoogleDriveSyncHelper
import com.myvu.client.ui.components.MyvuTopBar
import com.myvu.client.ui.theme.MyvuTheme
import kotlinx.coroutines.launch

/**
 * In-App Web OAuth flow for Google Drive:
 * Handles sign-in without requiring pre-registered Play Services SHA-1 certificates.
 */
class GoogleOAuthActivity : AppCompatActivity() {

    private var loading by mutableStateOf(true)
    private var exchangingToken by mutableStateOf(false)
    private var statusText by mutableStateOf("Cargando acceso seguro de Google...")

    companion object {
        const val EXTRA_CLIENT_ID = "extra_client_id"
        const val EXTRA_CLIENT_SECRET = "extra_client_secret"
        const val REDIRECT_URI = "http://localhost/oauth2callback"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val clientId = intent.getStringExtra(EXTRA_CLIENT_ID) ?: GoogleDriveSyncHelper.getClientId(this)
        val clientSecret = intent.getStringExtra(EXTRA_CLIENT_SECRET) ?: GoogleDriveSyncHelper.getClientSecret(this)

        if (clientId.isBlank()) {
            Toast.makeText(this, "Ingresa primero tu Client ID de Google Cloud o Token en Ajustes", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val authUrl = GoogleDriveSyncHelper.buildAuthUrl(clientId, REDIRECT_URI)

        setContent {
            MyvuTheme {
                Scaffold(
                    topBar = {
                        MyvuTopBar(
                            title = "Conectar Google Drive",
                            subtitle = if (exchangingToken) "Intercambiando credenciales" else "Autorización segura",
                            onBack = { finish() }
                        )
                    }
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                        if (loading || exchangingToken) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        if (exchangingToken) {
                            Box(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        } else {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                        settings.javaScriptEnabled = true
                                        settings.domStorageEnabled = true
                                        settings.userAgentString =
                                            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                                        webViewClient = object : WebViewClient() {
                                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                                super.onPageStarted(view, url, favicon)
                                                loading = true
                                                if (url != null && url.startsWith(REDIRECT_URI)) {
                                                    view?.stopLoading()
                                                    handleRedirect(url, clientId, clientSecret)
                                                }
                                            }

                                            override fun onPageFinished(view: WebView?, url: String?) {
                                                super.onPageFinished(view, url)
                                                loading = false
                                            }

                                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                                val url = request?.url?.toString() ?: return false
                                                if (url.startsWith(REDIRECT_URI)) {
                                                    handleRedirect(url, clientId, clientSecret)
                                                    return true
                                                }
                                                return false
                                            }
                                        }
                                        loadUrl(authUrl)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    private fun handleRedirect(url: String, clientId: String, clientSecret: String) {
        val uri = Uri.parse(url)
        val code = uri.getQueryParameter("code")
        val error = uri.getQueryParameter("error")

        if (error != null) {
            Toast.makeText(this, "Autorización cancelada o fallida: $error", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        if (code != null) {
            exchangingToken = true
            loading = true
            statusText = "Conectando con Google Drive y obteniendo credenciales..."

            lifecycleScope.launch {
                val success = GoogleDriveSyncHelper.exchangeAuthCodeForTokens(
                    context = this@GoogleOAuthActivity,
                    authCode = code,
                    clientId = clientId,
                    clientSecret = clientSecret,
                    redirectUri = REDIRECT_URI
                )
                loading = false
                if (success) {
                    Toast.makeText(this@GoogleOAuthActivity, "¡Google Drive vinculado exitosamente!", Toast.LENGTH_SHORT).show()
                    setResult(Activity.RESULT_OK)
                    finish()
                } else {
                    statusText = "Error al intercambiar credenciales con Google."
                    Toast.makeText(this@GoogleOAuthActivity, "Error al autenticar con Google", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
