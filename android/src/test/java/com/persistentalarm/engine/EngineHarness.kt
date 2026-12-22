package com.persistentalarm.engine

import com.persistentalarm.core.Action
import com.persistentalarm.core.AlarmEvent
import com.persistentalarm.core.AlarmSpec
import com.persistentalarm.core.Level
import com.persistentalarm.core.ReminderSpec
import com.persistentalarm.core.Schedule
import com.persistentalarm.core.Stage
import com.persistentalarm.store.AlarmDatabase
import com.persistentalarm.store.AlarmStore
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject
import org.robolectric.RuntimeEnvironment

internal class FakeClock(var now: Instant, var zone: ZoneId) : EngineClock {
  override fun now(): Instant = now

  override fun zone(): ZoneId = zone
}

/** Remembers what would be registered with the system, like AlarmManager does. */
internal class FakeRegistrar : TriggerRegistrar {
  var exact = true
  var failure: RuntimeException? = null
  var triggers = mapOf<String, Instant>()
  var checkAt: Instant? = null
  val log = mutableListOf<String>()

  override fun exactAllowed() = exact

  override fun sync(
    requests: List<RegistrationRequest>,
    lastFiredAt: Instant?,
    checkAt: Instant?,
  ): RegistrationResult {
    failure?.let { throw it }
    triggers = requests.mapNotNull { request -> request.at?.let { request.id to it } }.toMap()
    this.checkAt = checkAt
    log += "register"
    return RegistrationResult(exact)
  }

  override fun remove(id: String) {
    triggers = triggers - id
  }
}

internal class FakePresenter(private val log: MutableList<String>) : Presenter {
  data class Shown(val content: AlertContent, val silent: Boolean, val missed: Boolean)

  /** Visible notifications by item. */
  val visible = mutableMapOf<String, Shown>()
  val shows = mutableListOf<Shown>()
  val rings = mutableListOf<AlertContent>()
  var ringing: AlertContent? = null
  var backup: AlertContent? = null
  var showError: Exception? = null
  var ringError: String? = null
  var problem: String? = null

  override fun show(content: AlertContent, silent: Boolean, missed: Boolean): String? {
    log += "show"
    showError?.let { throw it }
    val shown = Shown(content, silent, missed)
    shows += shown
    visible[content.id] = shown
    return problem
  }

  override fun cancel(id: String) {
    visible -= id
  }

  override fun visibleIds(): Set<String> = visible.keys.toSet()

  override fun ringProblem(level: Level): String? = problem

  override fun startRing(content: AlertContent, limitMillis: Long): String? {
    log += "ring"
    ringError?.let {
      return it
    }
    rings += content
    ringing = content
    return null
  }

  override fun startBackup(content: AlertContent) {
    showError?.let { throw it }
    backup = content
  }

  override fun ringingSeq(): Long? = (ringing ?: backup)?.seq

  override fun stopRing() {
    ringing = null
    backup = null
  }

  /** The process died: sound is gone, notifications of the service too. */
  fun die() {
    ringing = null
    backup = null
  }
}

/** The real engine and the real database with a clock, a system and a screen made for tests. */
internal class EngineHarness(databaseName: String? = null) {
  val berlin: ZoneId = ZoneId.of("Europe/Berlin")
  val clock = FakeClock(LocalDateTime.parse("2026-12-22T07:00").atZone(berlin).toInstant(), berlin)
  val registrar = FakeRegistrar()
  val presenter = FakePresenter(registrar.log)
  val live = mutableListOf<AlarmEvent>()
  val database = AlarmDatabase(RuntimeEnvironment.getApplication(), databaseName)
  val store = AlarmStore(database)
  var engine = newEngine()

  private fun newEngine() =
    AlarmEngine(store, registrar, presenter, clock) { events -> live += events }

  fun instant(local: String): Instant =
    LocalDateTime.parse(local).atZone(clock.zone).toInstant()

  fun goTo(local: String) {
    clock.now = instant(local)
  }

  /** Lets time pass and delivers every trigger on its way, like AlarmManager. */
  fun runUntil(local: String) {
    val end = instant(local)
    var rounds = 0
    while (rounds < 10_000) {
      val (id, at) = registrar.triggers.minByOrNull { it.value } ?: break
      if (at.isAfter(end)) break
      if (at.isAfter(clock.now)) clock.now = at
      registrar.triggers = registrar.triggers - id
      engine.process(Cause.DELIVERY, id)
      rounds += 1
    }
    check(rounds < 10_000) { "The engine plans triggers without making progress" }
    clock.now = end
  }

  /** The phone was off or the process was killed until [local]. */
  fun restartAt(local: String, reboot: Boolean = true) {
    goTo(local)
    presenter.die()
    if (reboot) {
      presenter.visible.clear()
      registrar.triggers = emptyMap()
    }
    engine = newEngine()
    engine.process(Cause.RESTART)
  }

  fun events(): List<JSONObject> = engine.events(1000).map { JSONObject(it.json) }

  fun types(): List<String> = events().map { it.getString("type") }

  fun count(type: String) = types().count { it == type }

  fun reasons(): List<String> =
    events().filter { it.getString("type") == "degraded" }.map { it.getString("reason") }

  companion object {
    val EVERY_DAY: Set<DayOfWeek> = DayOfWeek.entries.toSet()
    val DAILY = Schedule.Weekly(LocalTime.of(8, 0), EVERY_DAY)
    const val TODAY = "2026-12-22T08:00"
    const val TOMORROW = "2026-12-23T08:00"

    fun reminder(
      id: String = "plants",
      schedule: Schedule = DAILY,
      stages: List<Stage> =
        listOf(
          Stage(0, "Water the plants", null, Level.QUIET),
          Stage(30, "Water the plants", null, Level.NORMAL),
          Stage(60, "Water the plants", null, Level.LOUD),
          Stage(90, "Water the plants", null, Level.ALARM),
        ),
      snoozeMinutes: Int? = 10,
    ) =
      ReminderSpec(
        id = id,
        schedule = schedule,
        stages = stages,
        actions =
          listOf(Action("done", "Done", completes = true), Action("later", "Remind me later")),
        snoozeMinutes = snoozeMinutes,
      )

    fun alarm(id: String = "wake-up", schedule: Schedule = DAILY) =
      AlarmSpec(
        id = id,
        schedule = schedule,
        title = "Wake up",
        actions = listOf(Action("up", "I am up", completes = true)),
        snoozeMinutes = 10,
      )
  }
}
