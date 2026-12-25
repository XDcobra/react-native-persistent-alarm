package com.persistentalarm.engine

import com.persistentalarm.core.Action
import com.persistentalarm.core.ButtonTexts
import com.persistentalarm.core.ItemKind
import com.persistentalarm.core.Level
import com.persistentalarm.core.LockScreen
import com.persistentalarm.core.RingScreen
import com.persistentalarm.core.Sound
import com.persistentalarm.core.Theme
import java.time.Instant
import java.time.ZoneId

/** The time as the engine sees it. */
internal interface EngineClock {
  fun now(): Instant

  fun zone(): ZoneId
}

/** One entry per item. A null [at] means that nothing is planned and an old trigger has to go. */
internal data class RegistrationRequest(val id: String, val at: Instant?, val level: Level?)

internal data class RegistrationResult(
  /** False when the system only accepts triggers with a tolerance. */
  val exact: Boolean,
  /** Why at least one trigger could not be registered at all, or null. */
  val failure: String? = null,
)

/** Hands triggers to the system. */
internal interface TriggerRegistrar {
  /** Whether the app may use exact alarms at the moment. */
  fun exactAllowed(): Boolean

  /**
   * Brings the registered triggers in line with [requests].
   *
   * [lastFiredAt] is the last trigger of this app. [checkAt] is when the app wants to be woken up to
   * check that nothing was lost, independent of the permission for exact alarms.
   */
  fun sync(
    requests: List<RegistrationRequest>,
    lastFiredAt: Instant?,
    checkAt: Instant?,
  ): RegistrationResult

  fun remove(id: String)
}

/** Everything a notification or the full screen view needs to know. */
internal data class AlertContent(
  /** Identifies this one appearance. A later stage of the same item has another number. */
  val seq: Long,
  val id: String,
  val occurrence: String,
  val kind: ItemKind,
  val title: String,
  val body: String?,
  val level: Level,
  val plannedAt: Instant,
  val actions: List<Action>,
  val snoozeMinutes: Int?,
  val lockScreen: LockScreen,
  val theme: Theme?,
  val buttonTexts: ButtonTexts = ButtonTexts(),
  val ringScreen: RingScreen = RingScreen(),
  val sound: Sound,
  val vibrate: Boolean,
)

/** Shows notifications and rings. */
internal interface Presenter {
  /**
   * Shows or replaces the notification of the item. Returns why it may go unnoticed, or null when
   * all is well. Throws when nothing could be shown.
   */
  fun show(content: AlertContent, silent: Boolean, missed: Boolean): String?

  fun cancel(id: String)

  /** Ids of the items with a visible notification, or null when that is unknown. */
  fun visibleIds(): Set<String>?

  /** Why the controls of a ringing item may not be visible, or null when all is well. */
  fun ringProblem(level: Level): String?

  /** Starts sound and vibration for at most [limitMillis]. Returns the reason when that fails. */
  fun startRing(content: AlertContent, limitMillis: Long): String?

  /** Rings through an insistent notification instead. Throws when that fails. */
  fun startBackup(content: AlertContent)

  /** The appearance that is ringing in this process, or null. */
  fun ringingSeq(): Long?

  fun stopRing()
}
