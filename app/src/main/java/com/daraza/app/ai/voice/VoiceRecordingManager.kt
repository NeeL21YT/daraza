package com.daraza.app.ai.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.daraza.app.ai.provider.AiError
import com.daraza.app.ai.provider.AiResult
import com.daraza.app.ai.sarvam.WavInfo
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface RecordingState {
    data object Idle : RecordingState
    /** [level] is 0..1, the loudest sample of the last moment, for the on-screen indicator. */
    data class Recording(val elapsedMillis: Long, val level: Float) : RecordingState
}

sealed interface StartOutcome {
    data object Started : StartOutcome
    data object NoPermission : StartOutcome
    data object Busy : StartOutcome
    data object MicrophoneUnavailable : StartOutcome
}

/** What the assistant needs from a microphone. Faked in UI tests, so no real audio hardware is required there. */
interface AudioRecorder {
    val state: StateFlow<RecordingState>
    fun hasPermission(): Boolean
    fun start(): StartOutcome
    /** Stops and returns the recording (a WAV file the caller must delete), or why there is nothing usable. */
    suspend fun stop(): AiResult<File>
    /** Stops and DELETES the recording. Safe to call at any time. */
    fun cancel()
    /** True once the recording stopped by itself at the length limit. Cleared by the next [start]. */
    val hitLengthLimit: Boolean
}

/**
 * Records 16 kHz mono 16-bit PCM straight into a WAV file in the app's private cache (the format Sarvam recommends). It records
 * only between [start] and [stop]/[cancel]: never in the background, never continuously. The microphone is released as soon as
 * recording ends, and nothing is kept: the caller deletes the file after transcription. Stops by itself just under 30 seconds,
 * Sarvam's limit for a single request.
 */
class VoiceRecordingManager(context: Context, private val scope: CoroutineScope) : AudioRecorder {
    private val appContext = context.applicationContext
    private val dir = File(appContext.cacheDir, "voice").apply { mkdirs() }
    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    override val state: StateFlow<RecordingState> = _state

    @Volatile private var job: Job? = null
    @Volatile private var stopRequested = false
    @Volatile private var cancelled = false
    @Volatile private var result: AiResult<File>? = null
    @Volatile override var hitLengthLimit: Boolean = false
        private set

    init { dir.listFiles()?.forEach { it.delete() } } // leftovers from a crash

    override fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // checked just above
    override fun start(): StartOutcome {
        if (!hasPermission()) return StartOutcome.NoPermission
        if (job?.isActive == true) return StartOutcome.Busy
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return StartOutcome.MicrophoneUnavailable
        val recorder = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuffer * 4)
        } catch (_: Exception) { return StartOutcome.MicrophoneUnavailable }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) { recorder.release(); return StartOutcome.MicrophoneUnavailable }

        stopRequested = false; cancelled = false; result = null; hitLengthLimit = false
        val file = File(dir, "rec-${System.currentTimeMillis()}.wav")
        _state.value = RecordingState.Recording(0, 0f)
        job = scope.launch(Dispatchers.IO) { capture(recorder, file, minBuffer * 2) }
        return StartOutcome.Started
    }

    private fun capture(recorder: AudioRecord, file: File, bufferBytes: Int) {
        var written = 0L
        var peak = 0
        try {
            recorder.startRecording()
            RandomAccessFile(file, "rw").use { out ->
                out.write(ByteArray(44))
                val buf = ByteArray(bufferBytes)
                val started = System.nanoTime()
                while (!stopRequested && !cancelled && job?.isActive != false) {
                    val n = recorder.read(buf, 0, buf.size)
                    if (n < 0) break
                    if (n == 0) continue
                    out.write(buf, 0, n)
                    written += n
                    var loud = 0
                    var i = 0
                    while (i + 1 < n) { val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt(); loud = maxOf(loud, abs(s)); i += 2 }
                    peak = maxOf(peak, loud)
                    val elapsed = (System.nanoTime() - started) / 1_000_000
                    _state.value = RecordingState.Recording(elapsed, (loud / 12000f).coerceIn(0f, 1f))
                    if (written >= MAX_BYTES) { hitLengthLimit = true; break }
                }
                out.seek(0)
                out.write(WavInfo.header(written.toInt(), SAMPLE_RATE))
            }
        } catch (_: Exception) {
            written = 0
        } finally {
            try { recorder.stop() } catch (_: Exception) {}
            recorder.release() // the microphone is free again
        }
        result = when {
            cancelled -> { file.delete(); null }
            written < MIN_BYTES -> { file.delete(); AiResult.Failure(AiError.EmptyAudio) }
            peak < SILENCE_PEAK -> { file.delete(); AiResult.Failure(AiError.EmptyAudio) } // only silence was captured
            else -> AiResult.Success(file)
        }
        _state.value = RecordingState.Idle
    }

    override suspend fun stop(): AiResult<File> {
        val j = job ?: return result ?: AiResult.Failure(AiError.EmptyAudio)
        stopRequested = true
        j.join()
        job = null
        return result ?: AiResult.Failure(AiError.EmptyAudio)
    }

    override fun cancel() {
        cancelled = true
        stopRequested = true
        job?.cancel()
        job = null
        _state.value = RecordingState.Idle
        dir.listFiles()?.forEach { if (it.name.startsWith("rec-")) it.delete() }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        /** 29.5 s of 16-bit mono: safely inside Sarvam's 30 s limit. */
        const val MAX_BYTES = 29_500L * SAMPLE_RATE * 2 / 1000
        const val MIN_BYTES = 600L * SAMPLE_RATE * 2 / 1000
        const val SILENCE_PEAK = 250
        const val MAX_SECONDS = 29
    }
}
