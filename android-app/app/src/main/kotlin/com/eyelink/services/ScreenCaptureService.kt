package com.eyelink.services

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.eyelink.R
import com.eyelink.core.webrtc.ScreenCaptureSession
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

private const val TAG = "ScreenCaptureService"
private const val NOTIFICATION_ID = 1001
private const val CHANNEL_ID = "screen_capture"
private const val CHANNEL_NAME = "Screen Capture"

@AndroidEntryPoint
class ScreenCaptureService : Service() {

    @Inject lateinit var screenCaptureSession: ScreenCaptureSession

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing

    inner class LocalBinder : Binder() {
        fun getService(): ScreenCaptureService = this@ScreenCaptureService
    }

    private val binder = LocalBinder()

    override fun onBind(intent: Intent): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || data == null) {
                    Log.e(TAG, "Invalid MediaProjection result: code=$resultCode")
                    stopSelf()
                    return START_NOT_STICKY
                }

                startCapture(resultCode, data)
            }

            ACTION_STOP -> stopCapture()

            else -> {
                Log.w(TAG, "Unknown action: ${intent?.action}")
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        // CRITICAL: Must call startForeground before any async work on Android 14+
        val notification = buildNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
        val mediaProjection: MediaProjection =
            projectionManager.getMediaProjection(resultCode, data)

        // Register callback to handle MediaProjection token revocation
        mediaProjection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.d(TAG, "MediaProjection stopped externally")
                stopCapture()
            }
        }, null)

        serviceScope.launch {
            runCatching {
                screenCaptureSession.start(mediaProjection)
                _isCapturing.value = true
                Log.d(TAG, "Screen capture started")
            }.onFailure { e ->
                Log.e(TAG, "Failed to start capture", e)
                _isCapturing.value = false
                stopSelf()
            }
        }
    }

    private fun stopCapture() {
        serviceScope.launch {
            runCatching {
                screenCaptureSession.stop()
                _isCapturing.value = false
                Log.d(TAG, "Screen capture stopped")
            }.onFailure { e ->
                Log.e(TAG, "Error stopping capture", e)
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "EyeDispLink screen capture is active"
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("EyeDispLink")
            .setContentText("Screen is being shared")
            .setSmallIcon(R.drawable.ic_screen_share)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(
                R.drawable.ic_stop,
                "Stop",
                stopPendingIntent,
            )
            .build()
    }

    companion object {
        const val ACTION_START = "com.eyelink.action.START_CAPTURE"
        const val ACTION_STOP = "com.eyelink.action.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        fun buildStartIntent(
            context: Context,
            resultCode: Int,
            data: Intent,
        ): Intent = Intent(context, ScreenCaptureService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, data)
        }

        fun buildStopIntent(context: Context): Intent =
            Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_STOP
            }
    }
}
