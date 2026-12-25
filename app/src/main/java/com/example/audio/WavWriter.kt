package com.example.audio

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Streaming 16-bit mono PCM WAV writer, waveform envelope extractor,
 * MediaStore exporter (Music/LavaSR), and FileProvider sharing utility.
 */
class StreamingWavWriter(
    private val file: File,
    val sampleRate: Int = 48_000,
    val channels: Int = 1
) : AutoCloseable {

    private val out: BufferedOutputStream
    private var dataBytesWritten: Long = 0L
    private var closed = false

    init {
        file.parentFile?.mkdirs()
        out = BufferedOutputStream(FileOutputStream(file), 32 * 1024)
        // Write 44-byte placeholder header
        out.write(ByteArray(44))
    }

    fun writeFloatSamples(samples: FloatArray, offset: Int = 0, count: Int = samples.size - offset) {
        if (count <= 0) return
        val bytes = ByteArray(count * 2)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in offset until offset + count) {
            val s = samples[i].coerceIn(-1.0f, 1.0f)
            val pcm16 = (s * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
            bb.putShort(pcm16)
        }
        out.write(bytes)
        dataBytesWritten += bytes.size
    }

    fun writePcm16Bytes(buffer: ByteArray, length: Int) {
        if (length <= 0) return
        out.write(buffer, 0, length)
        dataBytesWritten += length
    }

    val totalSamplesWritten: Long
        get() = dataBytesWritten / (2L * channels)

    override fun close() {
        if (closed) return
        closed = true
        out.flush()
        out.close()
        WavUtils.patchWavHeader(file, dataBytesWritten, sampleRate, channels, 16)
    }
}

object WavUtils {

