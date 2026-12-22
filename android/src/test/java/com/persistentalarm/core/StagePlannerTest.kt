package com.persistentalarm.core

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StagePlannerTest {
  private val start = Instant.parse("2026-12-22T22:30:00Z")

  private fun stage(after: Int, level: Level, every: Int? = null, count: Int? = null) =
    Stage(after, "Water the plants", null, level, every, count)

  private fun minutes(chain: List<ChainTrigger>) =
    chain.map { (it.at.epochSecond - start.epochSecond) / 60 }

  @Test
  fun `stages are ordered by time and may cross midnight`() {
    val chain =
      StagePlanner.chain(listOf(stage(120, Level.LOUD), stage(0, Level.QUIET)), start, null)
    assertEquals(listOf(0L, 120L), minutes(chain))
    assertEquals(listOf(Level.QUIET, Level.LOUD), chain.map { it.level })
    assertEquals(Instant.parse("2026-12-23T00:30:00Z"), chain.last().at)
  }

  @Test
  fun `repeats come in addition to the stage and go on during later stages`() {
    val chain =
      StagePlanner.chain(
        listOf(stage(0, Level.QUIET, every = 10, count = 3), stage(15, Level.NORMAL)),
        start,
        null,
      )
    assertEquals(listOf(0L, 10L, 15L, 20L, 30L), minutes(chain))
    assertEquals(listOf(0, 1, 0, 2, 3), chain.map { it.repeatIndex })
  }

  @Test
  fun `the louder stage wins when two meet`() {
    val chain =
      StagePlanner.chain(
        listOf(stage(10, Level.LOUD), stage(0, Level.QUIET, every = 10, count = 2)),
        start,
        null,
      )
    assertEquals(listOf(0L, 10L, 20L), minutes(chain))
    assertEquals(Level.LOUD, chain[1].level)
  }

  @Test
  fun `the chain ends when the next occurrence starts`() {
    val stages = listOf(stage(0, Level.QUIET), stage(60, Level.NORMAL), stage(61, Level.LOUD))
    val chain = StagePlanner.chain(stages, start, start.plusSeconds(3600))
    assertEquals(listOf(0L), minutes(chain))
  }

  @Test
  fun `offsets are elapsed minutes across a daylight saving change`() {
    val zone = ZoneId.of("Europe/Berlin")
    val schedule = Schedule.Once(java.time.LocalDateTime.parse("2026-03-29T01:30"))
    val occurrence = checkNotNull(OccurrenceCalculator.find(schedule, "2026-03-29T01:30", zone))
    val chain = StagePlanner.chain(listOf(stage(60, Level.NORMAL)), occurrence.at, null)
    // 01:30 plus one hour is 03:30 on the clock, because 02:00 to 03:00 does not exist.
    assertEquals(3, chain.single().at.atZone(zone).hour)
    assertEquals(30, chain.single().at.atZone(zone).minute)
  }

  @Test
  fun `a large chain stays strictly ordered`() {
    val chain =
      StagePlanner.chain(
        listOf(stage(0, Level.QUIET, 3, 400), stage(1, Level.NORMAL, 5, 400)),
        start,
        null,
      )
    assertTrue(chain.zipWithNext().all { (first, second) -> first.at.isBefore(second.at) })
  }
}
