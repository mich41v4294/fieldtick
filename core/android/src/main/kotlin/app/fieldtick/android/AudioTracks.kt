package app.fieldtick.android

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/** Smallest buffer, in bytes, the system accepts for a mono 32-bit float track at [sampleRate]. */
fun monoFloatMinBufferBytes(sampleRate: Int): Int =
    AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)

/**
 * A mono 32-bit float [AudioTrack] for the tick, earcon and alarm sounds (phone and watch share it): sonification content,
 * the given [usage], [mode] (`MODE_STREAM` / `MODE_STATIC`) and [bufferBytes]. [performanceMode] is left to the system when null.
 * Throws what [AudioTrack.Builder.build] throws; the caller checks `state` and releases.
 */
fun monoFloatTrack(
    sampleRate: Int,
    usage: Int,
    mode: Int,
    bufferBytes: Int,
    performanceMode: Int? = null,
): AudioTrack {
    val builder = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setTransferMode(mode)
        .setBufferSizeInBytes(bufferBytes)
    performanceMode?.let { builder.setPerformanceMode(it) }
    return builder.build()
}
