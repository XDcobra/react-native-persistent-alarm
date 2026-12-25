package com.persistentalarm

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.persistentalarm.core.AlarmEvent
import com.persistentalarm.core.EventType
import com.persistentalarm.engine.AlarmEngine
import com.persistentalarm.engine.EngineClock
import com.persistentalarm.notify.AlertNotifications
import com.persistentalarm.notify.AndroidPresenter
import com.persistentalarm.notify.Channels
import com.persistentalarm.ring.RingSession
import com.persistentalarm.schedule.AlarmIntents
import com.persistentalarm.schedule.AlarmScheduler
import com.persistentalarm.store.AlarmDatabase
import com.persistentalarm.store.AlarmStore
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * The parts of the library, once per process.
 *
 * Receivers, the ringing service, the full screen view and the React module all use this one
 * instance. It works without React and before the phone is unlocked for the first time.
 */
internal class AlarmRuntime private constructor(val context: Context) {
  val intents = AlarmIntents(context)
  val scheduler = AlarmScheduler(context, intents)
  val channels = Channels(context)
  val notifications = AlertNotifications(context, intents, channels)
  val presenter = AndroidPresenter(context, intents, notifications, channels, scheduler)

  /** Receives events while JavaScript is running. They stay stored until they are acknowledged. */
  @Volatile var liveEvents: ((List<AlarmEvent>) -> Unit)? = null

  val engine =
    AlarmEngine(
      store = AlarmStore(AlarmDatabase.get(context)),
      registrar = scheduler,
      presenter = presenter,
      clock =
        object : EngineClock {
          override fun now(): Instant = Instant.ofEpochMilli(System.currentTimeMillis())

          override fun zone(): ZoneId = ZoneId.systemDefault()
        },
      onEvents = { events ->
        // Also when the app or the notification was faster than an answer on the full screen view.
        events
          .filter { it.type == EventType.COMPLETED }
          .forEach { RingSession.closeQuestion(it.id, it.occurrence) }
        PersistentAlarm.deliver(events)
        liveEvents?.invoke(events)
      },
    )

  private val executor =
    Executors.newSingleThreadExecutor { task -> Thread(task, "persistent-alarm") }

  /** Runs [work] in order on one background thread and keeps the processor awake meanwhile. */
  @SuppressLint("WakelockTimeout") // The timeout is a constant.
  fun execute(work: () -> Unit) {
    val wakeLock =
      context
        .getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "persistent-alarm:work")
        .apply { setReferenceCounted(false) }
    wakeLock.acquire(WAKE_LOCK_MILLIS)
    executor.execute {
      try {
        work()
      } catch (error: Exception) {
        Log.e(TAG, "Background work failed", error)
      } finally {
        if (wakeLock.isHeld) wakeLock.release()
      }
    }
  }

  private fun reportDamagedDatabase() {
    execute {
      if (AlarmDatabase.takeCorruptionNotice(context)) engine.degraded(null, null, "storage-damaged")
    }
  }

  companion object {
    private const val TAG = "PersistentAlarm"
    private const val WAKE_LOCK_MILLIS = 60_000L

    @SuppressLint("StaticFieldLeak") // Holds the application context.
    @Volatile
    private var instance: AlarmRuntime? = null

    fun get(context: Context): AlarmRuntime =
      instance
        ?: synchronized(this) {
          instance
            ?: AlarmRuntime(context.applicationContext ?: context).also {
              instance = it
              it.reportDamagedDatabase()
            }
        }
  }
}
