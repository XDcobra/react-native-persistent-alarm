package com.persistentalarm.core

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Input that does not describe a valid item. [path] names the field, [reason] says what is wrong. */
class SpecException(val path: String, val reason: String) :
  IllegalArgumentException(if (path.isEmpty()) reason else "$path: $reason")

/** Limits of the format. The TypeScript wrapper checks the same numbers. */
object SpecLimits {
  const val MAX_ID_LENGTH = 128
  const val MAX_TITLE_LENGTH = 200
  const val MAX_BODY_LENGTH = 2000
  const val MAX_SOUND_LENGTH = 1000
  const val MAX_STAGES = 50
  const val MAX_ACTIONS = 3
  const val MAX_DATES = 1000
  const val MAX_AFTER_MINUTES = 30 * 24 * 60
  const val MAX_REPEAT_EVERY_MINUTES = 24 * 60
  const val MAX_REPEAT_COUNT = 500
  const val MAX_CHAIN_TRIGGERS = 1000
  const val MAX_SNOOZE_MINUTES = 24 * 60
  const val MAX_TEST_SECONDS = 3600

  /** Ids with this prefix belong to the library, for example the test run. */
  const val RESERVED_ID_PREFIX = "__"
}

/** The texts of the test run for an app that does not bring its own. */
class TestTexts(val title: String, val body: String, val action: String)

/**
 * Reads and writes items as JSON.
 *
 * Input from the app is read with [rejectUnknownKeys], so a typo is reported instead of ignored.
 * Items read back from storage are read without it, so an app downgrade never loses an item.
 */
class SpecParser(private val rejectUnknownKeys: Boolean = true) {

  fun parse(kind: ItemKind, json: String): ItemSpec =
    when (kind) {
      ItemKind.ALARM -> parseAlarm(json)
      ItemKind.REMINDER -> parseReminder(json)
    }

  fun parseAlarm(json: String): AlarmSpec {
    val root = root(json)
    root.allowOnly(COMMON_KEYS + setOf("title", "body"))
    return AlarmSpec(
      id = root.id(),
      schedule = schedule(root.child("schedule")),
      timeZone = timeZone(root),
      title = root.text("title", SpecLimits.MAX_TITLE_LENGTH),
      body = root.optText("body", SpecLimits.MAX_BODY_LENGTH),
      sound = sound(root),
      vibrate = root.optBoolean("vibrate") ?: true,
      snoozeMinutes = root.optInt("snoozeMinutes", 1..SpecLimits.MAX_SNOOZE_MINUTES),
      actions = if (root.has("actions")) actions(root) else emptyList(),
      lockScreen = lockScreen(root),
      theme = theme(root),
      buttonTexts = buttonTexts(root),
      ringScreen = ringScreen(root),
    )
  }

  fun parseReminder(json: String): ReminderSpec {
    val root = root(json)
    root.allowOnly(COMMON_KEYS + setOf("stages"))
    val stages =
      root.children("stages", 1..SpecLimits.MAX_STAGES).map { stage(it) }
    val triggers = stages.sumOf { 1 + (it.repeatCount ?: 0) }
    if (triggers > SpecLimits.MAX_CHAIN_TRIGGERS) {
      throw SpecException(
        "stages",
        "must not add up to more than ${SpecLimits.MAX_CHAIN_TRIGGERS} notifications per occurrence",
      )
    }
    return ReminderSpec(
      id = root.id(),
      schedule = schedule(root.child("schedule")),
      timeZone = timeZone(root),
      stages = stages,
      actions = actions(root),
      sound = sound(root),
      vibrate = root.optBoolean("vibrate") ?: true,
      snoozeMinutes = root.optInt("snoozeMinutes", 1..SpecLimits.MAX_SNOOZE_MINUTES),
      lockScreen = lockScreen(root),
      theme = theme(root),
      buttonTexts = buttonTexts(root),
      ringScreen = ringScreen(root),
    )
  }

