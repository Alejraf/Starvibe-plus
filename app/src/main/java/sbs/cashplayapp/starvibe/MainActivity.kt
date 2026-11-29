package sbs.cashplayapp.starvibe

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    private val appUrl = "https://starvibe.cashplayapp.sbs"

    private var pendingRoomId: String = ""
    private var pendingWsUrl: String = ""
    private var pendingToken: String = ""
    private var pendingGameName: String = ""
    private var micEnabled: Boolean = true
    private var screenServiceRunning: Boolean = false

    private val mediaPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            webView.evaluateJavascript(
                "if (window.StarVibeOnNativeMediaReady) window.StarVibeOnNativeMediaReady();",
                null
            )
        }

    private val runtimePermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            launchScreenCapturePrompt()
        }

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                try {
                    val serviceIntent = Intent(this, ScreenLiveService::class.java).apply {
                        action = ScreenLiveService.ACTION_START
                        putExtra(ScreenLiveService.EXTRA_RESULT_CODE, result.resultCode)
                        putExtra(ScreenLiveService.EXTRA_DATA_INTENT, result.data)
                        putExtra(ScreenLiveService.EXTRA_ROOM_ID, pendingRoomId)
                        putExtra(ScreenLiveService.EXTRA_WS_URL, pendingWsUrl)
                        putExtra(ScreenLiveService.EXTRA_TOKEN, pendingToken)
                        putExtra(ScreenLiveService.EXTRA_GAME_NAME, pendingGameName)
                        putExtra(ScreenLiveService.EXTRA_MIC_ENABLED, micEnabled)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(serviceIntent)
                    } else {
                        startService(serviceIntent)
                    }
                    screenServiceRunning = true
                    Toast.makeText(
                        this,
                        "Transmisión de juego activa. Abre tu juego.",
                        Toast.LENGTH_SHORT
                    ).show()
                } catch (e: Exception) {
                    screenServiceRunning = false
                    Toast.makeText(
                        this,
                        "No se pudo iniciar la captura de pantalla: ${e.message ?: "error"}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                screenServiceRunning = false
                Toast.makeText(
                    this,
                    "Permiso de captura de pantalla cancelado.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = "$userAgentString StarVibeAndroid/1.0"
        }

        webView.addJavascriptInterface(StarVibeNativeBridge(), "StarVibeNative")

        webView.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    Toast.makeText(
                        this@MainActivity,
                        "Sin conexión con el servidor (${error?.description ?: "error de red"})",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    try {
                        request.grant(request.resources)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        webView.loadUrl(appUrl)
    }

    private fun ensureCameraAndMicPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (needed.isNotEmpty()) {
            mediaPermissionsLauncher.launch(needed.toTypedArray())
        }
    }

    private fun prepareAndRequestScreenLive(roomId: String, wsUrl: String, token: String) {
        pendingRoomId = roomId
        pendingWsUrl = wsUrl
        pendingToken = token

        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isNotEmpty()) {
            runtimePermissionsLauncher.launch(needed.toTypedArray())
        } else {
            launchScreenCapturePrompt()
        }
    }

    private fun launchScreenCapturePrompt() {
        try {
            val projectionManager =
                getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Captura de pantalla no disponible: ${e.message ?: "error"}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun sendStopScreenService() {
        if (!screenServiceRunning) return
        screenServiceRunning = false
        try {
            val stopIntent = Intent(this, ScreenLiveService::class.java).apply {
                action = ScreenLiveService.ACTION_STOP
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(stopIntent)
            } else {
                startService(stopIntent)
            }
        } catch (_: Exception) {
        }
    }

    inner class StarVibeNativeBridge {
        @JavascriptInterface
        fun isNativeApp(): Boolean = true

        @JavascriptInterface
        fun getBackendUrl(): String = appUrl

        @JavascriptInterface
        fun requestMediaPermissions() {
            runOnUiThread {
                ensureCameraAndMicPermissions()
            }
        }

        @JavascriptInterface
        fun reloadApp() {
            runOnUiThread {
                webView.loadUrl(appUrl)
            }
        }

        @JavascriptInterface
        fun startGameLive(roomId: String, wsUrl: String, token: String) {
            runOnUiThread {
                prepareAndRequestScreenLive(roomId, wsUrl, token)
            }
        }

        @JavascriptInterface
        fun setGameName(gameName: String) {
            pendingGameName = gameName.trim().take(40)
        }

        @JavascriptInterface
        fun setMicEnabled(enabled: Boolean) {
            micEnabled = enabled
            if (!screenServiceRunning) return
            try {
                val intent = Intent(this@MainActivity, ScreenLiveService::class.java).apply {
                    action = ScreenLiveService.ACTION_TOGGLE_MIC
                    putExtra(ScreenLiveService.EXTRA_MIC_ENABLED, enabled)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun stopGameLive() {
            runOnUiThread {
                sendStopScreenService()
                Toast.makeText(
                    this@MainActivity,
                    "Live de juego detenido.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
