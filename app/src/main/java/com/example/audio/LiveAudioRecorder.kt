package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Live mono 16-bit PCM microphone recorder (16 kHz / 48 kHz) powered by AudioRecord.
 * Streams directly to a temp WAV file on disk with Start / Pause / Resume / Stop and live peak envelope.
 */
class LiveAudioRecorder(private val context: Context) {

    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null
    private var currentFile: File? = null
    private var wavWriter: StreamingWavWriter? = null

    private val isPaused = AtomicBoolean(false)
    private val isRunning = AtomicBoolean(false)

    private var totalRecordedSamples: Long = 0L
    private var activeSampleRate: Int = 16_000
    private val peakRing = FloatArray(72)

    @SuppressLint("MissingPermission")
    fun startRecording(
        scope: CoroutineScope,
        sampleRate: Int,
        onTick: (elapsedMs: Long, peaks: FloatArray, level: Float) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (isRunning.get()) return false

        val sr = when (sampleRate) {
            48_000 -> 48_000
            24_000 -> 24_000
            else -> 16_000
        }
        activeSampleRate = sr
        val minBuf = AudioRecord.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            onError("এই ডিভাইসে $sr Hz রেকর্ডিং সমর্থিত নয়")
            return false
        }

        val bufferSize = maxOf(minBuf * 2, sr / 5 * 2)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sr,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (e: Exception) {
            onError("মাইক্রোফোন চালু করা যায়নি: ${e.localizedMessage ?: "অজানা ত্রুটি"}")
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            onError("মাইক্রোফোন ইনিশিয়ালাইজ হয়নি")
            return false
        }

        val outFile = File(context.cacheDir, "audio/live_recording_${System.currentTimeMillis()}.wav")
        outFile.parentFile?.mkdirs()
        currentFile = outFile
        wavWriter = StreamingWavWriter(outFile, sampleRate = sr, channels = 1)
        totalRecordedSamples = 0L
        peakRing.fill(0f)
        isPaused.set(false)
        isRunning.set(true)

        audioRecord = record
        record.startRecording()

        recordingJob = scope.launch(Dispatchers.IO) {
            val readBuf = ShortArray(2048)
            val byteBuf = ByteArray(readBuf.size * 2)
            var lastUiEmit = 0L

            try {
                while (isActive && isRunning.get()) {
                    if (isPaused.get()) {
                        Thread.sleep(40L)
                        continue
                    }

                    val readCount = record.read(readBuf, 0, readBuf.size)
                    if (readCount > 0) {
                        var peak = 0f
                        for (i in 0 until readCount) {
                            val s = readBuf[i]
                            val a = abs(s / 32768f)
                            if (a > peak) peak = a
                            byteBuf[i * 2] = (s.toInt() and 0xFF).toByte()
                            byteBuf[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
                        }
                        wavWriter?.writePcm16Bytes(byteBuf, readCount * 2)
                        totalRecordedSamples += readCount

                        // Shift waveform ring left
                        System.arraycopy(peakRing, 1, peakRing, 0, peakRing.size - 1)
                        peakRing[peakRing.size - 1] = peak.coerceIn(0.03f, 1f)

                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUiEmit >= 50L) {
                            lastUiEmit = now
                            val elapsedMs = (totalRecordedSamples * 1000L) / activeSampleRate
                            onTick(elapsedMs, peakRing.copyOf(), peak)
                        }
                    } else if (readCount < 0) {
                        onError("অডিও রেকর্ড পড়ার সময় ত্রুটি হয়েছে ($readCount)")
                        break
                    }
                }
            } catch (e: Exception) {
                onError("রেকর্ডিং ত্রুটি: ${e.localizedMessage ?: "অজানা"}")
            }
        }
        return true
    }

    fun pauseRecording() {
        isPaused.set(true)
    }

    fun resumeRecording() {
        isPaused.set(false)
    }

    fun stopRecording(): File? {
        isRunning.set(false)
        isPaused.set(false)
        try {
            recordingJob?.cancel()
            recordingJob = null
        } catch (_: Exception) {}

        try {
            audioRecord?.stop()
        } catch (_: Exception) {}
        try {
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null

        try {
            wavWriter?.close()
        } catch (_: Exception) {}
        wavWriter = null

        val result = currentFile
        currentFile = null
        return result?.takeIf { it.exists() && it.length() > 44L }
    }

    fun release() {
        stopRecording()
    }
}
