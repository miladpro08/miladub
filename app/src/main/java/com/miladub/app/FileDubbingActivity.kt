package com.miladub.app

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.miladub.app.audio.AudioFileDecoder
import com.miladub.app.audio.AudioPlayer
import com.miladub.app.models.ModelCatalog
import com.miladub.app.models.ModelManager
import com.miladub.app.pipeline.DubProcessor
import com.miladub.app.pipeline.Engines
import com.miladub.app.pipeline.SegmentResult
import com.miladub.app.vad.SpeechSegmenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * File mode: pick a video or audio file, decode its audio track, segment speech,
 * run the same ASR -> translation -> TTS pipeline, then play the original file
 * while showing Persian subtitles and speaking the Persian dub in sync.
 */
class FileDubbingActivity : AppCompatActivity() {

    private data class DubbedSegment(val startMs: Long, val endMs: Long, val result: SegmentResult)

    private lateinit var btnPickFile: Button
    private lateinit var tvFileInfo: TextView
    private lateinit var progressFile: ProgressBar
    private lateinit var tvFileStatus: TextView
    private lateinit var videoView: VideoView
    private lateinit var subtitleBox: View
    private lateinit var tvPersianSub: TextView
    private lateinit var tvOriginalSub: TextView
    private lateinit var btnStopFile: Button
    private lateinit var tvTranscript: TextView