  /**
   * Reads the options of the test run, [texts] fills in what the app leaves out. The test uses UTC,
   * so it also works in an hour that happens twice.
   */
  fun parseTest(json: String, texts: TestTexts, now: Instant): ReminderSpec {
    val root = root(json)
    root.allowOnly(PRESENTATION_KEYS + setOf("inSeconds", "level", "title", "body", "doneText"))
    val seconds = root.int("inSeconds", 1..SpecLimits.MAX_TEST_SECONDS)
    val at = now.truncatedTo(ChronoUnit.SECONDS).plusSeconds(seconds + 1L)
    val zone = ZoneId.of("UTC")
    return ReminderSpec(
      id = SpecLimits.RESERVED_ID_PREFIX + "test",
      schedule = Schedule.Once(LocalDateTime.ofInstant(at, zone)),
      timeZone = TimeZonePolicy.Fixed(zone),
      stages =
        listOf(
          Stage(
            afterMinutes = 0,
            title = root.optText("title", SpecLimits.MAX_TITLE_LENGTH) ?: texts.title,
            body = root.optText("body", SpecLimits.MAX_BODY_LENGTH) ?: texts.body,
            level = level(root),
          )
        ),
      actions =
        listOf(
          Action(
            id = "done",
            title = root.optText("doneText", SpecLimits.MAX_TITLE_LENGTH) ?: texts.action,
            completes = true,
          )
        ),
      sound = sound(root),
      vibrate = root.optBoolean("vibrate") ?: true,
      lockScreen = lockScreen(root),
      theme = theme(root),
      buttonTexts = buttonTexts(root),
      ringScreen = ringScreen(root),
    )
  }

  private fun root(json: String): Node =
    try {
      Node(JSONObject(json), "")
    } catch (error: JSONException) {
      throw SpecException("", "must be a JSON object (${error.message})")
    }

  private fun schedule(node: Node): Schedule =
    when (val type = node.text("type", 20)) {
      "once" -> {
        node.allowOnly(setOf("type", "at"))
        val text = node.text("at", 40)
        Schedule.Once(
          LocalTimes.parseKey(text)
            ?: node.fail(
              "at",
              "must be a local date and time without a time zone, like 2026-12-22T08:00",
            )
        )
      }
      "weekly" -> {
        node.allowOnly(setOf("type", "time", "days"))
        val days =
          node.strings("days", 1..7).mapIndexed { index, day ->
            WEEKDAYS[day] ?: node.fail("days[$index]", "must be one of ${WEEKDAYS.keys.joinToString()}")
          }
        if (days.toSet().size != days.size) node.fail("days", "must not contain a day twice")
        Schedule.Weekly(time(node), days.toSortedSet())
      }
      "dates" -> {
        node.allowOnly(setOf("type", "time", "dates"))
        val dates =
          node.strings("dates", 1..SpecLimits.MAX_DATES).mapIndexed { index, date ->
            LocalTimes.parseDate(date)
              ?: node.fail("dates[$index]", "must be an existing date like 2026-12-22")
          }
        Schedule.Dates(time(node), dates.distinct().sorted())
      }
      else -> node.fail("type", "must be one of once, weekly, dates, but is \"$type\"")
    }

  private fun time(node: Node) =
    LocalTimes.parseTime(node.text("time", 20))
      ?: node.fail("time", "must be a time between 00:00 and 23:59, like 08:00")

  private fun timeZone(root: Node): TimeZonePolicy {
    val value = root.raw("timeZone") ?: return TimeZonePolicy.FollowDevice
    if (value == FOLLOW_DEVICE) return TimeZonePolicy.FollowDevice
    if (value !is JSONObject) {
      root.fail("timeZone", "must be \"$FOLLOW_DEVICE\" or { fixed: \"Area/City\" }")
    }
    val node = Node(value, "timeZone")
    node.allowOnly(setOf("fixed"))
    val name = node.text("fixed", 100)
    val zone =
      try {
        ZoneId.of(name)
      } catch (_: DateTimeException) {
        node.fail("fixed", "is not a known IANA time zone: \"$name\"")
      }
    return TimeZonePolicy.Fixed(zone)
  }

