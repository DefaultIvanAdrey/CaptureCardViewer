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
 * Plays the capture card's USB audio input through the phone's current output.
 * Refuses to start without a USB audio input so the built-in mic is never looped back.
 */
class AudioPassthrough(context: Context) {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    @Volatile private var running = false
    private var thread: Thread? = null

    val isRunning get() = running

    private fun findUsbInput(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }

    @SuppressLint("MissingPermission") // Caller checks RECORD_AUDIO first.
    fun start(): Boolean {
        if (running) return true
        val input = findUsbInput() ?: return false

        val rates = input.sampleRates
        val rate = when {
            rates.isEmpty() || 48000 in rates -> 48000
            else -> rates.max()
        }
        val stereo = input.channelCounts.isEmpty() || input.channelCounts.any { it >= 2 }
        val chIn = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val chOut = if (stereo) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val enc = AudioFormat.ENCODING_PCM_16BIT

        val minIn = AudioRecord.getMinBufferSize(rate, chIn, enc)
        val minOut = AudioTrack.getMinBufferSize(rate, chOut, enc)
        if (minIn <= 0 || minOut <= 0) return false

        val record = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, chIn, enc, minIn * 2)
        } catch (e: Exception) {
            return false
        }
        record.setPreferredDevice(input)
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setEncoding(enc)
                        .setChannelMask(chOut)
                        .build()
                )
                .setBufferSizeInBytes(minOut * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } catch (e: Exception) {
            record.release()
            return false
        }

        running = true
        thread = Thread({
            val buf = ShortArray(minIn / 2)
            try {
                record.startRecording()
                track.play()
                while (running) {
                    val n = record.read(buf, 0, buf.size)
                    if (n > 0) track.write(buf, 0, n) else if (n < 0) break
                }
            } catch (_: Exception) {
            } finally {
                runCatching { record.stop() }
                record.release()
                runCatching { track.stop() }
                track.release()
                running = false
            }
        }, "AudioPassthrough").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        return true
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }
}
