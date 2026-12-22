package com.persistentalarm.ring

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.persistentalarm.AlarmRuntime
import com.persistentalarm.engine.Cause
import com.persistentalarm.notify.AlertStyle

/**
 * Rings for [RingSession.current].
 *
 * The foreground service type is `systemExempted`, which is open to apps with a permission for exact
 * alarms. It must not be `shortService`: Android 17 mutes background sound of that type.
 */
class RingService : Service() {
  private val handler = Handler(Looper.getMainLooper())
  private lateinit var runtime: AlarmRuntime
  private var player: RingPlayer? = null
  private var wakeLock: PowerManager.WakeLock? = null
  private var ringingSeq: Long? = null

  /** The item in the notification of the service. */
  private var shownSeq: Long? = null
  private var lastStartId = 0

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    runtime = AlarmRuntime.get(this)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    lastStartId = startId
    val state = synchronized(LOCK) {
      instance = this
      RingSession.current?.takeUnless { it.backup }
    }
    if (!enterForeground(state)) return START_NOT_STICKY
    if (intent == null && state == null) {
      // Android restarted the service after the process was killed. The database knows the rest.
      runtime.execute {
        try {
          runtime.engine.process(Cause.RESTART)
        } finally {
          settle()
        }
      }
    } else {
      update()
    }
    return START_STICKY
  }

  /** Android requires this right after the start, even when there is nothing to ring for anymore. */
  private fun enterForeground(state: RingSession.State?): Boolean =
    try {
      val notification =
        if (state != null) {
          runtime.notifications.build(state.content, AlertStyle.RINGING)
        } else {
          runtime.notifications.buildPlaceholder()
        }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        startForeground(
          NOTIFICATION_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED,
        )
      } else {
        startForeground(NOTIFICATION_ID, notification)
      }
      shownSeq = state?.content?.seq
      true
    } catch (error: RuntimeException) {
      Log.w(TAG, "The ringing service may not run in the foreground", error)
      leave()
      if (state != null) {
        val seq = state.content.seq
        runtime.execute { runtime.engine.ringFailed(seq, "foreground-service-not-allowed") }
      }
      false
    }

  /** Brings the service in line with the session. Runs on the main thread. */
  private fun update() {
    val state = synchronized(LOCK) {
      RingSession.current?.takeUnless { it.backup }.also { if (it == null) instance = null }
    }
    if (state == null) {
      leave()
      return
    }
    val seq = state.content.seq
    if (ringingSeq == seq) return
    if (shownSeq != seq && !enterForeground(state)) return
    ringingSeq = seq

    handler.removeCallbacksAndMessages(TIMEOUT)
    handler.postAtTime(
      { runtime.execute { runtime.engine.ringTimedOut(seq) } },
      TIMEOUT,
      SystemClock.uptimeMillis() + state.limitMillis,
    )
    keepAwake(state.limitMillis + 30_000)

    player?.release()
    val content = state.content
    player =
      RingPlayer(
          context = applicationContext,
          onDegraded = { reason ->
            runtime.execute { runtime.engine.degraded(content.id, content.occurrence, reason) }
          },
          onFailure = { reason -> runtime.execute { runtime.engine.ringFailed(seq, reason) } },
        )
        .also { it.start(content) }
  }

  private fun leave() {
    synchronized(LOCK) { if (instance === this) instance = null }
    silence()
    shownSeq = null
    stopForeground(STOP_FOREGROUND_REMOVE)
    // With the id a start that arrived in the meantime is not lost.
    stopSelf(lastStartId)
  }

  private fun silence() {
    handler.removeCallbacksAndMessages(TIMEOUT)
    player?.release()
    player = null
    ringingSeq = null
    wakeLock?.let { if (it.isHeld) it.release() }
    wakeLock = null
  }

  private fun keepAwake(millis: Long) {
    wakeLock?.let { if (it.isHeld) it.release() }
    wakeLock =
      getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "persistent-alarm:ring")
        .apply {
          setReferenceCounted(false)
          acquire(millis)
        }
  }

  override fun onDestroy() {
    val interrupted = ringingSeq
    silence()
    synchronized(LOCK) { if (instance === this) instance = null }
    if (interrupted != null && RingSession.current?.content?.seq == interrupted) {
      // Nobody stopped the alarm, so it has to go on in another way.
      RingSession.clear()
      runtime.execute { runtime.engine.process(Cause.RESTART) }
    }
    super.onDestroy()
  }

  internal companion object {
    private const val TAG = "PersistentAlarm"
    private const val NOTIFICATION_ID = 0x50414C
    private val TIMEOUT = Any()
    private val LOCK = Any()
    private val main = Handler(Looper.getMainLooper())

    private var instance: RingService? = null

    /**
     * Sets what has to ring. Returns true when a running service takes over, and false when the
     * service has to be started.
     */
    fun showInRunningService(state: RingSession.State): Boolean {
      val service = synchronized(LOCK) {
        RingSession.set(state)
        instance
      }
      if (service == null) return false
      main.post { service.update() }
      return true
    }

    /** Lets a running service look at the session again. It ends when nothing rings anymore. */
    fun settle() {
      val service = synchronized(LOCK) { instance } ?: return
      main.post { service.update() }
    }
  }
}
