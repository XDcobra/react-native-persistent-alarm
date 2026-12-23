package com.persistentalarm

import android.content.Context
import android.util.Log
import androidx.annotation.WorkerThread
import com.persistentalarm.core.AlarmEvent
import com.persistentalarm.core.EventSource
import com.persistentalarm.engine.EngineException
import java.util.concurrent.CopyOnWriteArraySet

/**
 * For native code of the app that has to work while React Native is not running, for example a
 * widget on the home screen.
 */
object PersistentAlarm {
  /** An event as JavaScript gets it. The types and sources are the same strings. */
  class Event
  internal constructor(
    val eventId: String,
    val type: String,
    /** Null when the event concerns all items. */
    val id: String?,
    val occurrence: String?,
    /** When it happened, in milliseconds since 1970. */
    val at: Long,
    /** `app` is the answer to a call of the app, from JavaScript or from this object. */
    val source: String?,
    val actionId: String?,
  )

  fun interface Listener {
    /** Runs on the thread that caused the event, so it has to be quick. The event is stored already. */
    fun onEvent(event: Event)
  }

  private const val TAG = "PersistentAlarm"
  private val listeners = CopyOnWriteArraySet<Listener>()

  /**
   * Calls [listener] for every event as long as the process lives. Android starts the process for a
   * tap on a notification, so add it in `Application.onCreate`. JavaScript gets the events as well.
   */
  @JvmStatic
  fun addListener(listener: Listener) {
    listeners += listener
  }

  @JvmStatic
  fun removeListener(listener: Listener) {
    listeners -= listener
  }

  /**
   * Like `complete` in JavaScript. Returns false when nothing changed: the occurrence is completed
   * already, or the phone does not know the item or the occurrence.
   */
  @JvmStatic
  @WorkerThread
  fun complete(context: Context, id: String, occurrence: String): Boolean =
    ifKnown(id, occurrence) {
      AlarmRuntime.get(context).engine.complete(id, occurrence, EventSource.APP)
    }

  /**
   * Like `undoComplete` in JavaScript. Returns false when nothing changed: the occurrence is not
   * completed, or the phone does not know the item or the occurrence.
   */
  @JvmStatic
  @WorkerThread
  fun undoComplete(context: Context, id: String, occurrence: String): Boolean =
    ifKnown(id, occurrence) { AlarmRuntime.get(context).engine.undoComplete(id, occurrence) }

  private inline fun ifKnown(id: String, occurrence: String, change: () -> Boolean): Boolean =
    try {
      change()
    } catch (error: EngineException) {
      Log.i(TAG, "Nothing to change for \"$id\" at \"$occurrence\": ${error.message}")
      false
    }

  internal fun deliver(events: List<AlarmEvent>) {
    for (event in events) {
      val copy =
        Event(
          eventId = event.eventId,
          type = event.type.json,
          id = event.id,
          occurrence = event.occurrence,
          at = event.at.toEpochMilli(),
          source = event.source?.json,
          actionId = event.actionId,
        )
      for (listener in listeners) {
        try {
          listener.onEvent(copy)
        } catch (error: RuntimeException) {
          Log.e(TAG, "A listener of the app failed", error)
        }
      }
    }
  }
}
