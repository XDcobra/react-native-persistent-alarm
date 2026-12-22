package com.persistentalarm.ring

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import com.persistentalarm.core.Sound
import com.persistentalarm.engine.AlertContent
import com.persistentalarm.notify.Channels
import kotlin.math.PI
import kotlin.math.sin

/**
 * Plays the alarm sound in a loop and vibrates.
 *
 * It tries the sound of the item, the alarm sound of the phone, the ringtone and in the end a tone
 * it generates itself. Loading a sound can take long, so that happens on its own thread.
 */
internal class RingPlayer(
  private val context: Context,
  /** Something is different from what was asked for, but it still rings. */
  private val onDegraded: (reason: String) -> Unit,
  /** No sound is possible. */
  private val onFailure: (reason: String) -> Unit,
) {
  private val thread = HandlerThread("persistent-alarm-ring").apply { start() }
  private val handler = Handler(thread.looper)
  private val audio = context.getSystemService(AudioManager::class.java)
  private val vibrator: Vibrator? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
      @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
    }

  private var player: MediaPlayer? = null
  private var tone: AudioTrack? = null
  private var focus: AudioFocusRequest? = null
  private var prepareLimit: Runnable? = null
  @Volatile private var released = false
  @Volatile private var audible = false

  private val watchdogHandler = Handler(Looper.getMainLooper())
  private val watchdog = Runnable {
    if (!released && !audible) {
      Log.e(TAG, "The sound did not start in time")
      onFailure("sound-failed")
    }
  }

  /** Call this once. The next item gets a new player. */
  fun start(content: AlertContent) {
    // Vibrating does not wait for the thread, so the end of one player cannot stop the next one.
    if (content.vibrate) guarded("vibrate") { vibrate() }
    if (content.sound == Sound.Silent) return
    // Reading a sound of another app can hang, and then nothing on the thread would notice.
    watchdogHandler.postDelayed(watchdog, AUDIBLE_LIMIT_MILLIS)
    handler.post { if (!released) startSound(content.sound) }
  }

  /** Silence. The player cannot be used afterwards. */
  fun release() {
    released = true
    watchdogHandler.removeCallbacks(watchdog)
    guarded("stop vibrating") { vibrator?.cancel() }
    handler.post { silence() }
    thread.quitSafely()
  }

  private fun startSound(sound: Sound) {
    if (!requestFocus()) {
      onFailure("audio-blocked")
      return
    }
    if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0) onDegraded("alarm-volume-zero")
    val custom = (sound as? Sound.Custom)?.let { Sounds.resolve(context, it) }
    if (sound is Sound.Custom && custom == null) onDegraded("sound-not-found")
    val sources = listOfNotNull(custom).toMutableList()
    // MediaPlayer reads this address from a cache that is available before the first unlock.
    sources += Settings.System.DEFAULT_ALARM_ALERT_URI
    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)?.let { sources += it }
    play(sources, 0, custom != null)
  }

  /** Tries the sources one after the other. The loop ends, because [index] only grows. */
  private fun play(sources: List<Uri>, index: Int, custom: Boolean) {
    if (released) return
    val source = sources.getOrNull(index)
    if (source == null) {
      playTone()
      return
    }
    val next = MediaPlayer()
    player = next
    var settled = false
    // Posted by the time limit and by errors, runs at most once.
    val giveUp = Runnable {
      if (!settled && player === next) {
        settled = true
        player = null
        guarded("release a sound") { next.release() }
        if (index == 0 && custom) onDegraded("sound-not-playable")
        play(sources, index + 1, custom)
      }
    }
    prepareLimit = giveUp
    try {
      next.setAudioAttributes(Channels.ALARM_AUDIO)
      next.isLooping = true
      val volume = if (inCall()) IN_CALL_VOLUME else 1f
      next.setVolume(volume, volume)
      next.setOnPreparedListener {
        if (player === next && !settled) {
          settled = true
          handler.removeCallbacks(giveUp)
          it.start()
          audible = true
        }
      }
      next.setOnErrorListener { _, what, extra ->
        Log.w(TAG, "The sound failed with $what/$extra")
        // An error during playback counts too, so the alarm never goes quiet unnoticed.
        settled = false
        handler.removeCallbacks(giveUp)
        handler.post(giveUp)
        true
      }
      next.setDataSource(context, source)
      next.prepareAsync()
      handler.postDelayed(giveUp, PREPARE_LIMIT_MILLIS)
    } catch (error: Exception) {
      Log.w(TAG, "The sound cannot be played", error)
      handler.removeCallbacks(giveUp)
      giveUp.run()
    }
  }

  private fun playTone() {
    try {
      val samples = beep()
      val format =
        AudioFormat.Builder()
          .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
          .setSampleRate(SAMPLE_RATE)
          .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
          .build()
      val track =
        AudioTrack.Builder()
          .setAudioAttributes(Channels.ALARM_AUDIO)
          .setAudioFormat(format)
          .setTransferMode(AudioTrack.MODE_STATIC)
          .setBufferSizeInBytes(samples.size * 2)
          .build()
      tone = track
      track.write(samples, 0, samples.size)
      track.setLoopPoints(0, samples.size, -1)
      track.play()
      audible = true
      onDegraded("built-in-tone")
    } catch (error: RuntimeException) {
      Log.e(TAG, "Not even the built-in tone can be played", error)
      onFailure("sound-failed")
    }
  }

  /** Two short beeps and a pause, one second in total. */
  private fun beep(): ShortArray =
    ShortArray(SAMPLE_RATE) { index ->
      val position = index.toDouble() / SAMPLE_RATE
      val sounding = position < 0.18 || position in 0.28..0.46
      if (sounding) (sin(2 * PI * 880 * position) * Short.MAX_VALUE * 0.8).toInt().toShort() else 0
    }

  /**
   * Since Android 17 sound from the background is muted without an error when the app is not allowed
   * to play it. A refused audio focus is the only sign of that. During a call a refusal is normal.
   */
  private fun requestFocus(): Boolean {
    val request =
      AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(Channels.ALARM_AUDIO)
        .setOnAudioFocusChangeListener({ /* An alarm goes on when other apps want to play. */ }, handler)
        .build()
    val granted = audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_FAILED
    if (granted) focus = request
    return granted || inCall() || Build.VERSION.SDK_INT < ANDROID_17
  }

  private fun inCall() =
    audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION

  private fun vibrate() {
    val vibrator = vibrator?.takeIf { it.hasVibrator() } ?: return
    val effect = VibrationEffect.createWaveform(Channels.VIBRATION_PATTERN, 0)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
    } else {
      @Suppress("DEPRECATION")
      vibrator.vibrate(
        effect,
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
      )
    }
  }

  private fun silence() {
    prepareLimit?.let { handler.removeCallbacks(it) }
    prepareLimit = null
    player?.let { guarded("stop the sound") { it.release() } }
    player = null
    tone?.let { guarded("stop the tone") { it.release() } }
    tone = null
    focus?.let { guarded("give back the audio focus") { audio.abandonAudioFocusRequest(it) } }
    focus = null
  }

  private inline fun guarded(what: String, block: () -> Unit) {
    try {
      block()
    } catch (error: RuntimeException) {
      Log.w(TAG, "Could not $what", error)
    }
  }

  private companion object {
    const val TAG = "PersistentAlarm"
    const val PREPARE_LIMIT_MILLIS = 3_000L

    /** Longer than all sources together may take. */
    const val AUDIBLE_LIMIT_MILLIS = 12_000L
    const val SAMPLE_RATE = 44_100
    const val IN_CALL_VOLUME = 0.2f
    const val ANDROID_17 = 37
  }
}
