package com.example.audio

import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Dual synchronized A/B MediaPlayer (Original vs. Enhanced 48 kHz WAV).
 * Both tracks play in lockstep; switching A/B flips output volume instantaneously
 * at the exact same timestamp with zero reload stutter.
 */
class SyncedAbPlayer {

    private var originalPlayer: MediaPlayer? = null
    private var enhancedPlayer: MediaPlayer? = null
    private var syncJob: Job? = null

    private var showEnhanced = true
    private var isLooping = false
    private var durationMs = 0L

    fun prepare(
        originalWav: File,
        enhancedWav: File,
        onPrepared: (durationMs: Long) -> Unit,
        onError: (String) -> Unit
    ) {
        release()
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val orig = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(originalWav.absolutePath)
                isLooping = this@SyncedAbPlayer.isLooping
                prepare()
            }
            val enh = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(enhancedWav.absolutePath)
                isLooping = this@SyncedAbPlayer.isLooping
                prepare()
            }

            originalPlayer = orig
            enhancedPlayer = enh
            durationMs = minOf(orig.duration.toLong(), enh.duration.toLong()).coerceAtLeast(1L)
            applyVolumes()
            onPrepared(durationMs)
        } catch (e: Exception) {
            release()
            onError("A/B প্লেয়ার লোড করা যায়নি: ${e.localizedMessage ?: "অজানা ত্রুটি"}")
        }
    }

    fun play(
        scope: CoroutineScope,
        onProgress: (positionMs: Long, isPlaying: Boolean) -> Unit
    ) {
        val orig = originalPlayer ?: return
        val enh = enhancedPlayer ?: return

        val anchor = enh.currentPosition.coerceIn(0, durationMs.toInt())
        try { orig.seekTo(anchor) } catch (_: Exception) {}
        try { enh.seekTo(anchor) } catch (_: Exception) {}
        applyVolumes()

        orig.start()
        enh.start()

        startSyncLoop(scope, onProgress)
    }

    fun pause() {
        syncJob?.cancel()
        syncJob = null
        try { if (originalPlayer?.isPlaying == true) originalPlayer?.pause() } catch (_: Exception) {}
        try { if (enhancedPlayer?.isPlaying == true) enhancedPlayer?.pause() } catch (_: Exception) {}
    }

    fun toggleTrack(enhanced: Boolean) {
        showEnhanced = enhanced
        applyVolumes()
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceIn(0L, durationMs).toInt()
        try { originalPlayer?.seekTo(target) } catch (_: Exception) {}
        try { enhancedPlayer?.seekTo(target) } catch (_: Exception) {}
    }

    fun setLooping(loop: Boolean) {
        isLooping = loop
        try { originalPlayer?.isLooping = loop } catch (_: Exception) {}
        try { enhancedPlayer?.isLooping = loop } catch (_: Exception) {}
    }

    private fun applyVolumes() {
        if (showEnhanced) {
            originalPlayer?.setVolume(0f, 0f)
            enhancedPlayer?.setVolume(1f, 1f)
        } else {
            originalPlayer?.setVolume(1f, 1f)
            enhancedPlayer?.setVolume(0f, 0f)
        }
    }

    private fun startSyncLoop(
        scope: CoroutineScope,
        onProgress: (positionMs: Long, isPlaying: Boolean) -> Unit
    ) {
        syncJob?.cancel()
        syncJob = scope.launch {
            while (isActive) {
                val orig = originalPlayer ?: break
                val enh = enhancedPlayer ?: break
                val playing = try { enh.isPlaying || orig.isPlaying } catch (_: Exception) { false }
                if (!playing) {
                    onProgress(0L, false)
                    break
                }

                val posEnh = enh.currentPosition.toLong()
                val posOrig = orig.currentPosition.toLong()
                // Drift correction keeps both tracks phase-aligned within ~40ms
                if (kotlin.math.abs(posEnh - posOrig) > 40L) {
                    val master = if (showEnhanced) posEnh else posOrig
                    try {
                        if (showEnhanced) orig.seekTo(master.toInt())
                        else enh.seekTo(master.toInt())
                    } catch (_: Exception) {}
                }

                val displayPos = (if (showEnhanced) posEnh else posOrig).coerceIn(0L, durationMs)
                onProgress(displayPos, true)
                delay(45L)
            }
        }
    }

    fun release() {
        syncJob?.cancel()
        syncJob = null
        try { originalPlayer?.stop() } catch (_: Exception) {}
        try { originalPlayer?.release() } catch (_: Exception) {}
        try { enhancedPlayer?.stop() } catch (_: Exception) {}
        try { enhancedPlayer?.release() } catch (_: Exception) {}
        originalPlayer = null
        enhancedPlayer = null
        durationMs = 0L
    }
}