    private val schedulerHandler = Handler(Looper.getMainLooper())
    private var prepareJob: Job? = null
    private var prepareGeneration = 0
    private var player: AudioPlayer? = null
    private var mediaPlayer: MediaPlayer? = null
    private var allSegments: List<DubbedSegment> = emptyList()
    private var playIndex = 0
    private var isPlaying = false
    private var useWallClock = false
    private var playStart = 0L

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) startPrepare(uri)
    }

    private val scheduler = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            val elapsed = when {
                useWallClock -> SystemClock.elapsedRealtime() - playStart
                mediaPlayer != null -> runCatching { mediaPlayer?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
                else -> runCatching { videoView.currentPosition.toLong() }.getOrDefault(0L)
            }
            while (playIndex < allSegments.size && allSegments[playIndex].startMs <= elapsed) {
                val seg = allSegments[playIndex]
                showSubtitle(seg)
                if (seg.result.ttsSamples.isNotEmpty()) {
                    player?.enqueue(seg.result.ttsSamples, dropOld = false)
                }
                playIndex++
            }
            val lastEnd = allSegments.lastOrNull()?.endMs ?: 0L
            if (playIndex >= allSegments.size && elapsed > lastEnd + 1200) {
                isPlaying = false
                tvFileStatus.text = "Playback finished."
                return
            }
            schedulerHandler.postDelayed(this, 50)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_file_dub)

        btnPickFile = findViewById(R.id.btnPickFile)
        tvFileInfo = findViewById(R.id.tvFileInfo)
        progressFile = findViewById(R.id.progressFile)
        tvFileStatus = findViewById(R.id.tvFileStatus)
        videoView = findViewById(R.id.videoView)
        subtitleBox = findViewById(R.id.subtitleBox)
        tvPersianSub = findViewById(R.id.tvPersianSub)
        tvOriginalSub = findViewById(R.id.tvOriginalSub)
        btnStopFile = findViewById(R.id.btnStopFile)
        tvTranscript = findViewById(R.id.tvTranscript)

        btnPickFile.setOnClickListener {
            runCatching { pickFile.launch(arrayOf("audio/*", "video/*")) }
                .onFailure { tvFileStatus.text = "No file picker is available on this phone." }
        }
        btnStopFile.setOnClickListener {
            stopPlaybackInternal()
            tvFileStatus.text = "Playback stopped."
        }

        if (!ModelCatalog.isReady(ModelManager.modelsDir(this))) {
            tvFileStatus.text = "Models are not installed. Open miladub and download the models first."
            btnPickFile.isEnabled = false
        }
    }

    override fun onDestroy() {
        prepareGeneration++
        prepareJob?.cancel()
        stopPlaybackInternal()
        super.onDestroy()
    }

    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "selected file"
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx)?.let { name = it }
                }
            }
        }
        return name
    }

    private fun startPrepare(uri: Uri) {
        prepareGeneration++
        val gen = prepareGeneration
        prepareJob?.cancel()
        stopPlaybackInternal()
        allSegments = emptyList()
        playIndex = 0

        val name = displayName(uri)
        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
        tvFileInfo.text = "$name\n$mime"
        tvFileStatus.text = "Preparing…"
        tvTranscript.text = ""
        subtitleBox.visibility = View.GONE
        btnStopFile.visibility = View.GONE
        videoView.visibility = View.GONE
        progressFile.visibility = View.VISIBLE
        progressFile.isIndeterminate = true
        progressFile.progress = 0
        btnPickFile.isEnabled = false

        prepareJob = lifecycleScope.launch {
            var localEngines: Engines? = null
            var localSegmenter: SpeechSegmenter? = null
            try {
                tvFileStatus.text = "Loading AI models…"
                val eng = withContext(Dispatchers.IO) { Engines.load(applicationContext) }
                localEngines = eng
                val processor = DubProcessor(eng)
                val segmenter = SpeechSegmenter(eng.vadModel)
                localSegmenter = segmenter
                val results = ArrayList<DubbedSegment>()
                var decodeProgress = 0f

                withContext(Dispatchers.IO) {
                    AudioFileDecoder.decode(
                        context = applicationContext,
                        uri = uri,
                        onChunk = { chunk ->
                            if (gen != prepareGeneration) throw CancellationException("File changed")
                            segmenter.accept(chunk) { startSample, samples ->
                                if (gen != prepareGeneration) throw CancellationException("File changed")
                                val result = runCatching { processor.process(samples, 16000, 1.0f) }.getOrNull()
                                if (result != null) {
                                    val startMs = startSample * 1000L / 16000
                                    val endMs = startMs + samples.size * 1000L / 16000
                                    val seg = DubbedSegment(startMs, endMs, result)
                                    results.add(seg)
                                    runOnUiThread {
                                        if (gen != prepareGeneration) return@runOnUiThread
                                        progressFile.isIndeterminate = true
                                        tvFileStatus.text = "Dubbing… ${results.size} speech segments (${fmtTime(endMs)})"
                                        showSubtitle(seg)
                                    }
                                }
                            }
                        },
                        onProgress = { fraction ->
                            if (gen != prepareGeneration) throw CancellationException("File changed")
                            if (fraction - decodeProgress >= 0.01f || fraction >= 1f) {
                                decodeProgress = fraction
                                runOnUiThread {
                                    if (gen != prepareGeneration) return@runOnUiThread
                                    if (!progressFile.isIndeterminate) {
                                        progressFile.progress = (fraction * 650).toInt().coerceIn(0, 650)
                                    }
                                    tvFileStatus.text = "Decoding audio… ${(fraction * 100).toInt()}%"
                                }
                            }
                        }
                    )
                    if (gen != prepareGeneration) throw CancellationException("File changed")
                    runOnUiThread {
                        if (gen == prepareGeneration) {
                            progressFile.isIndeterminate = true
                            tvFileStatus.text = "Finishing speech detection…"
                        }
                    }
                    segmenter.flush { startSample, samples ->
                        if (gen != prepareGeneration) throw CancellationException("File changed")
                        val result = runCatching { processor.process(samples, 16000, 1.0f) }.getOrNull()
                        if (result != null) {
                            val startMs = startSample * 1000L / 16000
                            results.add(DubbedSegment(startMs, startMs + samples.size * 1000L / 16000, result))
                        }
                    }
                }

                if (gen != prepareGeneration) return@launch
                progressFile.visibility = View.GONE
                subtitleBox.visibility = View.GONE
                btnPickFile.isEnabled = true

                if (results.isEmpty()) {
                    tvFileStatus.text = "No speech was found in this file."
                    tvFileInfo.text = "$name\nNo speech detected"
                    return@launch
                }
                val sorted = results.sortedBy { it.startMs }
                allSegments = sorted
                tvFileInfo.text = "$name\n${sorted.size} speech segments · ${fmtTime(sorted.last().endMs)}"
                tvTranscript.text = buildTranscript(sorted)
                tvFileStatus.text = "Ready. Playing the original with Persian dub…"
                startPlayback(uri, mime, sorted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "File dubbing failed", e)
                runOnUiThread {
                    if (gen == prepareGeneration) {
                        progressFile.visibility = View.GONE
                        btnPickFile.isEnabled = true
                        tvFileStatus.text = "Could not dub this file: ${e.message ?: "unknown error"}"
                    }
                }
            } finally {
                runCatching { localSegmenter?.close() }
                runCatching { localEngines?.close() }
            }
        }
    }

    private fun startPlayback(uri: Uri, mime: String, sorted: List<DubbedSegment>) {
        stopPlaybackInternal()
        val rate = sorted.firstOrNull()?.result?.ttsSampleRate ?: 22050
        val audio = AudioPlayer()
        player = audio
        audio.start(rate)
        playIndex = 0
        useWallClock = false
        isPlaying = true
        btnStopFile.visibility = View.VISIBLE

        if (mime.startsWith("video/")) {
            videoView.visibility = View.VISIBLE
            videoView.setOnPreparedListener { mp ->
                runCatching { mp.isLooping = false }
                videoView.start()
                startScheduler()
            }
            videoView.setOnCompletionListener { tvFileStatus.text = "Playback finished." }
            videoView.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "VideoView error $what/$extra")
                fallbackToWallClock()
                true
            }
            try {
                videoView.setVideoURI(uri)
            } catch (e: Exception) {
                Log.w(TAG, "setVideoURI failed", e)
                fallbackToWallClock()
            }
        } else {
            videoView.visibility = View.GONE
            val mp = MediaPlayer()
            mediaPlayer = mp
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                mp.setOnPreparedListener {
                    runCatching { it.start() }
                    startScheduler()
                }
                mp.setOnCompletionListener { tvFileStatus.text = "Playback finished." }
                mp.setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "MediaPlayer error $what/$extra")
                    fallbackToWallClock()
                    true
                }
                mp.setDataSource(this, uri)
                mp.prepareAsync()
            } catch (e: Exception) {
                Log.w(TAG, "MediaPlayer setup failed", e)
                fallbackToWallClock()
            }
        }
    }

    private fun fallbackToWallClock() {
        useWallClock = true
        startScheduler()
        tvFileStatus.text = "The original file could not be played on this phone. Subtitles and the Persian dub continue."
    }

    private fun startScheduler() {
        schedulerHandler.removeCallbacks(scheduler)
        playStart = SystemClock.elapsedRealtime()
        playIndex = 0
        schedulerHandler.post(scheduler)
    }

    private fun stopPlaybackInternal() {
        isPlaying = false
        schedulerHandler.removeCallbacks(scheduler)
        runCatching { videoView.stopPlayback() }
        videoView.visibility = View.GONE
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
        player?.stop()
        player = null
        btnStopFile.visibility = View.GONE
    }

    private fun showSubtitle(seg: DubbedSegment) {
        subtitleBox.visibility = View.VISIBLE
        tvPersianSub.text = seg.result.persian
        tvOriginalSub.text = seg.result.transcript
        tvOriginalSub.visibility =
            if (seg.result.transcript.trim() == seg.result.persian.trim()) View.GONE else View.VISIBLE
    }

    private fun buildTranscript(sorted: List<DubbedSegment>): String {
        val shown = if (sorted.size > 80) sorted.takeLast(80) else sorted
        return buildString {
            if (sorted.size > 80) append("Showing the last 80 of ${sorted.size} segments.\n\n")
            for (s in shown) {
                append("[").append(fmtTime(s.startMs)).append("] ")
                append(s.result.persian).append("\n\n")
            }
        }.trim()
    }

    private fun fmtTime(ms: Long): String {
        val totalSeconds = ms / 1000
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
    }

    companion object {
        private const val TAG = "FileDubbing"
    }
}
