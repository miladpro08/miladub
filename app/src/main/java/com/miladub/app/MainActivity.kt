package com.miladub.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.miladub.app.audio.AudioPlayer
import com.miladub.app.bench.Benchmark
import com.miladub.app.models.ModelCatalog
import com.miladub.app.models.ModelManager
import com.miladub.app.tts.PersianTts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var tvModelsStatus: TextView
    private lateinit var progressModels: ProgressBar
    private lateinit var tvDownloadDetail: TextView
    private lateinit var btnDownloadModels: Button
    private lateinit var tvPermissions: TextView
    private lateinit var btnPermissions: Button
    private lateinit var btnStartDubbing: Button
    private lateinit var btnFileMode: Button
    private lateinit var btnBenchmark: Button
    private lateinit var btnVoiceTest: Button
    private lateinit var tvLog: TextView
    private lateinit var btnShare: Button

    private var downloading = false
    private var busy = false
    private var lastShareText = ""

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { updateUi() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvModelsStatus = findViewById(R.id.tvModelsStatus)
        progressModels = findViewById(R.id.progressModels)
        tvDownloadDetail = findViewById(R.id.tvDownloadDetail)
        btnDownloadModels = findViewById(R.id.btnDownloadModels)
        tvPermissions = findViewById(R.id.tvPermissions)
        btnPermissions = findViewById(R.id.btnPermissions)
        btnStartDubbing = findViewById(R.id.btnStartDubbing)
        btnFileMode = findViewById(R.id.btnFileMode)
        btnBenchmark = findViewById(R.id.btnBenchmark)
        btnVoiceTest = findViewById(R.id.btnVoiceTest)
        tvLog = findViewById(R.id.tvLog)
        btnShare = findViewById(R.id.btnShare)

        btnDownloadModels.setOnClickListener { startDownload() }
        btnPermissions.setOnClickListener { requestPermissionsAndOverlay() }
        btnStartDubbing.setOnClickListener { startDubbing() }
        btnFileMode.setOnClickListener {
            if (!downloading && !busy) {
                if (!ensureModels()) return@setOnClickListener
                startActivity(Intent(this, FileDubbingActivity::class.java))
            }
        }
        btnBenchmark.setOnClickListener { runBenchmark() }
        btnVoiceTest.setOnClickListener { runVoiceTest() }
        btnShare.setOnClickListener { shareText(lastShareText) }
    }

    override fun onResume() {
        super.onResume()
        updateUi()
    }

    private fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this)

    private fun ensureModels(): Boolean {
        if (ModelCatalog.isReady(ModelManager.modelsDir(this))) return true
        Toast.makeText(this, "Download the AI models first.", Toast.LENGTH_LONG).show()
        appendLog("Download the AI models first (step 1).")
        return false
    }

    private fun updateUi() {
        val status = ModelManager.status(this)
        if (downloading) {
            tvModelsStatus.text = "Downloading models… keep this screen open until it finishes."
            btnDownloadModels.isEnabled = false
            btnDownloadModels.text = "Downloading…"
        } else {
            progressModels.visibility = View.GONE
            tvDownloadDetail.visibility = View.GONE
            if (status.ready) {
                tvModelsStatus.text = "All models are installed. miladub is ready and works offline."
                btnDownloadModels.visibility = View.GONE
            } else {
                tvModelsStatus.text =
                    "Models are missing. Download size: ${ModelManager.formatMb(status.missingBytes)}. Wi-Fi is recommended."
                btnDownloadModels.visibility = View.VISIBLE
                btnDownloadModels.isEnabled = !busy
                btnDownloadModels.text = "Download models (${ModelManager.formatMb(status.missingBytes)})"
            }
        }

        tvPermissions.text = buildString {
            append("Floating button overlay: ")
            append(if (hasOverlayPermission()) "granted" else "NOT granted")
            append("\nAudio capture permission (called “microphone” by Android): ")
            append(if (hasRecordPermission()) "granted" else "NOT granted")
            append("\nNotifications: ")
            append(if (hasNotificationPermission()) "granted" else "NOT granted")
        }
        btnPermissions.visibility =
            if (hasOverlayPermission() && hasRecordPermission() && hasNotificationPermission()) View.GONE else View.VISIBLE

        btnStartDubbing.isEnabled = !downloading && !busy
        btnStartDubbing.text = when {
            downloading -> "Downloading models…"
            busy -> "Working…"
            !status.ready -> "Download models first"
            else -> "Start internal-audio dubbing"
        }
        btnFileMode.isEnabled = !downloading
        btnBenchmark.isEnabled = status.ready && !downloading && !busy
        btnVoiceTest.isEnabled = status.ready && !downloading && !busy
    }

    private fun requestPermissionsAndOverlay() {
        val needed = ArrayList<String>()
        if (!hasRecordPermission()) needed.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
        if (!hasOverlayPermission()) {
            Toast.makeText(
                this,
                "Turn on “Display over other apps” for miladub, then come back.",
                Toast.LENGTH_LONG
            ).show()
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        } else if (needed.isEmpty()) {
            appendLog("All permissions are granted.")
        }
    }

    private fun startDubbing() {
        if (downloading || busy) return
        if (!ensureModels()) return
        if (!hasRecordPermission() || !hasNotificationPermission() || !hasOverlayPermission()) {
            appendLog("Grant all permissions first, then tap Start again.")
            requestPermissionsAndOverlay()
            return
        }
        startActivity(Intent(this, CaptureConsentActivity::class.java))
    }

    private fun startDownload() {
        if (downloading || busy) return
        downloading = true
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        progressModels.visibility = View.VISIBLE
        progressModels.progress = 0
        tvDownloadDetail.visibility = View.VISIBLE
        tvDownloadDetail.text = "Preparing download…"
        updateUi()
        appendLog("Downloading models. Keep this screen open.")

        var lastUiUpdate = 0L
        lifecycleScope.launch {
            try {
                ModelManager.install(applicationContext) { done, total, label ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUiUpdate < 200 && done < total) return@install
                    lastUiUpdate = now
                    runOnUiThread {
                        if (!downloading) return@runOnUiThread
                        progressModels.visibility = View.VISIBLE
                        progressModels.progress = ((done.toDouble() / total) * 1000.0).toInt().coerceIn(0, 1000)
                        tvDownloadDetail.visibility = View.VISIBLE
                        val pct = (done * 100 / total).coerceIn(0, 100)
                        tvDownloadDetail.text =
                            "$label · ${ModelManager.formatMb(done)} / ${ModelManager.formatMb(total)} ($pct%)"
                    }
                }
                appendLog("Models installed. miladub now works fully offline.")
            } catch (e: Exception) {
                val msg = e.message ?: "unknown error"
                appendLog("Download failed: $msg")
                Toast.makeText(this@MainActivity, "Download failed: $msg", Toast.LENGTH_LONG).show()
            } finally {
                downloading = false
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                updateUi()
            }
        }
    }

    private fun runBenchmark() {
        if (busy || downloading) return
        if (!ensureModels()) return
        busy = true
        updateUi()
        appendLog("Running benchmark (ASR → translation → Persian voice)… keep the screen on.")
        lifecycleScope.launch {
            val report = try {
                withContext(Dispatchers.IO) {
                    Benchmark.run(applicationContext) { stage ->
                        runOnUiThread { appendLog("Benchmark running: $stage …") }
                    }
                }
            } catch (e: Exception) {
                "Benchmark failed: ${e.message ?: "unknown error"}"
            } finally {
                busy = false
                updateUi()
            }
            lastShareText = report
            btnShare.visibility = View.VISIBLE
            appendLog(report)
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Benchmark on this phone")
                .setMessage(report)
                .setPositiveButton("Close", null)
                .setNeutralButton("Share") { _, _ -> shareText(report) }
                .show()
        }
    }

    private fun runVoiceTest() {
        if (busy || downloading) return
        if (!ensureModels()) return
        busy = true
        updateUi()
        appendLog("Synthesizing a Persian test sentence…")
        lifecycleScope.launch {
            val message = withContext(Dispatchers.IO) {
                var tts: PersianTts? = null
                var player: AudioPlayer? = null
                try {
                    val loaded = PersianTts.load(ModelManager.modelsDir(applicationContext), 2)
                    tts = loaded
                    val samples = loaded.synthesize("سلام. این یک آزمایش صدای فارسی برای میلاداب است.")
                    if (samples.isEmpty()) {
                        "The Persian voice returned no audio."
                    } else {
                        val seconds = samples.size / loaded.sampleRate.toFloat()
                        val p = AudioPlayer()
                        player = p
                        p.start(loaded.sampleRate)
                        p.enqueue(samples, dropOld = false)
                        Thread.sleep((seconds * 1000).toLong() + 400)
                        String.format(java.util.Locale.US, "Played %.1f seconds of Persian speech.", seconds)
                    }
                } catch (e: Exception) {
                    "Voice test failed: ${e.message ?: "unknown error"}"
                } finally {
                    runCatching { player?.stop() }
                    runCatching { tts?.close() }
                }
            }
            busy = false
            updateUi()
            appendLog(message)
        }
    }

    private fun appendLog(message: String) {
        tvLog.text = message
    }

    private fun shareText(text: String) {
        if (text.isBlank()) return
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "miladub benchmark results")
                putExtra(Intent.EXTRA_TEXT, text)
            }
            startActivity(Intent.createChooser(send, "Share results"))
        }.onFailure {
            Toast.makeText(this, "No app can share text on this phone.", Toast.LENGTH_LONG).show()
        }
    }
}
