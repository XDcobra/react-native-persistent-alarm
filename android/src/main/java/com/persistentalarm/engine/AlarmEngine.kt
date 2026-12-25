package com.persistentalarm.engine

import android.util.Log
import com.persistentalarm.core.AlarmEvent
import com.persistentalarm.core.CatchUp
import com.persistentalarm.core.DueTrigger
import com.persistentalarm.core.EventSource
import com.persistentalarm.core.EventType
import com.persistentalarm.core.ItemKind
import com.persistentalarm.core.ItemSpec
import com.persistentalarm.core.Level
import com.persistentalarm.core.LocalTimes
import com.persistentalarm.core.OccurrenceCalculator
import com.persistentalarm.core.OccurrenceState
import com.persistentalarm.core.OccurrenceStatus
import com.persistentalarm.core.SpecException
import com.persistentalarm.core.TriggerPlanner
import com.persistentalarm.store.AlarmStore
import com.persistentalarm.store.PlannedNext
import com.persistentalarm.store.Presentation
import com.persistentalarm.store.PresentationMode
import com.persistentalarm.store.StoredEvent
import com.persistentalarm.store.StoredItem
import java.time.Duration
import java.time.Instant

/** A request that cannot be fulfilled. [code] reaches JavaScript. */
internal class EngineException(val code: String, message: String) : Exception(message) {
  companion object {
    const val UNKNOWN_ID = "E_UNKNOWN_ID"
    const val UNKNOWN_OCCURRENCE = "E_UNKNOWN_OCCURRENCE"
    const val NO_FUTURE_OCCURRENCE = "E_NO_FUTURE_OCCURRENCE"
    const val NOTHING_TO_SNOOZE = "E_NOTHING_TO_SNOOZE"
  }
}

/** Why the stored state is being compared with the clock. */
internal enum class Cause {
  /** The system delivered a trigger, possibly with a delay. */
  DELIVERY,

  /** Reboot, app update, clock change, new permission or start of the app. */
  RESTART,
}

internal data class ScheduleOutcome(
  val spec: ItemSpec,
  val next: PlannedNext?,
  val exact: Boolean,
  val failure: String?,
)

/**
 * All state transitions of the library.
 *
 * Every transition follows the same order: store the event and the new state in one transaction,
 * register the next trigger, and only then show something. A crash at any point leaves a state from
 * which [process] continues.
 *
 * The class knows neither AlarmManager nor notifications, see [TriggerRegistrar] and [Presenter].
 */