    fun patchWavHeader(
        file: File,
        dataBytes: Long,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int
    ) {
        val byteRate = sampleRate.toLong() * channels * (bitsPerSample / 8)
        val blockAlign = (channels * (bitsPerSample / 8)).toShort()
        val riffChunkSize = (36L + dataBytes).coerceAtMost(0xFFFFFFFFL).toInt()
        val dataChunkSize = dataBytes.coerceAtMost(0xFFFFFFFFL).toInt()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffChunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1) // AudioFormat 1 = PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate.toInt())
            putShort(blockAlign)
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataChunkSize)
        }

        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(header.array())
        }
    }

    data class WavHeaderInfo(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val audioFormat: Int, // 1=PCM, 3=IEEE float
        val dataOffset: Long,
        val dataSize: Long
    ) {
        val totalFrames: Long
            get() {
                val frameBytes = channels.toLong() * (bitsPerSample / 8).coerceAtLeast(1)
                return if (frameBytes > 0) dataSize / frameBytes else 0L
            }

        val durationMs: Long
            get() = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate else 0L
    }

    fun parseWavHeader(file: File): WavHeaderInfo? {
        if (!file.exists() || file.length() < 44L) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val riff = ByteArray(12)
                if (raf.read(riff) != 12) return null
                val riffId = String(riff, 0, 4, Charsets.US_ASCII)
                val waveId = String(riff, 8, 4, Charsets.US_ASCII)
                if (riffId != "RIFF" || waveId != "WAVE") return null

                var sampleRate = 0
                var channels = 1
                var bitsPerSample = 16
                var audioFormat = 1
                var dataOffset = -1L
                var dataSize = 0L

                val chunkHeader = ByteArray(8)
                val bb = ByteBuffer.wrap(chunkHeader).order(ByteOrder.LITTLE_ENDIAN)

                while (raf.filePointer + 8 <= raf.length()) {
                    if (raf.read(chunkHeader) != 8) break
                    val chunkId = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                    val chunkSize = bb.getInt(4).toLong() and 0xFFFFFFFFL
                    val chunkStart = raf.filePointer

                    if (chunkId == "fmt " && chunkSize >= 16) {
                        val fmt = ByteArray(16)
                        raf.readFully(fmt)
                        val fbb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                        audioFormat = fbb.getShort(0).toInt() and 0xFFFF
                        channels = (fbb.getShort(2).toInt() and 0xFFFF).coerceAtLeast(1)
                        sampleRate = fbb.getInt(4)
                        bitsPerSample = fbb.getShort(14).toInt() and 0xFFFF
                    } else if (chunkId == "data") {
                        dataOffset = chunkStart
                        dataSize = chunkSize.coerceAtMost(raf.length() - chunkStart)
                        break
                    }

                    val next = chunkStart + chunkSize + (chunkSize and 1L)
                    if (next <= chunkStart || next > raf.length()) break
                    raf.seek(next)
                }

                if (sampleRate > 0 && dataOffset >= 0 && dataSize > 0) {
                    WavHeaderInfo(sampleRate, channels, bitsPerSample, audioFormat, dataOffset, dataSize)
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Reads a slice of mono float samples [-1, 1] from a 16-bit mono WAV file without loading whole file.
     */
    fun readMonoPcm16Slice(file: File, header: WavHeaderInfo, startSample: Long, count: Int): FloatArray {
        val available = (header.totalFrames - startSample).coerceAtLeast(0L)
        val toRead = minOf(count.toLong(), available).toInt()
        if (toRead <= 0) return FloatArray(0)

        val bytes = ByteArray(toRead * 2)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(header.dataOffset + startSample * 2L)
            var read = 0
            while (read < bytes.size) {
                val n = raf.read(bytes, read, bytes.size - read)
                if (n <= 0) break
                read += n
            }
        }
        val out = FloatArray(toRead)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until toRead) {
            out[i] = bb.short / 32768.0f
        }
        return out
    }

    /**
     * Computes a compact peak envelope directly from a 16-bit mono WAV file on disk.
     * Very low memory footprint even for multi-hour audio files.
     */
    fun extractWaveformPeaks(file: File, barCount: Int = 96): FloatArray {
        val header = parseWavHeader(file) ?: return FloatArray(barCount)
        val totalFrames = header.totalFrames
        if (totalFrames <= 0L) return FloatArray(barCount)

        val peaks = FloatArray(barCount)
        val framesPerBar = maxOf(1L, totalFrames / barCount)
        val bytesPerSample = maxOf(1, header.bitsPerSample / 8)
        val frameSize = bytesPerSample * header.channels
        val buf = ByteArray(8192)

        RandomAccessFile(file, "r").use { raf ->
            for (bar in 0 until barCount) {
                val startFrame = bar * framesPerBar
                val sampleWindow = minOf(framesPerBar, 1024L).toInt()
                val byteOffset = header.dataOffset + startFrame * frameSize
                if (byteOffset >= file.length()) break
                raf.seek(byteOffset)
                val wantBytes = minOf(buf.size, sampleWindow * frameSize)
                val readBytes = raf.read(buf, 0, wantBytes)
                if (readBytes <= 0) break

                var maxAmp = 0f
                if (bytesPerSample == 2) {
                    var pos = 0
                    while (pos + 1 < readBytes) {
                        val s = ((buf[pos + 1].toInt() shl 8) or (buf[pos].toInt() and 0xFF)).toShort()
                        val a = abs(s / 32768f)
                        if (a > maxAmp) maxAmp = a
                        pos += frameSize
                    }
                }
                peaks[bar] = maxAmp.coerceIn(0f, 1f)
            }
        }
        val globalMax = peaks.maxOrNull()?.takeIf { it > 0.05f } ?: 1f
        return FloatArray(barCount) { i -> (peaks[i] / globalMax).coerceIn(0.04f, 1f) }
    }

    /**
     * Exports a 48 kHz WAV file to Music/LavaSR (or Downloads/LavaSR) via MediaStore.
     */
    fun exportToMediaStore(
        context: Context,
        sourceWav: File,
        displayName: String,
        saveToDownloads: Boolean = false
    ): Result<Uri> = runCatching {
        val resolver = context.contentResolver
        val safeName = if (displayName.endsWith(".wav", ignoreCase = true)) displayName else "$displayName.wav"

        val collection: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (saveToDownloads) {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val subDir = if (saveToDownloads) {
                    "${Environment.DIRECTORY_DOWNLOADS}/LavaSR"
                } else {
                    "${Environment.DIRECTORY_MUSIC}/LavaSR"
                }
                put(MediaStore.MediaColumns.RELATIVE_PATH, subDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(collection, values)
            ?: error("MediaStore-এ ফাইল তৈরি করা যায়নি")

        try {
            resolver.openOutputStream(uri)?.use { dst ->
                FileInputStream(sourceWav).use { src ->
                    src.copyTo(dst, bufferSize = 32 * 1024)
                }
            } ?: error("আউটপুট স্ট্রিম খোলা যায়নি")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
            }
            uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun createShareIntent(context: Context, wavFile: File, title: String): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            wavFile
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
