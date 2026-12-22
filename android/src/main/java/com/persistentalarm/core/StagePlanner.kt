package com.persistentalarm.core

import java.time.Duration
import java.time.Instant

/** One planned notification or ringing of an occurrence. */
data class ChainTrigger(val at: Instant, val stageIndex: Int, val repeatIndex: Int, val level: Level)

/** Lays the stages of an item out in time. */
object StagePlanner {
  /**
   * All triggers of an occurrence that starts at [start], in order.
   *
   * Offsets are elapsed minutes, so a chain is not stretched by a daylight saving change. The chain
   * ends at [end], the start of the next occurrence. When two stages meet at the same instant the
   * louder one wins, and between equal levels the later one.
   */
  fun chain(stages: List<Stage>, start: Instant, end: Instant?): List<ChainTrigger> =
    stages
      .flatMapIndexed { index, stage ->
        val every = stage.repeatEveryMinutes ?: 0
        val repeats = if (every > 0) stage.repeatCount ?: 0 else 0
        (0..repeats).map { repeat ->
          val minutes = stage.afterMinutes.toLong() + repeat.toLong() * every
          ChainTrigger(start.plus(Duration.ofMinutes(minutes)), index, repeat, stage.level)
        }
      }
      .filter { end == null || it.at.isBefore(end) }
      .groupBy { it.at }
      .map { (_, same) -> same.maxWith(compareBy({ it.level }, { it.stageIndex })) }
      .sortedBy { it.at }
}
