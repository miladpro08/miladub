package com.miladub.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.miladub.app.CaptureConsentActivity
import com.miladub.app.MainActivity
import com.miladub.app.R
import com.miladub.app.audio.PlaybackCapture
import com.miladub.app.overlay.OverlayController
import com.miladub.app.pipeline.Engines
import com.miladub.app.pipeline.SegmentResult
import com.miladub.app.pipeline.SessionPipeline
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Foreground service (type mediaProjection) that owns the live dubbing session:
 * internal audio capture -> pipeline -> overlay + TTS playback.
 *
 * The service stays alive in a paused state after the user stops the dub, so
 * the floating button can request a new capture consent and start again. The
 * notification "Stop" action removes the service and the floating button.
 */
class DubbingService : Service() {

    private enum class State { IDLE, LOADING, ACTIVE, PAUSED }

    private val handler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "miladub-engine-io") }

    private lateinit var overlay: OverlayController

    private var state = State.IDLE
    private var generation = 0
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var capture: PlaybackCapture? = null
    private var pipeline: SessionPipeline? = null
    private var engines: Engines? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        overlay = OverlayController(this) { onBubbleClicked() }
        // Defense in depth: our own playback (dubbed voice) can never be captured,
        // not even by our own MediaProjection capture. The manifest sets the same policy.
        runCatching {
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_CAPTURE -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                @Suppress("DEPRECATION")
                val data: Intent? = intent.getParcelableExtra(EXTRA_RESULT_DATA)
                // Android 14+ requires the mediaProjection foreground service to be running
                // before getMediaProjection() is called. Android 10-13 also accept this order.
                startForegroundNow("Preparing internal audio capture…")
                if (data == null) {
                    failAndExit("Capture permission data is missing. Please try again.")
                } else {
                    startCaptureSession(resultCode, data)
                }
            }

            ACTION_PAUSE -> pauseSession()
            ACTION_EXIT -> exitSession()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        state = State.IDLE
        generation++
        stopCaptureAndEngines(closeOverlay = true)
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun startCaptureSession(resultCode: Int, data: Intent) {
        generation++
        val gen = generation
        stopCaptureAndEngines(closeOverlay = false)
        state = State.LOADING

        overlay.show()
        overlay.setActive(false)
        overlay.showMessage("Loading AI models…", 60_000)
        updateNotification("Loading AI models…")

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = try {
            mpm.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection failed", e)
            null
        }
        if (proj == null) {
            failAndExit("Could not start internal audio capture. Please try again.")
            return
        }
        projection = proj
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                handler.post {
                    if (gen == generation && (state == State.ACTIVE || state == State.LOADING)) {
                        pauseSession("Capture was stopped by Android.")
                    }
                }
            }
        }
        projectionCallback = callback
        proj.registerCallback(callback, handler)

        submitIo {
            try {
                val loaded = Engines.load(applicationContext)
                handler.post {
                    if (gen != generation || state != State.LOADING) {
                        submitIo { runCatching { loaded.close() } }
                    } else {
                        onEnginesLoaded(gen, loaded)
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Model loading failed", e)
                handler.post {
                    if (gen == generation) {
                        failAndExit("Could not load the AI models: ${e.message ?: "unknown error"}")
                    }
                }
            }
        }
    }

    private fun onEnginesLoaded(gen: Int, loaded: Engines) {
        if (gen != generation || state != State.LOADING) {
            submitIo { runCatching { loaded.close() } }
            return
        }
        val proj = projection
        if (proj == null) {
            failAndExit("Capture permission expired. Please start again.")
            return
        }
        engines = loaded

        val session = SessionPipeline(
            loaded,
            object : SessionPipeline.Listener {
                override fun onResult(result: SegmentResult, latencyMs: Long) {
                    handler.post {
                        if (gen != generation || state != State.ACTIVE) return@post
                        overlay.showSubtitle(result.persian, result.transcript, 10_000)
                    }
                }

                override fun onBacklogDropped() {
                    handler.post {
                        if (gen == generation && state == State.ACTIVE) {
                            overlay.showMessage("Speech is faster than the dub. Dropped the oldest part to stay close to real time.", 2500)
                        }
                    }
                }
            }
        )
        pipeline = session
        session.start()
        state = State.ACTIVE
        overlay.show()
        overlay.setActive(true)

        val newCapture = PlaybackCapture(
            projection = proj,
            onSamples = { samples -> if (gen == generation) session.acceptSamples(samples) },
            onError = { message ->
                handler.post {
                    if (gen == generation) {
                        Log.w(TAG, message)
                        pauseSession(message)
                    }
                }
            },
            onSilenceChanged = { silent ->
                handler.post {
                    if (gen == generation && state == State.ACTIVE) {
                        if (silent) {
                            overlay.showMessage(
                                "No internal audio for 6 s. This app may block playback capture, or playback is paused. Try another app, or use file mode.",
                                8000
                            )
                            updateNotification("No internal audio — the app may block capture, or playback is paused")
                        } else {
                            updateNotification("Dubbing active — tap ■ to stop")
                        }
                    }
                }
            }
        )
        capture = newCapture
        if (newCapture.start()) {
            overlay.showMessage("Listening to internal audio…", 2500)
            updateNotification("Dubbing active — tap ■ to stop")
        }
    }

    private fun onBubbleClicked() {
        when (state) {
            State.ACTIVE -> pauseSession()
            State.PAUSED -> {
                // A new capture session needs fresh user consent from Android.
                startActivity(
                    Intent(this, CaptureConsentActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }

            else -> {}
        }
    }

    private fun pauseSession(error: String? = null) {
        if (state == State.PAUSED || state == State.IDLE) return
        state = State.PAUSED
        generation++
        stopCaptureAndEngines(closeOverlay = false)
        overlay.setActive(false)
        if (error != null) {
            overlay.showMessage(error, 8000)
            updateNotification("Paused: $error")
        } else {
            overlay.showMessage("Dubbing paused. Tap ▶ on the floating button to start again.", 6000)
            updateNotification("Paused — tap ▶ on the floating button to start")
        }
    }

    private fun failAndExit(message: String) {
        Log.w(TAG, message)
        runCatching { Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show() }
        overlay.showMessage(message, 5000)
        updateNotification(message)
        val gen = generation
        handler.postDelayed({ if (gen == generation) exitSession() }, 2000)
    }

    private fun exitSession() {
        state = State.IDLE
        generation++
        stopCaptureAndEngines(closeOverlay = true)
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun stopCaptureAndEngines(closeOverlay: Boolean) {
        val cap = capture
        capture = null
        runCatching { cap?.stop() }

        val proj = projection
        projection = null
        val cb = projectionCallback
        projectionCallback = null
        if (proj != null) {
            if (cb != null) runCatching { proj.unregisterCallback(cb) }
            runCatching { proj.stop() }
        }

        val session = pipeline
        pipeline = null
        val loaded = engines
        engines = null
        if (session != null || loaded != null) {
            submitIo {
                runCatching { session?.close() }
                runCatching { loaded?.close() }
            }
        }
        if (closeOverlay) overlay.hideAll()
    }

    private fun submitIo(block: () -> Unit) {
        try {
            ioExecutor.execute(block)
        } catch (e: RejectedExecutionException) {
            // Executor is shutting down; finish the cleanup on this thread.
            runCatching { block() }
        }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Dubbing status",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows when miladub is capturing and dubbing internal audio."
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DubbingService::class.java).setAction(ACTION_EXIT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_miladub)
            .setContentTitle("miladub")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent)
            .addAction(0, "Stop", stopIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun startForegroundNow(text: String) {
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildNotification(text),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )
    }

    @Suppress("MissingPermission")
    private fun updateNotification(text: String) {
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIF_ID, buildNotification(text))
        }
    }

    companion object {
        private const val TAG = "DubbingService"
        private const val CHANNEL_ID = "miladub_dubbing"
        private const val NOTIF_ID = 1001
        private const val ACTION_START_CAPTURE = "com.miladub.app.action.START_CAPTURE"
        private const val ACTION_PAUSE = "com.miladub.app.action.PAUSE"
        private const val ACTION_EXIT = "com.miladub.app.action.EXIT"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"

        fun startCapture(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, DubbingService::class.java).apply {
                action = ACTION_START_CAPTURE
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
