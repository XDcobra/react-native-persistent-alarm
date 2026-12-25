package com.persistentalarm.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SpecJsonTest {
  private val parser = SpecParser()

  private val alarm =
    """{"id":"wake-up","title":"Wake up","schedule":{"type":"once","at":"2026-12-22T08:00"}}"""

  private val reminder =
    """
    {
      "id": "plants",
      "schedule": {"type": "weekly", "time": "08:00", "days": ["sun", "mon"]},
      "timeZone": {"fixed": "Europe/Berlin"},
      "stages": [
        {"afterMinutes": 0, "title": "Water the plants", "level": "quiet"},
        {"afterMinutes": 30, "title": "Still thirsty", "body": "All of them", "level": "alarm",
         "repeatEveryMinutes": 5, "repeatCount": 3}
      ],
      "actions": [{"id": "done", "title": "Done", "completes": true}],
      "sound": "chime",
      "vibrate": false,
      "snoozeMinutes": 10,
      "lockScreen": "title-only",
      "theme": {"background": "#102030", "text": "#ffffff", "accent": "#00FF00"}
    }
    """

  private fun changed(source: String, change: JSONObject.() -> Unit) =
    JSONObject(source).apply(change).toString()

  private fun alarmError(change: JSONObject.() -> Unit) =
    assertThrows(SpecException::class.java) { parser.parseAlarm(changed(alarm, change)) }.message

  private fun reminderError(change: JSONObject.() -> Unit) =
    assertThrows(SpecException::class.java) { parser.parseReminder(changed(reminder, change)) }
      .message

  @Test
  fun `reads a small alarm with defaults`() {
    assertEquals(
      AlarmSpec(
        id = "wake-up",
        title = "Wake up",
        schedule = Schedule.Once(LocalDateTime.parse("2026-12-22T08:00")),
      ),
      parser.parseAlarm(alarm),
    )
  }

  @Test
  fun `reads every option of a reminder`() {
    val spec = parser.parseReminder(reminder)
    assertEquals(
      Schedule.Weekly(LocalTime.of(8, 0), setOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY)),
      spec.schedule,
    )
    assertEquals(TimeZonePolicy.Fixed(ZoneId.of("Europe/Berlin")), spec.timeZone)
    assertEquals(Stage(30, "Still thirsty", "All of them", Level.ALARM, 5, 3), spec.stages[1])
    assertEquals(listOf(Action("done", "Done", completes = true)), spec.actions)
    assertEquals(Sound.Custom("chime"), spec.sound)
    assertEquals(false, spec.vibrate)
    assertEquals(10, spec.snoozeMinutes)
    assertEquals(LockScreen.TITLE_ONLY, spec.lockScreen)
    assertEquals(0xFF102030.toInt(), spec.theme?.background)
  }

  @Test
  fun `writing and reading gives the same item`() {
    val specs =
      listOf(
        parser.parseAlarm(alarm),
        parser.parseReminder(reminder),
        AlarmSpec(
          id = "a/b?c",
          title = "Team stand-up",
          body = "Room 2",
          schedule =
            Schedule.Dates(
              LocalTime.of(9, 30, 15),
              listOf(LocalDate.of(2026, 12, 23), LocalDate.of(2028, 2, 29)),
            ),
          sound = Sound.Silent,
        ),
      )
    for (spec in specs) {
      assertEquals(spec, parser.parse(spec.kind, SpecParser.write(spec).toString()))
    }
  }

  @Test
  fun `errors name the field and the reason`() {
    assertEquals("title: is required", alarmError { remove("title") })
    assertEquals("title: must not be empty", alarmError { put("title", " ") })
    assertEquals("id: must be a string", alarmError { put("id", 5) })
    assertEquals("id: must not start with __", alarmError { put("id", "__test") })
    assertEquals("schedule: is required", alarmError { remove("schedule") })
    assertEquals("vibrate: must be true or false", alarmError { put("vibrate", "yes") })
    assertEquals(
      "snoozeMinutes: must be a whole number between 1 and 1440",
      alarmError { put("snoozeMinutes", 1.5) },
    )
    assertEquals("tittle: is not a known option", alarmError { put("tittle", "x") })
    assertEquals(
      "schedule.type: must be one of once, weekly, dates, but is \"daily\"",
      alarmError { getJSONObject("schedule").put("type", "daily") },
    )
    assertEquals(
      "schedule.at: must be a local date and time without a time zone, like 2026-12-22T08:00",
      alarmError { getJSONObject("schedule").put("at", "2026-12-22T08:00Z") },
    )
    assertEquals(
      "timeZone.fixed: is not a known IANA time zone: \"Mars/Base\"",
      alarmError { put("timeZone", JSONObject().put("fixed", "Mars/Base")) },
    )
    assertEquals(
      "stages[1].level: must be one of quiet, normal, loud, alarm",
      reminderError { getJSONArray("stages").getJSONObject(1).put("level", "extreme") },
    )
    assertEquals(
      "stages[1].repeatCount: is required when repeatEveryMinutes is set",
      reminderError { getJSONArray("stages").getJSONObject(1).remove("repeatCount") },
    )
    assertEquals(
      "stages: must have between 1 and 50 entries, but has 0",
      reminderError { put("stages", org.json.JSONArray()) },
    )
    assertEquals(
      "schedule.days: must not contain a day twice",
      reminderError {
        getJSONObject("schedule").put("days", org.json.JSONArray(listOf("mon", "mon")))
      },
    )
    assertEquals(
      "schedule.time: must be a time between 00:00 and 23:59, like 08:00",
      reminderError { getJSONObject("schedule").put("time", "24:00") },
    )
    assertEquals(
      "actions: must have unique ids, but \"done\" repeats",
      reminderError {
        val action = getJSONArray("actions").getJSONObject(0)
        put("actions", org.json.JSONArray(listOf(action, action)))
      },
    )
    assertEquals(
      "theme.accent: must be a color like #1A2B3C",
      reminderError { getJSONObject("theme").put("accent", "red") },
    )
  }

  @Test
  fun `a date that does not exist is refused`() {
    val error = alarmError {
      put(
        "schedule",
        JSONObject()
          .put("type", "dates")
          .put("time", "08:00")
          .put("dates", org.json.JSONArray(listOf("2026-02-28", "2026-02-29"))),
      )
    }
    assertEquals("schedule.dates[1]: must be an existing date like 2026-12-22", error)
  }

  @Test
  fun `broken input is an error and not a crash`() {
    assertThrows(SpecException::class.java) { parser.parseAlarm("") }
    assertThrows(SpecException::class.java) { parser.parseAlarm("[]") }
  }

  @Test
  fun `items stored before the ringing screen had options keep their buttons`() {
    val stored = SpecParser(rejectUnknownKeys = false).parseReminder(reminder)
    assertEquals(RingScreen(slideToStop = false, actionsAfterStop = false), stored.ringScreen)
    assertEquals(false, SpecParser.write(stored).has("ringScreen"))
  }

  @Test
  fun `stored items may have options of a newer version`() {
    val newer = changed(alarm) { put("brandNew", true) }
    assertEquals(
      parser.parseAlarm(alarm),
      SpecParser(rejectUnknownKeys = false).parseAlarm(newer),
    )
  }
}
