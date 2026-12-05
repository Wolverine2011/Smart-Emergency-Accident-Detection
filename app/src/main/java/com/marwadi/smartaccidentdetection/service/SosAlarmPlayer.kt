package com.marwadi.smartaccidentdetection.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/** Four bundled synthesized alarm patterns. Does not need internet or ringtone files. */
class SosAlarmPlayer(context: Context) {
    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var track: AudioTrack? = null
    private var previousVolume: Int? = null
    private var raisedVolume: Int? = null
    private var focus: AudioFocusRequest? = null

    @Synchronized
    fun start(choice: String, boostVolume: Boolean = true): Boolean {
        stop()
        return try {
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            if (boostVolume && !audio.isVolumeFixed) {
                try {
                    val old = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                    val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                    audio.setStreamVolume(AudioManager.STREAM_ALARM, maximum, 0)
                    previousVolume = old
                    raisedVolume = maximum
                } catch (_: SecurityException) { /* Device policy may control alarm volume. */ }
            }
            focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes).setOnAudioFocusChangeListener { }.build()
            focus?.let { audio.requestAudioFocus(it) }
            val rate = 22_050
            val samples = ShortArray(rate * 2)
            var phase = 0.0
            samples.indices.forEach { i ->
                val time = i.toDouble() / rate
                val frequency = when (choice) {
                    "emergency" -> if ((time * 4).toInt() % 2 == 0) 960.0 else 640.0
                    "beep" -> 1100.0
                    "alarm" -> if ((time * 2).toInt() % 2 == 0) 740.0 else 980.0
                    else -> 850.0 + 350.0 * sin(2 * PI * time)
                }
                phase += 2 * PI * frequency / rate
                val envelope = if (choice == "beep" && (time * 4) % 1.0 > 0.6) 0.0 else 0.82
                samples[i] = (sin(phase) * envelope * Short.MAX_VALUE).toInt().toShort()
            }
            val player = AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(samples.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
            track = player
            // A static track is in STATE_NO_STATIC_DATA until its first successful write.
            check(player.write(samples, 0, samples.size) == samples.size)
            check(player.state == AudioTrack.STATE_INITIALIZED)
            check(player.setLoopPoints(0, samples.size, -1) == AudioTrack.SUCCESS)
            player.play()
            true
        } catch (error: Exception) {
            android.util.Log.e("SosAlarmPlayer", "Could not start countdown audio", error)
            stop()
            false
        }
    }

    @Synchronized
    fun stop() {
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
        focus?.let { runCatching { audio.abandonAudioFocusRequest(it) } }
        focus = null
        previousVolume?.let { original ->
            runCatching {
                // Respect a volume adjustment made by the user while the alarm was playing.
                if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == raisedVolume) {
                    audio.setStreamVolume(AudioManager.STREAM_ALARM, original, 0)
                }
            }
        }
        previousVolume = null
        raisedVolume = null
    }
}

/** Shares one alarm between the foreground service and its countdown screen. */
object SosAlarmController {
    private var player: SosAlarmPlayer? = null
    private var activeEvent: String? = null

    @Synchronized
    fun start(context: Context, choice: String, eventId: String): Boolean {
        if (activeEvent == eventId && player != null) return true
        player?.stop()
        val next = SosAlarmPlayer(context)
        val success = next.start(choice)
        player = next.takeIf { success }
        activeEvent = eventId.takeIf { success }
        return success
    }

    @Synchronized
    fun stop(eventId: String) {
        if (activeEvent != eventId) return
        player?.stop()
        player = null
        activeEvent = null
    }
}
