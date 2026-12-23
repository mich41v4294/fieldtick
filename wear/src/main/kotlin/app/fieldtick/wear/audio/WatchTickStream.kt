package app.fieldtick.wear.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import app.fieldtick.wear.LiveStore
import app.fieldtick.wear.logic.WatchSonifier

/**
 * Geiger ticks on the watch: one streaming [AudioTrack] fed by a render thread running a [WatchSonifier], which
 * re-reads the newest live frame every 500 ms of audio.
 *
 * Battery: it exists only while [WatchAudio] says ticks should play (EVERYTHING mode, live survey) and is torn
 * down otherwise; the track uses the power-saving (deep-buffer) path with 20 ms blocks, since ticks derived from
 * 1 Hz data gain nothing from low latency. `USAGE_MEDIA`, so it follows the watch's media volume (and plays in
 * earbuds paired to the watch).
 */
class WatchTickStream(context: Context) {
    private val am = context.applicationContext.getSystemService(AudioManager::class.java)
    private val sampleRate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.takeIf { it in 8_000..192_000 } ?: 48_000
    @Volatile private var running = false
    @Volatile private var track: AudioTrack? = null
    private var thread: Thread? = null

    val isAlive: Boolean get() = running && thread?.isAlive == true

    fun start() {
        if (running) return
        running = true
        thread = Thread(::loop, "FieldTickWatchTicks").also { it.start() }
    }

    fun stop() {
        running = false
        runCatching { track?.pause() } // unblocks a blocking write
        thread?.let { t ->
            t.interrupt()
            runCatching { t.join(1_000) }
        }
        thread = null
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val block = sampleRate / 50 // 20 ms
        val buf = FloatArray(block)
        val sonifier = WatchSonifier(sampleRate)
        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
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
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
                .setBufferSizeInBytes(maxOf(block * 4 * 8, AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)))
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "watch tick track failed", e)
            running = false
            return
        }
        track = t
        try {
            t.play()
            while (running) {
                sonifier.render(buf, block) { LiveStore.frame to LiveStore.ageMs() }
                if (t.write(buf, 0, block, AudioTrack.WRITE_BLOCKING) < 0) break
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.w(TAG, "watch tick render failed", e)
        } finally {
            running = false
            track = null
            runCatching { t.pause(); t.flush(); t.stop() }
            t.release()
        }
    }

    private companion object {
        const val TAG = "FieldTickAudio"
    }
}
