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

  /**
   * An item that was stopped on the full screen view, which now offers its actions. It is null while
   * something rings, and it is never stored: without an answer there is nothing to remember.
   */
  @Volatile
  var question: AlertContent? = null
    private set

  /** The appearance whose end leads to a question. */
  private var askAfter: Long? = null

  private val listeners = CopyOnWriteArraySet<() -> Unit>()

  fun set(state: State) {
    synchronized(this) {
      current = state
      question = null
    }
    listeners.forEach { it() }
  }

  fun clear() {
    synchronized(this) {
      current?.content?.takeIf { it.seq == askAfter }?.let { question = it }
      current = null
    }
    listeners.forEach { it() }
  }

  /**
   * Runs [stop], which returns whether it ended the ringing. If it did, [content] becomes the
   * [question] in the same moment in which the ringing ends.
   */
  fun stopAndAsk(content: AlertContent, stop: () -> Boolean) {
    val before = synchronized(this) {
      askAfter = content.seq
      question
    }
    var stopped = false
    try {
      stopped = stop()
    } finally {
      val asked = synchronized(this) {
        askAfter = null
        question
      }
      // Somebody else ended the ringing in the meantime. A second tap keeps the question of the first.
      if (!stopped && asked != null && asked !== before) closeQuestion(asked.id, asked.occurrence)
    }
  }

  /** The question is answered, or nobody wants to answer it. */
  fun closeQuestion(id: String?, occurrence: String?) {
    synchronized(this) {
      val asked = question ?: return
      if (asked.id != id || asked.occurrence != occurrence) return
      question = null
    }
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
