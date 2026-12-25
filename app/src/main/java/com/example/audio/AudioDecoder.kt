package com.example.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * FFmpeg-free streaming audio decoder converting WAV, MP3, M4A, OGG, AAC, FLAC
 * to mono 16-bit PCM WAV working files on disk (memory-safe for 4 GB RAM devices).
 */
class AudioDecoder(private val context: Context) {

    private val workDir: File
        get() = File(context.cacheDir, "audio").apply { mkdirs() }

    suspend fun decodeFromUri(uri: Uri): Result<AudioInputInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val (displayName, sizeBytes) = queryFileMetadata(uri)
            val ext = displayName.substringAfterLast('.', "audio").uppercase()

            // Stage a temporary copy only if needed by RandomAccessFile (WAV fast-path) or extractor reliability
            val stagedFile = File(workDir, "staged_input_${System.currentTimeMillis()}.bin")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(stagedFile).use { output ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                }
            } ?: error("অডিও ফাইল পড়া যায়নি")

            val outputWav = File(workDir, "decoded_original.wav")
            if (outputWav.exists()) outputWav.delete()

            try {
                val wavHeader = WavUtils.parseWavHeader(stagedFile)
                val decodeResult = if (wavHeader != null && (wavHeader.audioFormat == 1 || wavHeader.audioFormat == 3)) {
                    decodeWavToMono16(stagedFile, wavHeader, outputWav)
                } else {
                    decodeViaMediaCodec(stagedFile, outputWav)
                }

                val peaks = WavUtils.extractWaveformPeaks(outputWav, barCount = 96)
                val finalHeader = WavUtils.parseWavHeader(outputWav)
                    ?: error("ডিকোড করা WAV ফাইল যাচাই করা যায়নি")

                AudioInputInfo(
                    displayName = displayName,
                    sourceFormat = ext,
                    originalSampleRate = decodeResult.originalSampleRate,
                    originalChannels = decodeResult.originalChannels,
                    durationMs = finalHeader.durationMs,
                    sizeBytes = if (sizeBytes > 0) sizeBytes else stagedFile.length(),
                    decodedWavFile = outputWav,
                    waveformPeaks = peaks
                )
            } finally {
                if (stagedFile.exists()) stagedFile.delete()
            }
        }
    }

    suspend fun loadFromWavFile(
        wavFile: File,
        displayName: String = wavFile.name
    ): Result<AudioInputInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val header = WavUtils.parseWavHeader(wavFile)
                ?: error("রেকর্ড করা WAV ফাইল পড়া যায়নি")
            val peaks = WavUtils.extractWaveformPeaks(wavFile, barCount = 96)
            AudioInputInfo(
                displayName = displayName,
                sourceFormat = "WAV",
                originalSampleRate = header.sampleRate,
                originalChannels = header.channels,
                durationMs = header.durationMs,
                sizeBytes = wavFile.length(),
                decodedWavFile = wavFile,
                waveformPeaks = peaks
            )
        }
    }

    private data class DecodeMeta(
        val originalSampleRate: Int,
        val originalChannels: Int
    )

    private fun decodeWavToMono16(
        srcFile: File,
        header: WavUtils.WavHeaderInfo,
        dstWav: File
    ): DecodeMeta {
        val sampleRate = header.sampleRate.coerceIn(8_000, 96_000)
        val channels = header.channels.coerceAtLeast(1)
        val bits = header.bitsPerSample
        val bytesPerSample = (bits / 8).coerceAtLeast(1)
        val frameSize = bytesPerSample * channels
        val chunkFrames = 4096
        val byteBuf = ByteArray(chunkFrames * frameSize)
        val floatOut = FloatArray(chunkFrames)

        StreamingWavWriter(dstWav, sampleRate = sampleRate, channels = 1).use { writer ->
            RandomAccessFile(srcFile, "r").use { raf ->
                raf.seek(header.dataOffset)
                var remainingBytes = header.dataSize
                while (remainingBytes > 0L) {
                    val toRead = minOf(remainingBytes, byteBuf.size.toLong()).toInt()
                    val read = raf.read(byteBuf, 0, toRead)
                    if (read <= 0) break
                    remainingBytes -= read

                    val framesRead = read / frameSize
                    for (f in 0 until framesRead) {
                        var monoSum = 0f
                        val frameOffset = f * frameSize
                        for (ch in 0 until channels) {
                            val pos = frameOffset + ch * bytesPerSample
                            val sample = when {
                                header.audioFormat == 3 && bits == 32 -> {
                                    Float.fromBits(
                                        (byteBuf[pos].toInt() and 0xFF) or
                                            ((byteBuf[pos + 1].toInt() and 0xFF) shl 8) or
                                            ((byteBuf[pos + 2].toInt() and 0xFF) shl 16) or
                                            ((byteBuf[pos + 3].toInt() and 0xFF) shl 24)
                                    )
                                }
                                bits == 8 -> {
                                    ((byteBuf[pos].toInt() and 0xFF) - 128) / 128f
                                }
                                bits == 16 -> {
                                    val s = ((byteBuf[pos + 1].toInt() shl 8) or
                                        (byteBuf[pos].toInt() and 0xFF)).toShort()
                                    s / 32768f
                                }
                                bits == 24 -> {
                                    var v = (byteBuf[pos].toInt() and 0xFF) or
                                        ((byteBuf[pos + 1].toInt() and 0xFF) shl 8) or
                                        ((byteBuf[pos + 2].toInt() and 0xFF) shl 16)
                                    if (v and 0x800000 != 0) v = v or -0x1000000
                                    v / 8388608f
                                }
                                bits == 32 -> {
                                    val v = (byteBuf[pos].toInt() and 0xFF) or
                                        ((byteBuf[pos + 1].toInt() and 0xFF) shl 8) or
                                        ((byteBuf[pos + 2].toInt() and 0xFF) shl 16) or
                                        ((byteBuf[pos + 3].toInt() and 0xFF) shl 24)
                                    v / 2147483648f
                                }
                                else -> 0f
                            }
                            monoSum += sample
                        }
                        floatOut[f] = (monoSum / channels).coerceIn(-1f, 1f)
                    }
                    writer.writeFloatSamples(floatOut, 0, framesRead)
                }
            }
        }
        return DecodeMeta(sampleRate, channels)
    }

    private fun decodeViaMediaCodec(srcFile: File, dstWav: File): DecodeMeta {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(srcFile.absolutePath)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = format
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) {
                error("ফাইলে কোনো অডিও ট্র্যাক পাওয়া যায়নি")
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                44_100
            }
            var channelCount = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val timeoutUs = 10_000L

            var writer: StreamingWavWriter? = null
            try {
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(timeoutUs)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val read = extractor.readSampleData(inBuf, 0)
                                if (read < 0) {
                                    codec.queueInputBuffer(
                                        inIdx, 0, 0, 0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    inputDone = true
                                } else {
                                    val pts = extractor.sampleTime.coerceAtLeast(0L)
                                    codec.queueInputBuffer(inIdx, 0, read, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                            if (writer == null) {
                                writer = StreamingWavWriter(dstWav, sampleRate = sampleRate, channels = 1)
                            }
                        }
                        outIdx >= 0 -> {
                            if (writer == null) {
                                writer = StreamingWavWriter(dstWav, sampleRate = sampleRate, channels = 1)
                            }
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val monoChunk = downmixBufferToMonoFloat(outBuf, channelCount, pcmEncoding)
                                if (monoChunk.isNotEmpty()) {
                                    writer.writeFloatSamples(monoChunk)
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            } finally {
                writer?.close()
            }

            return DecodeMeta(sampleRate, channelCount)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private fun downmixBufferToMonoFloat(
        buffer: ByteBuffer,
        channels: Int,
        encoding: Int
    ): FloatArray {
        val dup = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        val ch = channels.coerceAtLeast(1)
        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val fb = dup.asFloatBuffer()
                val totalFloats = fb.remaining()
                val frames = totalFloats / ch
                val out = FloatArray(frames)
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until ch) sum += fb.get(f * ch + c)
                    out[f] = (sum / ch).coerceIn(-1f, 1f)
                }
                out
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val frames = dup.remaining() / ch
                val out = FloatArray(frames)
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until ch) sum += ((dup.get(f * ch + c).toInt() and 0xFF) - 128) / 128f
                    out[f] = (sum / ch).coerceIn(-1f, 1f)
                }
                out
            }
            else -> {
                val sb = dup.asShortBuffer()
                val frames = sb.remaining() / ch
                val out = FloatArray(frames)
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until ch) sum += sb.get(f * ch + c) / 32768f
                    out[f] = (sum / ch).coerceIn(-1f, 1f)
                }
                out
            }
        }
    }

    private fun queryFileMetadata(uri: Uri): Pair<String, Long> {
        var name = "audio_input"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        return name to size
    }
}