  private fun stage(node: Node): Stage {
    node.allowOnly(
      setOf("afterMinutes", "title", "body", "level", "repeatEveryMinutes", "repeatCount")
    )
    val level = level(node)
    val every = node.optInt("repeatEveryMinutes", 1..SpecLimits.MAX_REPEAT_EVERY_MINUTES)
    val count = node.optInt("repeatCount", 1..SpecLimits.MAX_REPEAT_COUNT)
    if (every == null && count != null) {
      node.fail("repeatEveryMinutes", "is required when repeatCount is set")
    }
    if (every != null && count == null) {
      node.fail("repeatCount", "is required when repeatEveryMinutes is set")
    }
    return Stage(
      afterMinutes = node.int("afterMinutes", 0..SpecLimits.MAX_AFTER_MINUTES),
      title = node.text("title", SpecLimits.MAX_TITLE_LENGTH),
      body = node.optText("body", SpecLimits.MAX_BODY_LENGTH),
      level = level,
      repeatEveryMinutes = every,
      repeatCount = count,
    )
  }

  private fun level(node: Node): Level =
    Level.fromJson(node.text("level", 20))
      ?: node.fail("level", "must be one of ${Level.entries.joinToString { it.json }}")

  private fun actions(root: Node): List<Action> {
    val actions =
      root.children("actions", 0..SpecLimits.MAX_ACTIONS).map { node ->
        node.allowOnly(setOf("id", "title", "completes", "opensApp"))
        Action(
          id = node.text("id", SpecLimits.MAX_ID_LENGTH),
          title = node.text("title", SpecLimits.MAX_TITLE_LENGTH),
          completes = node.optBoolean("completes") ?: false,
          opensApp = node.optBoolean("opensApp") ?: false,
        )
      }
    val duplicate = actions.groupBy { it.id }.entries.firstOrNull { it.value.size > 1 }
    if (duplicate != null) root.fail("actions", "must have unique ids, but \"${duplicate.key}\" repeats")
    return actions
  }

  private fun sound(root: Node): Sound =
    when (val value = root.optText("sound", SpecLimits.MAX_SOUND_LENGTH)) {
      null,
      "default" -> Sound.Default
      "silent" -> Sound.Silent
      else -> Sound.Custom(value)
    }

  private fun lockScreen(root: Node): LockScreen {
    val value = root.optText("lockScreen", 20) ?: return LockScreen.FULL
    return LockScreen.fromJson(value)
      ?: root.fail("lockScreen", "must be one of ${LockScreen.entries.joinToString { it.json }}")
  }

  private fun theme(root: Node): Theme? {
    if (!root.has("theme")) return null
    val node = root.child("theme")
    node.allowOnly(setOf("background", "text", "accent"))
    return Theme(node.color("background"), node.color("text"), node.color("accent"))
  }

  private fun buttonTexts(root: Node): ButtonTexts {
    if (!root.has("buttonTexts")) return ButtonTexts()
    val node = root.child("buttonTexts")
    node.allowOnly(setOf("stop", "snooze", "later"))
    return ButtonTexts(
      stop = node.optText("stop", SpecLimits.MAX_TITLE_LENGTH),
      snooze = node.optText("snooze", SpecLimits.MAX_TITLE_LENGTH),
      later = node.optText("later", SpecLimits.MAX_TITLE_LENGTH),
    )
  }

