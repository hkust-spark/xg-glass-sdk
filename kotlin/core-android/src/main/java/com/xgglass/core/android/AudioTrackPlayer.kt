package com.xgglass.core.android

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import com.xgglass.core.AudioEncoding
import com.xgglass.core.GlassesError
import com.xgglass.core.PcmFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Play [data] and return once it has been heard.
 *
 * With [interrupt], whatever [playback] is still playing is stopped first; without it, clips mix.
 */
suspend fun playPcmViaAudioTrack(
    data: ByteArray,
    format: PcmFormat,
    usageAttributes: Int,
    interrupt: Boolean,
    legacyStreamType: Int? = null,
    preferredDevice: AudioDeviceInfo? = null,
    unsupportedOpusMessage: String = "playAudio: OPUS not supported",
    uninitializedMessage: String = "AudioTrack not initialized",
    bufferSizeInBytes: (Int) -> Int = { it.coerceAtLeast(1024) },
    fallbackToLegacyStream: Boolean = false,
    checkInitialized: Boolean = true,
    playback: PcmPlayback = PcmPlayback(),
): Result<Unit> {
    if (interrupt) playback.stop()
    return playback.track {
        playPcm(
            data, format, usageAttributes, legacyStreamType, preferredDevice, unsupportedOpusMessage,
            uninitializedMessage, bufferSizeInBytes, fallbackToLegacyStream, checkInitialized,
        )
    }
}

private suspend fun playPcm(
    data: ByteArray,
    format: PcmFormat,
    usageAttributes: Int,
    legacyStreamType: Int?,
    preferredDevice: AudioDeviceInfo?,
    unsupportedOpusMessage: String,
    uninitializedMessage: String,
    bufferSizeInBytes: (Int) -> Int,
    fallbackToLegacyStream: Boolean,
    checkInitialized: Boolean,
): Result<Unit> {
    val sampleRate = format.sampleRateHz
    val channels = format.channelCount
    val channelMask = if (channels <= 1) {
        android.media.AudioFormat.CHANNEL_OUT_MONO
    } else {
        android.media.AudioFormat.CHANNEL_OUT_STEREO
    }
    val encoding = when (format.encoding) {
        AudioEncoding.PCM_S16_LE -> android.media.AudioFormat.ENCODING_PCM_16BIT
        AudioEncoding.PCM_S8 -> android.media.AudioFormat.ENCODING_PCM_8BIT
        AudioEncoding.OPUS -> return Result.failure(GlassesError.Unsupported(unsupportedOpusMessage))
        AudioEncoding.LC3 -> return Result.failure(GlassesError.Unsupported("playAudio: LC3 not supported"))
    }
    val playbackData = if (format.encoding == AudioEncoding.PCM_S8) convertPcm8Signedness(data) else data

    val minBuffer = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding)
    val bufferSize = bufferSizeInBytes(minBuffer)

    return try {
        val track = buildAudioTrack(
            sampleRate = sampleRate,
            channelMask = channelMask,
            encoding = encoding,
            usageAttributes = usageAttributes,
            legacyStreamType = legacyStreamType,
            bufferSize = bufferSize,
            fallbackToLegacyStream = fallbackToLegacyStream,
        )

        if (checkInitialized && track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return Result.failure(GlassesError.Transport(uninitializedMessage))
        }

        try {
            if (preferredDevice != null) {
                runCatching { track.preferredDevice = preferredDevice }
            }
            track.play()
            // write() blocks while the buffer drains, so keep it off the caller's (often main) thread.
            withContext(Dispatchers.IO) {
                var written = 0
                while (written < playbackData.size) {
                    ensureActive()
                    val n = track.write(playbackData, written, minOf(4096, playbackData.size - written))
                    if (n <= 0) throw GlassesError.Transport("AudioTrack.write failed: $n")
                    written += n
                }
            }
            val bytesPerSample = if (encoding == android.media.AudioFormat.ENCODING_PCM_16BIT) 2 else 1
            val totalFrames = playbackData.size.toLong() / (channels.coerceAtLeast(1) * bytesPerSample)
            // The head position is an unsigned 32-bit frame counter.
            val playedFrames = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            delay(remainingPlaybackMs(totalFrames, playedFrames, sampleRate) + 200L)
        } finally {
            runCatching { track.stop() }
            track.release()
        }

        Result.success(Unit)
    } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/** Time left to play once everything is written; most of a long clip has already been heard by then. */
internal fun remainingPlaybackMs(totalFrames: Long, playedFrames: Long, sampleRate: Int): Long {
    if (sampleRate <= 0) return 0L
    return (totalFrames - playedFrames).coerceIn(0L, totalFrames.coerceAtLeast(0L)) * 1000L / sampleRate
}

fun rayNeoPcmBufferSize(minBuffer: Int): Int {
    return max(minBuffer.coerceAtLeast(0), 8 * 1024)
}

private fun buildAudioTrack(
    sampleRate: Int,
    channelMask: Int,
    encoding: Int,
    usageAttributes: Int,
    legacyStreamType: Int?,
    bufferSize: Int,
    fallbackToLegacyStream: Boolean,
): AudioTrack {
    val builder = {
        val attrs = AudioAttributes.Builder()
            .setUsage(usageAttributes)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        if (legacyStreamType != null) {
            attrs.setLegacyStreamType(legacyStreamType)
        }
        AudioTrack.Builder()
            .setAudioAttributes(attrs.build())
            .setAudioFormat(
                android.media.AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .setEncoding(encoding)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferSize)
            .build()
    }

    if (!fallbackToLegacyStream) {
        return builder()
    }

    return runCatching { builder() }.getOrElse {
        @Suppress("DEPRECATION")
        AudioTrack(
            legacyStreamType ?: AudioManager.STREAM_MUSIC,
            sampleRate,
            channelMask,
            encoding,
            bufferSize,
            AudioTrack.MODE_STREAM,
        )
    }
}
