package io.github.defaultivanadrey.capturecardviewer

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder

/**
 * UAC pass-through: reads the capture card's USB audio input and plays it on the current
 * output with no echo cancel / noise suppression / AGC (AudioSource.UNPROCESSED when available).
 * Only USB inputs are ever used, so the phone mic is never looped back.
 */
class AudioPassthrough(context: Context) {

    private val am = context.getSystemService(AudioManager::class.java)
    @Volatile private var running = false
    @Volatile private var gain = 1f
    @Volatile private var track: AudioTrack? = null
    private var thread: Thread? = null

    var sampleRate = 0; private set
    var channels = 0; private set
    var inputName: String? = null; private set
    val isRunning get() = running

    fun usbInputs(): List<AudioDeviceInfo> =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }

    /** Volume 0..1, applied in-app (independent of system volume). */
    fun setVolume(v: Float) {
        gain = v.coerceIn(0f, 1f)
        runCatching { track?.setVolume(gain) }
    }

    /**
     * @param preferredId AudioDeviceInfo id, or null to auto-pick (matching [cardName] if possible).
     * @return false if no usable USB input exists.
     */
    @SuppressLint("MissingPermission") // caller checks RECORD_AUDIO
    fun start(preferredId: Int?, cardName: String?): Boolean {
        stop()
        val inputs = usbInputs()
        val input = inputs.firstOrNull { it.id == preferredId }
            ?: inputs.firstOrNull { cardName != null && it.productName?.toString()?.contains(cardName, true) == true }
            ?: inputs.firstOrNull()
            ?: return false

        val rates = input.sampleRates
        val rate = if (rates.isEmpty() || 48000 in rates) 48000 else rates.max()
        val stereo = input.channelCounts.isEmpty() || input.channelCounts.any { it >= 2 }
        val chIn = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val chOut = if (stereo) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val enc = AudioFormat.ENCODING_PCM_16BIT

        val minIn = AudioRecord.getMinBufferSize(rate, chIn, enc)
        val minOut = AudioTrack.getMinBufferSize(rate, chOut, enc)
        if (minIn <= 0 || minOut <= 0) return false

        val source = if (android.os.Build.VERSION.SDK_INT >= 24) MediaRecorder.AudioSource.UNPROCESSED
                     else MediaRecorder.AudioSource.MIC
        val record = runCatching { AudioRecord(source, rate, chIn, enc, minIn * 2) }
            .recoverCatching { AudioRecord(MediaRecorder.AudioSource.MIC, rate, chIn, enc, minIn * 2) }
            .getOrNull() ?: return false
        record.setPreferredDevice(input)
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); return false }

        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(rate).setEncoding(enc).setChannelMask(chOut).build()
                )
                .setBufferSizeInBytes(minOut * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        }.getOrNull() ?: run { record.release(); return false }
        t.setVolume(gain)

        track = t
        sampleRate = rate
        channels = if (stereo) 2 else 1
        inputName = input.productName?.toString()
        running = true
        thread = Thread({
            val buf = ShortArray(minIn / 2)
            try {
                record.startRecording()
                t.play()
                while (running) {
                    val n = record.read(buf, 0, buf.size)
                    if (n > 0) t.write(buf, 0, n) else if (n < 0) break
                }
            } catch (_: Exception) {
            } finally {
                runCatching { record.stop() }; record.release()
                runCatching { t.stop() }; t.release()
                track = null
                running = false
            }
        }, "UacPassthrough").apply { priority = Thread.MAX_PRIORITY; start() }
        return true
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }
}