  private fun ringScreen(root: Node): RingScreen {
    if (!root.has("ringScreen")) return RingScreen()
    val node = root.child("ringScreen")
    node.allowOnly(setOf("slideToStop", "actionsAfterStop", "stoppedText"))
    return RingScreen(
      slideToStop = node.optBoolean("slideToStop") ?: false,
      actionsAfterStop = node.optBoolean("actionsAfterStop") ?: false,
      stoppedText = node.optText("stoppedText", SpecLimits.MAX_TITLE_LENGTH),
    )
  }

  /** A JSON object together with its position in the input, for error messages. */
  private inner class Node(private val json: JSONObject, private val path: String) {
    fun raw(name: String): Any? = json.opt(name).takeUnless { it == JSONObject.NULL }

    fun has(name: String) = raw(name) != null

    fun fail(name: String, reason: String): Nothing = throw SpecException(join(name), reason)

    fun allowOnly(names: Set<String>) {
      if (!rejectUnknownKeys) return
      val unknown = json.keys().asSequence().firstOrNull { it !in names } ?: return
      fail(unknown, "is not a known option")
    }

    fun id(): String {
      val id = text("id", SpecLimits.MAX_ID_LENGTH)
      if (id.any { it.isISOControl() }) fail("id", "must not contain control characters")
      if (rejectUnknownKeys && id.startsWith(SpecLimits.RESERVED_ID_PREFIX)) {
        fail("id", "must not start with ${SpecLimits.RESERVED_ID_PREFIX}")
      }
      return id
    }

    fun text(name: String, maxLength: Int): String =
      optText(name, maxLength) ?: fail(name, "is required")

    fun optText(name: String, maxLength: Int): String? {
      val value = raw(name) ?: return null
      if (value !is String) fail(name, "must be a string")
      if (value.isBlank()) fail(name, "must not be empty")
      if (value.length > maxLength) fail(name, "must not be longer than $maxLength characters")
      return value
    }

    fun int(name: String, range: IntRange): Int = optInt(name, range) ?: fail(name, "is required")

    fun optInt(name: String, range: IntRange): Int? {
      val value = raw(name) ?: return null
      val number = (value as? Number)?.toDouble()
      if (number == null || number % 1.0 != 0.0 || number < range.first || number > range.last) {
        fail(name, "must be a whole number between ${range.first} and ${range.last}")
      }
      return number.toInt()
    }

    fun optBoolean(name: String): Boolean? {
      val value = raw(name) ?: return null
      return value as? Boolean ?: fail(name, "must be true or false")
    }

    fun child(name: String): Node {
      val value = raw(name) ?: fail(name, "is required")
      return Node(value as? JSONObject ?: fail(name, "must be an object"), join(name))
    }

    fun children(name: String, size: IntRange): List<Node> =
      array(name, size).let { array ->
        List(array.length()) { index ->
          val value = array.opt(index) as? JSONObject ?: fail("$name[$index]", "must be an object")
          Node(value, join("$name[$index]"))
        }
      }

    fun strings(name: String, size: IntRange): List<String> =
      array(name, size).let { array ->
        List(array.length()) { index ->
          array.opt(index) as? String ?: fail("$name[$index]", "must be a string")
        }
      }

    fun color(name: String): Int {
      val value = text(name, 20)
      if (!COLOR.matches(value)) fail(name, "must be a color like #1A2B3C")
      return (0xFF000000L or value.substring(1).toLong(16)).toInt()
    }

    private fun array(name: String, size: IntRange): JSONArray {
      val value = raw(name) ?: fail(name, "is required")
      val array = value as? JSONArray ?: fail(name, "must be a list")
      if (array.length() !in size) {
        fail(name, "must have between ${size.first} and ${size.last} entries, but has ${array.length()}")
      }
      return array
    }

    private fun join(name: String) = if (path.isEmpty()) name else "$path.$name"
  }

