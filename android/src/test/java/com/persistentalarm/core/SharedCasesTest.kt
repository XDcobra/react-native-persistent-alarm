package com.persistentalarm.core

import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Reads the cases in `test-cases`, which iOS has to pass as well. */
@RunWith(RobolectricTestRunner::class)
class SharedCasesTest {
  private val parser = SpecParser()

  private fun read(name: String) = File("../test-cases/$name").readText()

  private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

  /** Objects as maps, so the order of the keys does not matter. */
  private fun plain(value: Any?): Any? =
    when (value) {
      is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
      is JSONArray -> List(value.length()) { plain(value.get(it)) }
      else -> value
    }

  @Test
  fun `valid options come back with their defaults`() {
    for (case in JSONObject(read("specs.json")).getJSONArray("valid").objects()) {
      val name = case.getString("name")
      val kind = checkNotNull(ItemKind.fromJson(case.getString("kind")))
      val spec = parser.parse(kind, case.getJSONObject("input").toString())
      assertEquals(name, plain(case.getJSONObject("output")), plain(SpecParser.write(spec)))
      assertEquals(name, spec, parser.parse(kind, case.getJSONObject("output").toString()))
    }
  }

  @Test
  fun `errors name the field and the reason`() {
    for (case in JSONObject(read("specs.json")).getJSONArray("invalid").objects()) {
      val kind = checkNotNull(ItemKind.fromJson(case.getString("kind")))
      val message = case.getString("message")
      val error =
        assertThrows(message, SpecException::class.java) {
          parser.parse(kind, case.getJSONObject("input").toString())
        }
      assertEquals(message, error.message)
    }
  }

  @Test
  fun `options of the test run`() {
    val texts = TestTexts(title = "Test", body = "How it looks", action = "Done")
    val now = Instant.parse("2026-12-22T07:00:00.500Z")
    val cases = JSONObject(read("run-test.json"))
    for (case in cases.getJSONArray("valid").objects()) {
      val spec = parser.parseTest(case.getJSONObject("input").toString(), texts, now)
      val written = SpecParser.write(spec)
      assertEquals(case.getString("name"), plain(case.getJSONObject("output")), plain(written))
      val stored = SpecParser(rejectUnknownKeys = false).parseReminder(written.toString())
      assertEquals(case.getString("name"), spec, stored)
    }
    for (case in cases.getJSONArray("invalid").objects()) {
      val message = case.getString("message")
      val error =
        assertThrows(message, SpecException::class.java) {
          parser.parseTest(case.getJSONObject("input").toString(), texts, now)
        }
      assertEquals(message, error.message)
    }
  }

  @Test
  fun `next occurrences`() {
    for (case in JSONArray(read("occurrences.json")).objects()) {
      val name = case.getString("name")
      val item = JSONObject().put("id", "x").put("title", "x").put("schedule", case.get("schedule"))
      val schedule = parser.parseAlarm(item.toString()).schedule
      val zone = ZoneId.of(case.getString("zone"))
      var now = Instant.parse(case.getString("after"))
      for (next in case.getJSONArray("next").objects()) {
        val found = OccurrenceCalculator.next(schedule, now, zone)
        assertEquals(name, next.getString("key"), found?.key)
        assertEquals(name, Instant.parse(next.getString("at")), found?.at)
        assertEquals(name, found, OccurrenceCalculator.find(schedule, next.getString("key"), zone))
        now = checkNotNull(found).at
      }
      if (case.has("ends")) assertNull(name, OccurrenceCalculator.next(schedule, now, zone))
    }
  }

  @Test
  fun chains() {
    val start = Instant.parse("2026-12-22T22:30:00Z")
    val cases = JSONArray(read("chains.json")).objects()
    assertTrue(cases.isNotEmpty())
    for (case in cases) {
      val stages =
        case.getJSONArray("stages").objects().map {
          Stage(
            afterMinutes = it.getInt("afterMinutes"),
            title = "Water the plants",
            level = checkNotNull(Level.fromJson(it.getString("level"))),
            repeatEveryMinutes = if (it.has("repeatCount")) it.getInt("repeatEveryMinutes") else null,
            repeatCount = if (it.has("repeatCount")) it.getInt("repeatCount") else null,
          )
        }
      val end = if (case.has("endMinute")) start.plusSeconds(case.getLong("endMinute") * 60) else null
      val chain =
        StagePlanner.chain(stages, start, end).map {
          listOf(Duration.between(start, it.at).toMinutes().toInt(), it.stageIndex, it.repeatIndex)
        }
      val expected =
        case.getJSONArray("triggers").objects().map {
          listOf(it.getInt("minute"), it.getInt("stage"), it.getInt("repeat"))
        }
      assertEquals(case.getString("name"), expected, chain)
    }
  }
}