internal class AlarmEngine(
  private val store: AlarmStore,
  private val registrar: TriggerRegistrar,
  private val presenter: Presenter,
  private val clock: EngineClock,
  private val onEvents: (List<AlarmEvent>) -> Unit,
) {
  private val lock = Any()

  /** Items whose notification has to go. Filled by transitions, emptied by [present]. */
  private val toCancel = mutableSetOf<String>()

  /** Items that could not be processed. They are tried again later instead of in a tight loop. */
  private val failing = mutableSetOf<String>()

  // Requests of the app

  /**
   * Adds an item or replaces the item with the same id.
   *
   * Stages in the past do not fire. The state of an occurrence that exists in the old and in the
   * new schedule is kept, so a completed occurrence stays completed.
   */
  fun schedule(spec: ItemSpec): ScheduleOutcome =
    synchronized(lock) {
      change { tx ->
        val now = clock.now()
        val zone = spec.timeZone.zone(clock.zone())
        val old =
          try {
            tx.item(spec.id)
          } catch (error: SpecException) {
            Log.w(TAG, "Replacing an unreadable item", error)
            null
          }
        if (old?.spec != spec) {
          tx.putItem(spec, OccurrenceCalculator.localUntil(now, zone), now)
          old?.state?.open?.let { open ->
            val kept =
              old.spec.kind == spec.kind &&
                OccurrenceCalculator.find(spec.schedule, open.key, zone) != null
            if (kept) {
              tx.putOccurrence(spec.id, open.copy(progressAt = now), now)
            } else {
              tx.addEvent(
                event(EventType.EXPIRED, spec.id, open.key, now, reason = "replaced")
                  .copy(plannedAt = open.startedAt)
              )
              close(tx, spec.id, open.key, OccurrenceStatus.EXPIRED, open.startedAt)
            }
          }
        }
        planNext(tx, spec.id)
        val state = checkNotNull(tx.item(spec.id)).state
        val future = OccurrenceCalculator.next(spec.schedule, now, zone)
        if (future == null && state.open == null) {
          throw EngineException(
            EngineException.NO_FUTURE_OCCURRENCE,
            "The schedule of \"${spec.id}\" has no occurrence in the future",
          )
        }
        val unreachable =
          future != null &&
            CatchUp.chainOf(spec, future.key, future.at, zone).isEmpty() &&
            tx.allNext()[spec.id] == null
        if (unreachable) {
          throw EngineException(
            EngineException.NO_FUTURE_OCCURRENCE,
            "The first stage of \"${spec.id}\" would start after the next occurrence",
          )
        }
      }
      val result = finish()
      ScheduleOutcome(
        spec = spec,
        next = store.transaction { it.allNext()[spec.id] },
        exact = result.exact,
        failure = result.failure,
      )
    }

  /** Removes an item. Events that the app has not received yet stay. */
  fun cancel(id: String) {
    synchronized(lock) {
      change { tx -> tx.deleteItem(id) }
      toCancel += id
      guarded("remove the trigger") { registrar.remove(id) }
      finish()
    }
  }

  /**
   * Completes an occurrence. Returns true when this call was the one that completed it.
   *
   * Works for an occurrence in the future too, which then does not fire.
   */
  fun complete(
    id: String,
    occurrence: String,
    source: EventSource,
    actionId: String? = null,
  ): Boolean =
    synchronized(lock) {
      val first = change { tx ->
        val item = item(tx, id)
        val key = knownOccurrence(item, occurrence)
        val first = tx.markCompleted(id, key, clock.now())
        if (first) {
          tx.addEvent(
            event(EventType.COMPLETED, id, key, clock.now()).copy(source = source, actionId = actionId)
          )
        }
        tx.presentation(id)?.takeIf { it.occurrence == key }?.let { tx.deletePresentation(it.seq) }
        planNext(tx, id)
        if (tx.item(id)?.state?.open?.visible != true) toCancel += id
        first
      }
      finish()
      first
    }

  /**
   * Takes a completion back. Stages that are still in the future are planned again. Nothing fires
   * right away. Returns false when the occurrence was not completed.
   */
  fun undoComplete(id: String, occurrence: String): Boolean =
    synchronized(lock) {
      val reopened = change { tx ->
        val now = clock.now()
        val item = item(tx, id)
        val key = knownOccurrence(item, occurrence)
        val state = item.state.occurrences[key]
        if (state?.status != OccurrenceStatus.COMPLETED) return@change false
        val zone = item.spec.timeZone.zone(clock.zone())
        val startedAt =
          state.startedAt ?: OccurrenceCalculator.find(item.spec.schedule, key, zone)?.at
        val end = CatchUp.endOf(item.spec, key, zone)
        tx.addEvent(event(EventType.REOPENED, id, key, now).copy(source = EventSource.APP))
        if (startedAt != null && startedAt.isAfter(now)) {
          tx.deleteOccurrence(id, key)
        } else {
          val over = startedAt == null || (end != null && !end.isAfter(now))
          val status =
            when {
              item.spec.kind == ItemKind.ALARM -> OccurrenceStatus.ENDED
              over -> OccurrenceStatus.EXPIRED
              else -> OccurrenceStatus.OPEN
            }
          tx.putOccurrence(
            id,
            state.copy(status = status, startedAt = startedAt, progressAt = now, visible = false),
            now,
          )
        }
        planNext(tx, id)
        true
      }
      finish()
      reopened
    }

  /** Moves the next trigger of the running occurrence. The chain goes on afterwards. */
  fun snooze(id: String, minutes: Int, source: EventSource): Instant =
    synchronized(lock) {
      val until = change { tx ->
        val now = clock.now()
        val open =
          item(tx, id).state.open
            ?: throw EngineException(
              EngineException.NOTHING_TO_SNOOZE,
              "\"$id\" has no running occurrence that could be snoozed",
            )
        val until = now.plus(Duration.ofMinutes(minutes.toLong()))
        tx.addEvent(
          event(EventType.SNOOZED, id, open.key, now).copy(source = source, until = until)
        )
        tx.putOccurrence(id, open.copy(snoozedUntil = until, visible = false), now)
        tx.presentation(id)?.let { tx.deletePresentation(it.seq) }
        planNext(tx, id)
        until
      }
      toCancel += id
      finish()
      until
    }

  /**
   * Stops the item that rings at the moment. With [id] and [occurrence] only if it is that one, so
   * a late tap never stops the alarm that rings next. Never completes anything.
   */
  fun stop(source: EventSource, id: String? = null, occurrence: String? = null): Boolean =
    synchronized(lock) {
      val stopped = change { tx ->
        val ringing = tx.ringing() ?: return@change false
        if (id != null && (ringing.id != id || ringing.occurrence != occurrence)) {
          return@change false
        }
        endRing(tx, ringing, EventType.STOPPED, source)
      }
      if (stopped) finish()
      stopped
    }

  fun items(): List<StoredItem> =
    synchronized(lock) {
      store.transaction { tx ->
        tx.ids().mapNotNull { id ->
          try {
            tx.item(id)
          } catch (error: SpecException) {
            Log.e(TAG, "Skipping an unreadable item", error)
            null
          }
        }
      }
    }

  /** The oldest undelivered events. They stay stored until [acknowledge] is called. */
  fun events(limit: Int): List<StoredEvent> = store.transaction { it.events(limit) }

  fun acknowledge(eventIds: Collection<String>) = store.transaction { it.deleteEvents(eventIds) }

  // Reactions on a notification or on the full screen view

  /** [completesHint] is used when the item was replaced and no longer has this action. */
  fun act(
    id: String,
    occurrence: String,
    actionId: String,
    completesHint: Boolean,
    source: EventSource,
  ) {
    synchronized(lock) {
      val item = store.transaction { it.item(id) } ?: return
      val completes = item.spec.actions.firstOrNull { it.id == actionId }?.completes ?: completesHint
      if (completes) {
        complete(id, occurrence, source, actionId)
        return
      }
      change { tx ->
        // One event per shown stage, even when the button is tapped twice.
        val shownAt = item.state.occurrences[occurrence]?.progressAt?.toEpochMilli()
        tx.addEvent(
          event(EventType.ACTION, id, occurrence, clock.now())
            .copy(source = source, actionId = actionId),
          dedupeKey = "action|$id|$occurrence|$actionId|$shownAt",
        )
        tx.ringing()
          ?.takeIf { it.id == id && it.occurrence == occurrence }
          ?.let { endRing(tx, it, null, source) }
      }
      finish()
    }
  }

  /** The user swiped the notification away. */
  fun dismissed(id: String, occurrence: String) {
    synchronized(lock) {
      change { tx ->
        if (!tx.exists(id)) return@change
        val ringing = tx.ringing()?.takeIf { it.id == id && it.occurrence == occurrence }
        if (ringing != null) {
          endRing(tx, ringing, EventType.DISMISSED, EventSource.NOTIFICATION)
        } else {
          tx.addEvent(
            event(EventType.DISMISSED, id, occurrence, clock.now())
              .copy(source = EventSource.NOTIFICATION)
          )
          tx.setVisible(id, occurrence, false)
        }
      }
      finish()
    }
  }

  // Reports of the ringing service

  fun ringTimedOut(seq: Long) {
    synchronized(lock) {
      change { tx -> tx.ringing()?.takeIf { it.seq == seq }?.let { timeOut(tx, it) } }
      finish()
    }
  }

  /** The service or the sound could not start. The insistent notification takes over. */
  fun ringFailed(seq: Long, reason: String) {
    synchronized(lock) {
      val ringing =
        store.transaction { it.ringing() }?.takeIf {
          it.seq == seq && it.mode == PresentationMode.RING
        } ?: return
      presenter.stopRing()
      useBackup(ringing, reason)
      register()
    }
  }

  fun degraded(id: String?, occurrence: String?, reason: String) {
    synchronized(lock) {
      change { tx -> tx.addEvent(event(EventType.DEGRADED, id, occurrence, clock.now(), reason)) }
    }
  }

  // Processing of time

  /**
   * Handles everything that is due and registers the next triggers.
   *
   * Safe to call at any time and as often as wanted. With [onlyId] only that item is examined, but
   * all triggers are registered.
   */
  fun process(cause: Cause, onlyId: String? = null) {
    synchronized(lock) {
      val maxAlarmDelay =
        if (cause == Cause.DELIVERY) CatchUp.MAX_DELIVERY_DELAY else CatchUp.MAX_ALARM_DELAY
      val ids = if (onlyId != null) listOf(onlyId) else store.transaction { it.ids() }
      for (id in ids) {
        // A single item that cannot be processed must not hold back the others.
        try {
          change { tx -> advance(tx, id, maxAlarmDelay) }
          failing -= id
        } catch (error: SpecException) {
          reportUnreadable(id, error)
        } catch (error: RuntimeException) {
          Log.e(TAG, "Could not process an item", error)
          if (failing.add(id)) {
            guarded("record the problem") { degraded(id, null, "processing-failed") }
          }
        }
      }
      if (cause == Cause.RESTART) guarded("restore notifications") { restoreNotifications(ids) }
      finish(cause)
    }
  }

  private fun advance(tx: AlarmStore.Transaction, id: String, maxAlarmDelay: Duration) {
    val item = tx.item(id) ?: return
    val now = clock.now()
    val plan = CatchUp.evaluate(item.spec, item.state, now, clock.zone(), maxAlarmDelay)

    plan.reset.forEach { tx.deleteOccurrence(id, it) }
    if (plan.activeFromLow != null && plan.activeFromLow != item.state.activeFromLow) {
      tx.setActiveFromLow(id, plan.activeFromLow)
    }
    for (closed in plan.expired) {
      tx.addEvent(event(EventType.EXPIRED, id, closed.key, now).copy(plannedAt = closed.plannedAt))
      close(tx, id, closed.key, OccurrenceStatus.EXPIRED, closed.plannedAt)
    }
    for (closed in plan.missed) {
      tx.addEvent(event(EventType.MISSED, id, closed.key, now).copy(plannedAt = closed.plannedAt))
      close(tx, id, closed.key, OccurrenceStatus.MISSED, closed.plannedAt)
    }
    plan.opened?.let {
      tx.putOccurrence(id, OccurrenceState(it.key, OccurrenceStatus.OPEN, startedAt = it.at), now)
    }
    plan.due?.let { fire(tx, id, it, now) }
    plan.tooLate?.let { due ->
      tx.addEvent(event(EventType.MISSED, id, due.key, now).copy(plannedAt = due.plannedAt))
      miss(tx, id, due.key, due.stageIndex, due.level, due.plannedAt)
    }
    tx.pruneOccurrences(id, KEPT_OCCURRENCES)
    planNext(tx, id)
  }

  private fun fire(tx: AlarmStore.Transaction, id: String, due: DueTrigger, now: Instant) {
    tx.addEvent(
      event(EventType.FIRED, id, due.key, now)
        .copy(
          plannedAt = due.plannedAt,
          stage = due.stageIndex,
          repeat = due.repeatIndex,
          level = due.level,
          merged = due.merged.takeIf { it > 0 },
        )
    )
    tx.setMeta(META_LAST_FIRED, now.toEpochMilli().toString())
    val rings = due.level.rings
    tx.putOccurrence(
      id,
      OccurrenceState(
        key = due.key,
        status = OccurrenceStatus.OPEN,
        startedAt = due.startedAt,
        progressAt = now,
        stageIndex = due.stageIndex,
        visible = !rings,
      ),
      now,
    )
    val ringing = tx.ringing()?.takeIf { it.id == id && it.occurrence == due.key }
    // A quieter stage does not silence an alarm of the same item that is still ringing.
    if (rings || ringing == null) {
      val mode = if (rings) PresentationMode.RING else PresentationMode.NOTIFY
      tx.putPresentation(id, due.key, mode, due.stageIndex, due.level, due.plannedAt)
    }
  }

  /** An alarm that did not ring, or that nobody heard, still leaves a silent notification. */
  private fun miss(
    tx: AlarmStore.Transaction,
    id: String,
    key: String,
    stageIndex: Int,
    level: Level,
    plannedAt: Instant,
  ) {
    tx.setStatus(id, key, OccurrenceStatus.MISSED, clock.now())
    tx.putPresentation(
      id,
      key,
      PresentationMode.MISSED,
      stageIndex,
      level,
      plannedAt,
      silent = true,
    )
  }

  private fun close(
    tx: AlarmStore.Transaction,
    id: String,
    key: String,
    status: OccurrenceStatus,
    startedAt: Instant?,
  ) {
    val known = tx.item(id)?.state?.occurrences?.containsKey(key) == true
    if (known) {
      tx.setStatus(id, key, status, clock.now())
    } else {
      tx.putOccurrence(id, OccurrenceState(key, status, startedAt = startedAt), clock.now())
    }
    val shown = tx.presentation(id)
    if (shown?.occurrence == key) tx.deletePresentation(shown.seq)
    toCancel += id
  }

  private fun planNext(tx: AlarmStore.Transaction, id: String) {
    val item = tx.item(id) ?: return
    tx.setNext(id, TriggerPlanner.next(item.spec, item.state, clock.now(), clock.zone()))
  }

  /** Ends the ringing of [ringing]. Returns false when somebody else was faster. */
  private fun endRing(
    tx: AlarmStore.Transaction,
    ringing: Presentation,
    type: EventType?,
    source: EventSource?,
  ): Boolean {
    if (!tx.deletePresentation(ringing.seq)) return false
    val id = ringing.id
    if (type != null) {
      tx.addEvent(
        event(type, id, ringing.occurrence, clock.now())
          .copy(source = source, stage = ringing.stageIndex, level = ringing.level)
      )
    }
    val item = tx.item(id) ?: return true
    if (item.spec.kind == ItemKind.ALARM) {
      tx.setStatus(id, ringing.occurrence, OccurrenceStatus.ENDED, clock.now())
    } else if (item.state.open?.key == ringing.occurrence && type != EventType.DISMISSED) {
      // Stopping the sound is not completing, so the reminder stays visible with its actions.
      val stageIndex = item.state.open?.stageIndex ?: ringing.stageIndex
      tx.setVisible(id, ringing.occurrence, true)
      tx.putPresentation(
        id,
        ringing.occurrence,
        PresentationMode.NOTIFY,
        stageIndex,
        ringing.level,
        ringing.plannedAt,
        silent = true,
      )
    }
    toCancel += id
    return true
  }

  private fun timeOut(tx: AlarmStore.Transaction, ringing: Presentation) {
    // Level loud is meant to ring only briefly, so its end is not worth an event.
    val type = if (ringing.level == Level.LOUD) null else EventType.TIMEOUT
    if (!endRing(tx, ringing, type, null)) return
    if (tx.item(ringing.id)?.spec?.kind == ItemKind.ALARM) {
      tx.putPresentation(
        ringing.id,
        ringing.occurrence,
        PresentationMode.MISSED,
        ringing.stageIndex,
        ringing.level,
        ringing.plannedAt,
        silent = true,
      )
    }
  }

  /** A reboot or an app update removes notifications that still matter. */
  private fun restoreNotifications(ids: List<String>) {
    val visible = presenter.visibleIds() ?: return
    for (id in ids.filter { it !in visible }) {
      try {
        change { tx ->
          val open = tx.item(id)?.state?.open?.takeIf { it.visible } ?: return@change
          if (tx.presentation(id) != null) return@change
          tx.putPresentation(
            id,
            open.key,
            PresentationMode.NOTIFY,
            open.stageIndex,
            Level.QUIET,
            open.progressAt ?: clock.now(),
            silent = true,
          )
        }
      } catch (error: SpecException) {
        Log.e(TAG, "Skipping an unreadable item", error)
      }
    }
  }

  // After a transaction

  /** Registers the next triggers first, and only then shows what is waiting. */
  private fun finish(cause: Cause? = null): RegistrationResult {
    val result = register()
    try {
      present(cause)
    } catch (error: RuntimeException) {
      Log.e(TAG, "Could not show what is due", error)
      guarded("record the problem") { degraded(null, null, "notification-failed") }
    }
    // The time for the next check depends on what just started to ring or could not be shown.
    guarded("register the next check") { register() }
    return result
  }

  private fun register(): RegistrationResult {
    val now = clock.now()
    val stored = store.transaction { tx ->
      StoredTriggers(
        next = tx.allNext(),
        lastFired = tx.meta(META_LAST_FIRED)?.toLongOrNull()?.let { Instant.ofEpochMilli(it) },
        waiting = tx.presentations(),
      )
    }
    val requests =
      stored.next.map { (id, next) ->
        val at = next?.at
        val retryAt = now.plus(RETRY_DELAY)
        val postponed = at != null && id in failing && at.isBefore(retryAt)
        RegistrationRequest(id, if (postponed) retryAt else at, next?.level)
      }
    val result =
      try {
        registrar.sync(requests, stored.lastFired, checkAt(stored, now))
      } catch (error: RuntimeException) {
        Log.e(TAG, "Could not register triggers", error)
        RegistrationResult(exact = false, failure = error.javaClass.simpleName)
      }
    reportRegistration(result, requests.any { it.at != null })
    return result
  }

  /**
   * When to look again even if no trigger arrives.
   *
   * Taking away the permission for exact alarms deletes all exact alarms without telling the app.
   * An inexact check shortly after the next trigger survives that and brings the item back.
   */
  private fun checkAt(stored: StoredTriggers, now: Instant): Instant? {
    val afterNextTrigger =
      stored.next.values.mapNotNull { it?.at }.minOrNull()?.plus(CHECK_DELAY)
    val ringing = stored.waiting.firstOrNull { it.mode.rings && it.startedAt != null }
    val afterRinging =
      ringing?.startedAt?.plusMillis(limitMillis(ringing.level))?.plus(RING_GRACE)
    val unfinished =
      stored.waiting.any { !it.mode.rings } ||
        (ringing != null && presenter.ringingSeq() != ringing.seq)
    val retry = if (unfinished) now.plus(CHECK_DELAY) else null
    return listOfNotNull(afterNextTrigger, afterRinging, retry).minOrNull()
  }

  private fun reportRegistration(result: RegistrationResult, anyPlanned: Boolean) {
    change { tx ->
      val before = tx.meta(META_EXACT)
      val after = if (result.exact) "1" else "0"
      if (before != after) tx.setMeta(META_EXACT, after)
      if (before == "1" && !result.exact && anyPlanned) {
        tx.addEvent(event(EventType.DEGRADED, null, null, clock.now(), "exact-alarms-not-allowed"))
      }
      val failure = result.failure.orEmpty()
      if (tx.meta(META_FAILURE).orEmpty() != failure) {
        tx.setMeta(META_FAILURE, failure)
        if (failure.isNotEmpty()) {
          tx.addEvent(event(EventType.DEGRADED, null, null, clock.now(), "registration-failed"))
        }
      }
    }
  }

  /** Brings notifications and ringing in line with the stored state. */
  private fun present(cause: Cause?) {
    val ringing = store.transaction { it.ringing() }
    val ringingHere = presenter.ringingSeq()
    if (ringingHere != null && ringingHere != ringing?.seq) {
      guarded("stop ringing") { presenter.stopRing() }
    }
    toCancel.toList().forEach { id -> guarded("remove a notification") { presenter.cancel(id) } }
    toCancel.clear()

    var rounds = 0
    do {
      showWaiting()
      rounds += 1
    } while (continueRinging(cause) && rounds < MAX_ROUNDS)
    showQueued()
  }

  private fun showWaiting() {
    val waiting = store.transaction { it.presentations() }
    for (presentation in waiting.filter { !it.mode.rings }) {
      val content = content(presentation)
      if (content == null) {
        change { tx -> tx.deletePresentation(presentation.seq) }
        continue
      }
      try {
        val problem =
          presenter.show(content, presentation.silent, presentation.mode == PresentationMode.MISSED)
        change { tx ->
          tx.deletePresentation(presentation.seq)
          if (problem != null) tx.addEvent(degradedEvent(presentation, problem))
        }
      } catch (error: Exception) {
        Log.e(TAG, "Could not show a notification", error)
        val attempts = presentation.attempts + 1
        change { tx ->
          tx.addEvent(degradedEvent(presentation, "notification-failed"))
          if (attempts < MAX_ATTEMPTS) {
            tx.updatePresentation(presentation.seq, presentation.mode, null, attempts)
          } else {
            tx.deletePresentation(presentation.seq)
          }
        }
      }
    }
  }

  /** Items that wait for another one to stop ringing are at least visible in the meantime. */
  private fun showQueued() {
    val queued =
      store.transaction { it.presentations() }
        .filter { it.mode.rings && it.startedAt == null && it.attempts == 0 }
    for (presentation in queued) {
      val content = content(presentation) ?: continue
      guarded("show a waiting item") { presenter.show(content, silent = true, missed = false) }
      change { tx -> tx.updatePresentation(presentation.seq, presentation.mode, null, 1) }
    }
  }

  /**
   * Keeps the current item ringing or starts the next one. Returns true when something new has to
   * be shown and another round is needed.
   */
  private fun continueRinging(cause: Cause?): Boolean {
    val waiting = store.transaction { it.presentations() }.filter { it.mode.rings }
    val current = waiting.firstOrNull { it.startedAt != null } ?: waiting.firstOrNull() ?: return false
    val now = clock.now()
    val startedAt = current.startedAt
    val limit = limitMillis(current.level)

    if (startedAt == null) {
      val late = Duration.between(current.plannedAt, now) > CatchUp.MAX_ALARM_DELAY
      if (cause == Cause.RESTART && late && kindOf(current.id) == ItemKind.ALARM) {
        change { tx ->
          if (tx.deletePresentation(current.seq)) {
            tx.addEvent(
              event(EventType.MISSED, current.id, current.occurrence, now)
                .copy(plannedAt = current.plannedAt)
            )
            miss(
              tx,
              current.id,
              current.occurrence,
              current.stageIndex,
              current.level,
              current.plannedAt,
            )
          }
        }
        return true
      }
      return startRing(current.copy(startedAt = now), limit)
    }

    // The clock may have been set back while it rang.
    val elapsed = Duration.between(startedAt, now).toMillis().coerceAtLeast(0)
    val ringingHere = presenter.ringingSeq() == current.seq
    if (elapsed >= limit + if (ringingHere) RING_GRACE.toMillis() / 2 else 0) {
      if (ringingHere) guarded("stop ringing") { presenter.stopRing() }
      change { tx -> timeOut(tx, current) }
      guarded("remove a notification") { presenter.cancel(current.id) }
      toCancel -= current.id
      return true
    }
    // The process was killed or the phone restarted while it rang.
    return if (ringingHere) false else startRing(current, limit - elapsed)
  }

  private fun startRing(presentation: Presentation, limitMillis: Long): Boolean {
    val content = content(presentation)
    if (content == null) {
      change { tx -> tx.deletePresentation(presentation.seq) }
      return true
    }
    change { tx ->
      tx.updatePresentation(
        presentation.seq,
        PresentationMode.RING,
        presentation.startedAt,
        presentation.attempts,
      )
    }
    val failure =
      try {
        presenter.cancel(presentation.id)
        presenter.startRing(content, limitMillis)
      } catch (error: RuntimeException) {
        Log.e(TAG, "Could not start ringing", error)
        "service-not-started"
      }
    if (failure != null) {
      useBackup(presentation, failure)
    } else {
      // The ringing itself still works without notifications, but there is nothing to tap.
      presenter.ringProblem(presentation.level)?.let { problem ->
        change { tx -> tx.addEvent(degradedEvent(presentation, problem)) }
      }
    }
    return false
  }

  private fun useBackup(presentation: Presentation, reason: String) {
    change { tx ->
      tx.addEvent(degradedEvent(presentation, reason))
      tx.updatePresentation(
        presentation.seq,
        PresentationMode.BACKUP,
        presentation.startedAt ?: clock.now(),
        presentation.attempts,
      )
    }
    val content = content(presentation) ?: return
    try {
      presenter.startBackup(content)
      presenter.ringProblem(presentation.level)?.let { problem ->
        change { tx -> tx.addEvent(degradedEvent(presentation, problem)) }
      }
    } catch (error: Exception) {
      Log.e(TAG, "Could not show the backup alarm", error)
      change { tx -> tx.addEvent(degradedEvent(presentation, "notification-failed")) }
    }
  }

  // Helpers

  private fun content(presentation: Presentation): AlertContent? {
    val spec =
      try {
        store.transaction { it.item(presentation.id) }?.spec
      } catch (error: SpecException) {
        Log.e(TAG, "Unreadable item", error)
        null
      } ?: return null
    val stage = spec.stages.getOrNull(presentation.stageIndex) ?: spec.stages.last()
    return AlertContent(
      seq = presentation.seq,
      id = spec.id,
      occurrence = presentation.occurrence,
      kind = spec.kind,
      title = stage.title,
      body = stage.body,
      level = presentation.level,
      plannedAt = presentation.plannedAt,
      actions = spec.actions,
      snoozeMinutes = spec.snoozeMinutes,
      lockScreen = spec.lockScreen,
      theme = spec.theme,
      buttonTexts = spec.buttonTexts,
      ringScreen = spec.ringScreen,
      sound = spec.sound,
      vibrate = spec.vibrate,
    )
  }

  private fun kindOf(id: String): ItemKind? =
    try {
      store.transaction { it.item(id) }?.spec?.kind
    } catch (_: SpecException) {
      null
    }

  private fun item(tx: AlarmStore.Transaction, id: String): StoredItem =
    tx.item(id)
      ?: throw EngineException(EngineException.UNKNOWN_ID, "Nothing is scheduled with the id \"$id\"")

  private fun knownOccurrence(item: StoredItem, occurrence: String): String {
    val zone = item.spec.timeZone.zone(clock.zone())
    val key = LocalTimes.parseKey(occurrence)?.let { LocalTimes.formatKey(it) }
    val known =
      key != null &&
        (key in item.state.occurrences ||
          OccurrenceCalculator.find(item.spec.schedule, key, zone) != null)
    if (key == null || !known) {
      throw EngineException(
        EngineException.UNKNOWN_OCCURRENCE,
        "\"${item.spec.id}\" has no occurrence \"$occurrence\"",
      )
    }
    return key
  }

  private fun reportUnreadable(id: String, error: SpecException) {
    Log.e(TAG, "The stored description of an item cannot be read", error)
    guarded("record the problem") {
      change { tx ->
        tx.addEvent(
          event(EventType.DEGRADED, id, null, clock.now(), "item-unreadable"),
          dedupeKey = "unreadable|$id",
        )
        // The item stays stored, because another app version may be able to read it.
        tx.setNext(id, null)
      }
    }
  }

  private fun event(
    type: EventType,
    id: String?,
    occurrence: String?,
    at: Instant,
    reason: String? = null,
  ) = AlarmEvent(type = type, id = id, occurrence = occurrence, at = at, reason = reason)

  private fun degradedEvent(presentation: Presentation, reason: String) =
    event(EventType.DEGRADED, presentation.id, presentation.occurrence, clock.now(), reason)
      .copy(stage = presentation.stageIndex, level = presentation.level)

  /** Runs a transaction and tells the app about the new events once they are stored. */
  private fun <T> change(block: (AlarmStore.Transaction) -> T): T {
    var events = emptyList<AlarmEvent>()
    val cancelBefore = toCancel.toSet()
    val result =
      try {
        store.transaction { tx -> block(tx).also { events = tx.events } }
      } catch (error: Exception) {
        // Nothing was stored, so nothing may disappear from the screen either.
        toCancel.retainAll(cancelBefore)
        throw error
      }
    if (events.isNotEmpty()) guarded("deliver live events") { onEvents(events) }
    return result
  }

  private inline fun guarded(what: String, block: () -> Unit) {
    try {
      block()
    } catch (error: RuntimeException) {
      Log.e(TAG, "Could not $what", error)
    }
  }

  private class StoredTriggers(
    val next: Map<String, PlannedNext?>,
    val lastFired: Instant?,
    val waiting: List<Presentation>,
  )

  companion object {
    private const val TAG = "PersistentAlarm"
    private const val META_LAST_FIRED = "last_fired_at"
    private const val META_EXACT = "exact"
    private const val META_FAILURE = "registration_failure"
    private const val KEPT_OCCURRENCES = 200
    private const val MAX_ATTEMPTS = 5
    private const val MAX_ROUNDS = 50
    private val CHECK_DELAY: Duration = Duration.ofMinutes(1)
    private val RETRY_DELAY: Duration = Duration.ofMinutes(15)
    private val RING_GRACE: Duration = Duration.ofSeconds(30)

    fun limitMillis(level: Level): Long =
      if (level == Level.LOUD) Duration.ofSeconds(30).toMillis() else Duration.ofMinutes(10).toMillis()
  }
}