  companion object {
    private const val FOLLOW_DEVICE = "follow-device"
    private val COLOR = Regex("#[0-9a-fA-F]{6}")
    private val PRESENTATION_KEYS =
      setOf("sound", "vibrate", "lockScreen", "theme", "buttonTexts", "ringScreen")
    private val COMMON_KEYS =
      PRESENTATION_KEYS + setOf("id", "schedule", "timeZone", "actions", "snoozeMinutes")
    private val WEEKDAYS =
      linkedMapOf(
        "mon" to DayOfWeek.MONDAY,
        "tue" to DayOfWeek.TUESDAY,
        "wed" to DayOfWeek.WEDNESDAY,
        "thu" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY,
        "sat" to DayOfWeek.SATURDAY,
        "sun" to DayOfWeek.SUNDAY,
      )

    fun write(spec: ItemSpec): JSONObject {
      val json = JSONObject()
      json.put("id", spec.id)
      json.put("schedule", write(spec.schedule))
      json.put(
        "timeZone",
        when (val policy = spec.timeZone) {
          is TimeZonePolicy.FollowDevice -> FOLLOW_DEVICE
          is TimeZonePolicy.Fixed -> JSONObject().put("fixed", policy.zone.id)
        },
      )
      when (spec) {
        is AlarmSpec -> {
          json.put("title", spec.title)
          json.putOpt("body", spec.body)
        }
        is ReminderSpec -> json.put("stages", JSONArray(spec.stages.map { write(it) }))
      }
      json.put("actions", JSONArray(spec.actions.map { write(it) }))
      json.put(
        "sound",
        when (val sound = spec.sound) {
          is Sound.Default -> "default"
          is Sound.Silent -> "silent"
          is Sound.Custom -> sound.value
        },
      )
      json.put("vibrate", spec.vibrate)
      json.putOpt("snoozeMinutes", spec.snoozeMinutes)
      json.put("lockScreen", spec.lockScreen.json)
      spec.theme?.let { theme ->
        json.put(
          "theme",
          JSONObject()
            .put("background", color(theme.background))
            .put("text", color(theme.text))
            .put("accent", color(theme.accent)),
        )
      }
      val texts = spec.buttonTexts
      if (texts != ButtonTexts()) {
        json.put(
          "buttonTexts",
          JSONObject()
            .putOpt("stop", texts.stop)
            .putOpt("snooze", texts.snooze)
            .putOpt("later", texts.later),
        )
      }
      val screen = spec.ringScreen
      if (screen != RingScreen()) {
        json.put(
          "ringScreen",
          JSONObject()
            .put("slideToStop", screen.slideToStop)
            .put("actionsAfterStop", screen.actionsAfterStop)
            .putOpt("stoppedText", screen.stoppedText),
        )
      }
      return json
    }

    private fun write(schedule: Schedule): JSONObject =
      when (schedule) {
        is Schedule.Once ->
          JSONObject().put("type", "once").put("at", LocalTimes.formatKey(schedule.at))
        is Schedule.Weekly ->
          JSONObject()
            .put("type", "weekly")
            .put("time", LocalTimes.formatTime(schedule.time))
            .put("days", JSONArray(WEEKDAYS.filterValues { it in schedule.days }.keys.toList()))
        is Schedule.Dates ->
          JSONObject()
            .put("type", "dates")
            .put("time", LocalTimes.formatTime(schedule.time))
            .put("dates", JSONArray(schedule.dates.map { LocalTimes.formatDate(it) }))
      }

    private fun write(stage: Stage): JSONObject =
      JSONObject()
        .put("afterMinutes", stage.afterMinutes)
        .put("title", stage.title)
        .putOpt("body", stage.body)
        .put("level", stage.level.json)
        .putOpt("repeatEveryMinutes", stage.repeatEveryMinutes)
        .putOpt("repeatCount", stage.repeatCount)

    private fun write(action: Action): JSONObject =
      JSONObject()
        .put("id", action.id)
        .put("title", action.title)
        .put("completes", action.completes)
        .put("opensApp", action.opensApp)

    private fun color(value: Int) = "#%06X".format(java.util.Locale.ROOT, value and 0xFFFFFF)
  }
}
