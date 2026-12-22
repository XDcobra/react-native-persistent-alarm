package com.persistentalarm.ring

import com.persistentalarm.engine.AlertContent
import java.util.concurrent.CopyOnWriteArraySet

/**
 * What rings in this process right now.
 *
 * The database is the truth across restarts. This is the short way between engine, service and full
 * screen view while the process lives.
 */
internal object RingSession {
  data class State(val content: AlertContent, val limitMillis: Long, val backup: Boolean)

  @Volatile
  var current: State? = null
    private set

  private val listeners = CopyOnWriteArraySet<() -> Unit>()

  fun set(state: State) {
    current = state
    listeners.forEach { it() }
  }

  fun clear() {
    current = null
    listeners.forEach { it() }
  }

  /** [listener] is called on the thread that made the change. */
  fun addListener(listener: () -> Unit) {
    listeners += listener
  }

  fun removeListener(listener: () -> Unit) {
    listeners -= listener
  }
}
