package sbs.cashplayapp.starvibe

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import io.livekit.android.LiveKit
import io.livekit.android.room.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ScreenLiveService : Service() {

    companion object {
        const val ACTION_START = "sbs.cashplayapp.starvibe.ACTION_START_SCREEN_LIVE"
        const val ACTION_STOP = "sbs.cashplayapp.starvibe.ACTION_STOP_SCREEN_LIVE"
        const val ACTION_OVERLAY_EVENT = "sbs.cashplayapp.starvibe.ACTION_OVERLAY_EVENT"
        const val ACTION_SET_MIC = "sbs.cashplayapp.starvibe.ACTION_SET_MIC"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_ROOM_ID = "room_id"
        const val EXTRA_WS_URL = "ws_url"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_GAME_NAME = "game_name"
        const val EXTRA_STREAM_TITLE = "stream_title"
        const val EXTRA_MIC_ENABLED = "mic_enabled"
        const val EXTRA_EVENT_KIND = "event_kind"
        const val EXTRA_EVENT_TEXT = "event_text"

        const val BROADCAST_STATE = "sbs.cashplayapp.starvibe.GAME_LIVE_STATE"
        const val EXTRA_STATE = "state"
        const val EXTRA_DETAIL = "detail"

        private const val CHANNEL_ID = "starvibe_game_live_channel"
        private const val NOTIFICATION_ID = 4102
        private const val TAG = "ScreenLiveService"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var liveKitRoom: Room? = null
    private var windowManager: WindowManager? = null
    private var overlayContainer: LinearLayout? = null
    private var isRunning = false
    private var micEnabled = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            // Reinicio automatico del sistema sin datos: no se puede retomar, se cierra limpio.
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_STOP -> {
                stopStreamingAndSelf("stopped")
                return START_NOT_STICKY
            }
            ACTION_SET_MIC -> {
                if (!isRunning && liveKitRoom == null) { stopSelf(); return START_NOT_STICKY }
                micEnabled = intent.getBooleanExtra(EXTRA_MIC_ENABLED, true)
                serviceScope.launch {
                    try {
                        liveKitRoom?.localParticipant?.setMicrophoneEnabled(micEnabled)
                    } catch (_: Exception) {}
                }
                return START_NOT_STICKY
            }
            ACTION_OVERLAY_EVENT -> {
                if (!isRunning) { stopSelf(); return START_NOT_STICKY }
                val kind = intent.getStringExtra(EXTRA_EVENT_KIND) ?: "chat"
                val text = intent.getStringExtra(EXTRA_EVENT_TEXT) ?: ""
                if (text.isNotBlank()) showOverlayAlert(kind, text)
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val wsUrl = intent.getStringExtra(EXTRA_WS_URL).orEmpty()
                val token = intent.getStringExtra(EXTRA_TOKEN).orEmpty()
                val gameName = intent.getStringExtra(EXTRA_GAME_NAME).orEmpty()
                val title = intent.getStringExtra(EXTRA_STREAM_TITLE).orEmpty()
                micEnabled = intent.getBooleanExtra(EXTRA_MIC_ENABLED, true)

                // Siempre entrar en primer plano ANTES de cualquier otra cosa (si no, Android cierra la app).
                try {
                    startForegroundCompat(
                        buildNotification(
                            if (gameName.isNotBlank()) "Transmitiendo $gameName en vivo"
                            else if (title.isNotBlank()) title
                            else "StarVibe Live • Pantalla en vivo"
                        )
                    )
                } catch (t: Throwable) {
                    Log.e(TAG, "startForeground fallo", t)
                    emitState("error", "No se pudo iniciar el servicio de transmision: ${t.message}")
                    stopSelf()
                    return START_NOT_STICKY
                }

                if (resultCode != Activity.RESULT_OK || resultData == null || wsUrl.isBlank() || token.isBlank()) {
                    emitState("error", "Faltan credenciales LiveKit o permiso de captura de pantalla.")
                    stopStreamingAndSelf("error")
                    return START_NOT_STICKY
                }

                startLiveKitScreenBroadcast(wsUrl, token, resultData)
            }
        }
        return START_NOT_STICKY
    }

    private fun startLiveKitScreenBroadcast(wsUrl: String, token: String, mediaProjectionData: Intent) {
        serviceScope.launch {
            try {
                cleanupRoomOnly()
                val room = LiveKit.create(applicationContext)
                liveKitRoom = room

                room.connect(url = wsUrl, token = token)

                // API documentada de LiveKit: crea, inicia y publica la captura de pantalla.
                room.localParticipant.setScreenShareEnabled(true, mediaProjectionData)

                try {
                    room.localParticipant.setMicrophoneEnabled(micEnabled)
                } catch (audioErr: Exception) {
                    Log.w(TAG, "Audio mic warning: ${audioErr.message}")
                }

                isRunning = true
                setupOverlayBannerIfPermitted()
                showOverlayAlert("system", "🔴 EN VIVO • Abre tu juego ahora")
                emitState("streaming", "Pantalla del juego transmitiendo en vivo")
            } catch (e: Throwable) {
                Log.e(TAG, "Error en ScreenLiveService", e)
                emitState("error", e.message ?: "Error al transmitir pantalla")
                stopStreamingAndSelf("error")
            }
        }
    }

    private fun setupOverlayBannerIfPermitted() {
        if (overlayContainer != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) return
        try {
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 16, 16, 16)
            }
            val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 24
                y = 110
            }
            windowManager?.addView(container, params)
            overlayContainer = container
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo crear overlay flotante: ${e.message}")
        }
    }

    private fun showOverlayAlert(kind: String, text: String) {
        mainHandler.post {
            val container = overlayContainer ?: return@post
            try {
                val bgColor = when (kind) {
                    "gift" -> Color.parseColor("#E6D97706")
                    "like" -> Color.parseColor("#D9DC2626")
                    "system" -> Color.parseColor("#E616A34A")
                    else -> Color.parseColor("#CC18181B")
                }
                val bg = GradientDrawable().apply {
                    setColor(bgColor)
                    cornerRadius = 28f
                    setStroke(2, Color.parseColor("#66FFFFFF"))
                }
                val tv = TextView(this).apply {
                    this.text = text
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    setPadding(24, 12, 24, 12)
                    background = bg
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 10
                }
                container.addView(tv, lp)
                if (container.childCount > 4) {
                    container.removeViewAt(0)
                }
                mainHandler.postDelayed({
                    try { container.removeView(tv) } catch (_: Exception) {}
                }, 4200)
            } catch (_: Exception) {}
        }
    }

    private fun removeOverlay() {
        try {
            overlayContainer?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {}
        overlayContainer = null
    }

    private fun cleanupRoomOnly() {
        try { liveKitRoom?.disconnect() } catch (_: Exception) {}
        try { liveKitRoom?.release() } catch (_: Exception) {}
        liveKitRoom = null
    }

    private fun stopStreamingAndSelf(finalState: String) {
        if (isRunning) {
            isRunning = false
            emitState(finalState, "")
        }
        cleanupRoomOnly()
        removeOverlay()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun emitState(state: String, detail: String) {
        val intent = Intent(BROADCAST_STATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATE, state)
            putExtra(EXTRA_DETAIL, detail)
        }
        sendBroadcast(intent)
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            val micGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && micGranted) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION_ID, notification, types)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "StarVibe Transmisión de Juego",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this, 1, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, ScreenLiveService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 2, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("StarVibe Live • En Vivo")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(contentPending)
            .addAction(android.R.drawable.ic_media_pause, "Detener Live", stopPending)
            .build()
    }

    override fun onDestroy() {
        cleanupRoomOnly()
        removeOverlay()
        serviceScope.cancel()
        super.onDestroy()
    }
}
