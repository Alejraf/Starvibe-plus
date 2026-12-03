package sbs.cashplayapp.starvibe

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        private const val START_URL = "https://starvibe.cashplayapp.sbs/"
    }

    private lateinit var webView: WebView
    private var pendingWebPermission: PermissionRequest? = null

    private var pendingRoomId: String = ""
    private var pendingWsUrl: String = ""
    private var pendingToken: String = ""
    private var pendingGameName: String = ""
    private var pendingStreamTitle: String = ""
    private var micEnabled: Boolean = true

    private val runtimePermsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        pendingWebPermission?.let { req ->
            val camOk = grants[Manifest.permission.CAMERA] == true ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            val micOk = grants[Manifest.permission.RECORD_AUDIO] == true ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val allowed = mutableListOf<String>()
            if (camOk && req.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
                allowed.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
            }
            if (micOk && req.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                allowed.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
            }
            if (allowed.isNotEmpty()) req.grant(allowed.toTypedArray()) else req.deny()
            pendingWebPermission = null
        }
        evaluateJs("window.StarVibeOnNativeMediaReady && window.StarVibeOnNativeMediaReady();")
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, ScreenLiveService::class.java).apply {
                action = ScreenLiveService.ACTION_START
                putExtra(ScreenLiveService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenLiveService.EXTRA_RESULT_DATA, result.data)
                putExtra(ScreenLiveService.EXTRA_ROOM_ID, pendingRoomId)
                putExtra(ScreenLiveService.EXTRA_WS_URL, pendingWsUrl)
                putExtra(ScreenLiveService.EXTRA_TOKEN, pendingToken)
                putExtra(ScreenLiveService.EXTRA_GAME_NAME, pendingGameName)
                putExtra(ScreenLiveService.EXTRA_STREAM_TITLE, pendingStreamTitle)
                putExtra(ScreenLiveService.EXTRA_MIC_ENABLED, micEnabled)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        } else {
            evaluateJs("window.StarVibeOnNativeGameLiveState && window.StarVibeOnNativeGameLiveState('denied', 'Permiso cancelado');")
        }
    }

    private val serviceStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getStringExtra(ScreenLiveService.EXTRA_STATE) ?: return
            val detail = intent.getStringExtra(ScreenLiveService.EXTRA_DETAIL).orEmpty()
            val st = org.json.JSONObject.quote(state)
            val dt = org.json.JSONObject.quote(detail)
            evaluateJs("window.StarVibeOnNativeGameLiveState && window.StarVibeOnNativeGameLiveState($st, $dt);")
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
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        webView.addJavascriptInterface(StarVibeNativeBridge(), "StarVibeNative")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme ?: return false
                return if (scheme == "http" || scheme == "https") {
                    false
                } else {
                    try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                    true
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                request ?: return
                runOnUiThread {
                    val needed = mutableListOf<String>()
                    if (request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) &&
                        ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                    ) {
                        needed.add(Manifest.permission.CAMERA)
                    }
                    if (request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
                        ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                    ) {
                        needed.add(Manifest.permission.RECORD_AUDIO)
                    }
                    if (needed.isEmpty()) {
                        request.grant(request.resources)
                    } else {
                        pendingWebPermission = request
                        runtimePermsLauncher.launch(needed.toTypedArray())
                    }
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else moveTaskToBack(true)
            }
        })

        val filter = IntentFilter(ScreenLiveService.BROADCAST_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(serviceStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(serviceStateReceiver, filter)
        }

        requestBasicPermissionsOnStart()
        webView.loadUrl(START_URL)
    }

    private fun requestBasicPermissionsOnStart() {
        val perms = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            runtimePermsLauncher.launch(missing.toTypedArray())
        }
    }

    private fun evaluateJs(script: String) {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(script, null)
            }
        }
    }

    inner class StarVibeNativeBridge {

        @JavascriptInterface
        fun requestMediaPermissions() {
            runOnUiThread { requestBasicPermissionsOnStart() }
        }

        @JavascriptInterface
        fun setGameName(name: String) {
            pendingGameName = name
        }

        @JavascriptInterface
        fun setStreamTitle(title: String) {
            pendingStreamTitle = title
        }

        @JavascriptInterface
        fun setMicEnabled(enabled: Boolean) {
            micEnabled = enabled
            val intent = Intent(this@MainActivity, ScreenLiveService::class.java).apply {
                action = ScreenLiveService.ACTION_SET_MIC
                putExtra(ScreenLiveService.EXTRA_MIC_ENABLED, enabled)
            }
            try { startService(intent) } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun startGameLive(roomId: String, wsUrl: String, token: String) {
            pendingRoomId = roomId
            pendingWsUrl = wsUrl
            pendingToken = token
            runOnUiThread {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }

        @JavascriptInterface
        fun stopGameLive() {
            val intent = Intent(this@MainActivity, ScreenLiveService::class.java).apply {
                action = ScreenLiveService.ACTION_STOP
            }
            try { startService(intent) } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun onLiveChatEvent(text: String) {
            sendOverlayEvent("chat", text)
        }

        @JavascriptInterface
        fun onLiveGiftEvent(text: String) {
            sendOverlayEvent("gift", text)
        }

        @JavascriptInterface
        fun onLiveLikeEvent(text: String) {
            sendOverlayEvent("like", text)
        }

        private fun sendOverlayEvent(kind: String, text: String) {
            val intent = Intent(this@MainActivity, ScreenLiveService::class.java).apply {
                action = ScreenLiveService.ACTION_OVERLAY_EVENT
                putExtra(ScreenLiveService.EXTRA_EVENT_KIND, kind)
                putExtra(ScreenLiveService.EXTRA_EVENT_TEXT, text)
            }
            try { startService(intent) } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(serviceStateReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }
}
