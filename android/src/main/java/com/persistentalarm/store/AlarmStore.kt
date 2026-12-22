package com.persistentalarm.store

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.persistentalarm.core.AlarmEvent
import com.persistentalarm.core.ItemKind
import com.persistentalarm.core.ItemSpec
import com.persistentalarm.core.ItemState
import com.persistentalarm.core.Level
import com.persistentalarm.core.OccurrenceState
import com.persistentalarm.core.OccurrenceStatus
import com.persistentalarm.core.PlannedTrigger
import com.persistentalarm.core.SpecException
import com.persistentalarm.core.SpecParser
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeParseException

/** An item as it is stored. */
internal data class StoredItem(
  val spec: ItemSpec,
  val state: ItemState,
  val next: PlannedNext?,
)

/** The trigger that is registered for an item. */
internal data class PlannedNext(val at: Instant, val occurrence: String, val level: Level)

internal enum class PresentationMode(val text: String) {
  /** A notification with the actions of the item. */
  NOTIFY("notify"),

  /** A silent notification about an alarm that did not ring or was not heard. */
  MISSED("missed"),

  /** Sound and vibration through the ringing service. */
  RING("ring"),

  /** An insistent notification, because the ringing service could not run. */
  BACKUP("backup");

  val rings: Boolean
    get() = this == RING || this == BACKUP
}

/**
 * Something that still has to be shown, or that is ringing.
 *
 * It is written in the same transaction as the event, so a crash or a reboot between "due" and
 * "shown" loses nothing.
 */
internal data class Presentation(
  val seq: Long,
  val id: String,
  val occurrence: String,
  val mode: PresentationMode,
  val silent: Boolean,
  val stageIndex: Int,
  val level: Level,
  val plannedAt: Instant,
  /** Set while it rings. */
  val startedAt: Instant?,
  val attempts: Int,
)

internal data class StoredEvent(val eventId: String, val json: String)

/** Typed access to the database. All writes go through [transaction]. */
internal class AlarmStore(private val helper: AlarmDatabase) {
  private val parser = SpecParser(rejectUnknownKeys = false)

  fun <T> transaction(block: (Transaction) -> T): T {
    val db = helper.writableDatabase
    db.beginTransaction()
    try {
      val result = block(Transaction(db))
      db.setTransactionSuccessful()
      return result
    } finally {
      db.endTransaction()
    }
  }

  inner class Transaction(private val db: SQLiteDatabase) {
    private val recorded = mutableListOf<AlarmEvent>()

    /** The events added in this transaction. */
    val events: List<AlarmEvent>
      get() = recorded

    // Items

    fun ids(): List<String> =
      db.rawQuery("SELECT id FROM specs ORDER BY id", null).use { rows ->
        rows.map { it.getString(0) }
      }

    fun exists(id: String): Boolean =
      db.rawQuery("SELECT 1 FROM specs WHERE id = ?", arrayOf(id)).use { it.moveToFirst() }

    /** Reads an item. Throws [SpecException] when the stored description cannot be read. */
    fun item(id: String): StoredItem? =
      db
        .rawQuery(
          """
          SELECT kind, json, active_from, active_from_low, next_at, next_occurrence, next_level
          FROM specs WHERE id = ?
          """,
          arrayOf(id),
        )
        .use { row ->
          if (!row.moveToFirst()) return null
          val kind =
            ItemKind.fromJson(row.getString(0)) ?: throw SpecException("kind", "is unknown")
          StoredItem(
            spec = parser.parse(kind, row.getString(1)),
            state =
              ItemState(
                activeFrom =
                  local(row.getString(2)) ?: throw SpecException("active_from", "is not a local time"),
                activeFromLow = row.text(3)?.let { local(it) },
                occurrences = occurrences(id).associateBy { it.key },
              ),
            next = row.next(4),
          )
        }

    fun putItem(spec: ItemSpec, activeFrom: LocalDateTime, now: Instant) {
      val values =
        ContentValues().apply {
          put("id", spec.id)
          put("kind", spec.kind.json)
          put("json", SpecParser.write(spec).toString())
          put("active_from", activeFrom.toString())
          putNull("active_from_low")
          put("updated_at", now.toEpochMilli())
        }
      if (db.update("specs", values, "id = ?", arrayOf(spec.id)) == 0) {
        db.insertOrThrow("specs", null, values)
      }
    }

    fun setActiveFromLow(id: String, value: LocalDateTime) {
      val values = ContentValues().apply { put("active_from_low", value.toString()) }
      db.update("specs", values, "id = ?", arrayOf(id))
    }

    fun setNext(id: String, next: PlannedTrigger?) {
      val values =
        ContentValues().apply {
          put("next_at", next?.at?.toEpochMilli())
          put("next_occurrence", next?.key)
          put("next_level", next?.level?.json)
        }
      db.update("specs", values, "id = ?", arrayOf(id))
    }

    /** All registered triggers. Works even for an item whose description cannot be read. */
    fun allNext(): Map<String, PlannedNext?> =
      db.rawQuery("SELECT id, next_at, next_occurrence, next_level FROM specs", null).use { rows ->
        rows.map { it.getString(0) to it.next(1) }.toMap()
      }

    /** Removes an item with its state. Events stay until the app has received them. */
    fun deleteItem(id: String): Boolean {
      val arguments = arrayOf(id)
      db.delete("occurrences", "spec_id = ?", arguments)
      db.delete("presentations", "spec_id = ?", arguments)
      return db.delete("specs", "id = ?", arguments) > 0
    }

    // Occurrences

    private fun occurrences(id: String): List<OccurrenceState> =
      db
        .rawQuery(
          """
          SELECT occurrence, status, started_at, progress_at, snoozed_until, stage, visible
          FROM occurrences WHERE spec_id = ?
          """,
          arrayOf(id),
        )
        .use { rows ->
          rows.map { row ->
            OccurrenceState(
              key = row.getString(0),
              status = OccurrenceStatus.fromJson(row.getString(1)) ?: OccurrenceStatus.EXPIRED,
              startedAt = row.instant(2),
              progressAt = row.instant(3),
              snoozedUntil = row.instant(4),
              stageIndex = row.getInt(5),
              visible = row.getInt(6) != 0,
            )
          }
        }

    fun putOccurrence(id: String, state: OccurrenceState, now: Instant) {
      val values =
        ContentValues().apply {
          put("spec_id", id)
          put("occurrence", state.key)
          put("status", state.status.json)
          put("started_at", state.startedAt?.toEpochMilli())
          put("progress_at", state.progressAt?.toEpochMilli())
          put("snoozed_until", state.snoozedUntil?.toEpochMilli())
          put("stage", state.stageIndex)
          put("visible", state.visible)
          put("updated_at", now.toEpochMilli())
        }
      db.insertWithOnConflict("occurrences", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * Marks an occurrence as completed. Returns true for exactly one caller, no matter how many try,
     * because the database decides which update is the first.
     */
    fun markCompleted(id: String, occurrence: String, now: Instant): Boolean {
      val updated =
        db
          .compileStatement(
            """
            UPDATE occurrences SET status = 'completed', snoozed_until = NULL, visible = 0, updated_at = ?
            WHERE spec_id = ? AND occurrence = ? AND status <> 'completed'
            """
          )
          .use { statement ->
            statement.bindLong(1, now.toEpochMilli())
            statement.bindString(2, id)
            statement.bindString(3, occurrence)
            statement.executeUpdateDelete()
          }
      if (updated > 0) return true
      val values =
        ContentValues().apply {
          put("spec_id", id)
          put("occurrence", occurrence)
          put("status", OccurrenceStatus.COMPLETED.json)
          put("updated_at", now.toEpochMilli())
        }
      return db.insertWithOnConflict("occurrences", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    fun setStatus(id: String, occurrence: String, status: OccurrenceStatus, now: Instant) {
      val values =
        ContentValues().apply {
          put("status", status.json)
          putNull("snoozed_until")
          put("visible", false)
          put("updated_at", now.toEpochMilli())
        }
      db.update(
        "occurrences",
        values,
        "spec_id = ? AND occurrence = ? AND status <> 'completed'",
        arrayOf(id, occurrence),
      )
    }

    fun setVisible(id: String, occurrence: String, visible: Boolean) {
      val values = ContentValues().apply { put("visible", visible) }
      db.update(
        "occurrences",
        values,
        "spec_id = ? AND occurrence = ?",
        arrayOf(id, occurrence),
      )
    }

    fun deleteOccurrence(id: String, occurrence: String) {
      db.delete("occurrences", "spec_id = ? AND occurrence = ?", arrayOf(id, occurrence))
    }

    /** Keeps the newest [keep] closed occurrences. Counting instead of comparing dates is safe when the clock is wrong. */
    fun pruneOccurrences(id: String, keep: Int) {
      db.execSQL(
        """
        DELETE FROM occurrences WHERE spec_id = ? AND status <> 'open' AND occurrence NOT IN
          (SELECT occurrence FROM occurrences WHERE spec_id = ? ORDER BY occurrence DESC LIMIT ?)
        """,
        arrayOf<Any>(id, id, keep),
      )
    }

    // Presentations

    /** Replaces whatever is waiting to be shown for the item. */
    fun putPresentation(
      id: String,
      occurrence: String,
      mode: PresentationMode,
      stageIndex: Int,
      level: Level,
      plannedAt: Instant,
      silent: Boolean = false,
    ) {
      val values =
        ContentValues().apply {
          put("spec_id", id)
          put("occurrence", occurrence)
          put("mode", mode.text)
          put("silent", silent)
          put("stage", stageIndex)
          put("level", level.json)
          put("planned_at", plannedAt.toEpochMilli())
        }
      db.delete("presentations", "spec_id = ?", arrayOf(id))
      db.insertOrThrow("presentations", null, values)
    }

    fun presentations(): List<Presentation> =
      db
        .rawQuery(
          """
          SELECT seq, spec_id, occurrence, mode, silent, stage, level, planned_at, started_at, attempts
          FROM presentations ORDER BY seq
          """,
          null,
        )
        .use { rows ->
          rows.map { row ->
            Presentation(
              seq = row.getLong(0),
              id = row.getString(1),
              occurrence = row.getString(2),
              mode =
                PresentationMode.entries.firstOrNull { it.text == row.getString(3) }
                  ?: PresentationMode.NOTIFY,
              silent = row.getInt(4) != 0,
              stageIndex = row.getInt(5),
              level = Level.fromJson(row.getString(6)) ?: Level.NORMAL,
              plannedAt = Instant.ofEpochMilli(row.getLong(7)),
              startedAt = row.instant(8),
              attempts = row.getInt(9),
            )
          }
        }

    fun presentation(id: String): Presentation? = presentations().firstOrNull { it.id == id }

    /** The one item that rings at the moment. */
    fun ringing(): Presentation? =
      presentations().firstOrNull { it.mode.rings && it.startedAt != null }

    fun updatePresentation(seq: Long, mode: PresentationMode, startedAt: Instant?, attempts: Int) {
      val values =
        ContentValues().apply {
          put("mode", mode.text)
          put("started_at", startedAt?.toEpochMilli())
          put("attempts", attempts)
        }
      db.update("presentations", values, "seq = ?", arrayOf(seq.toString()))
    }

    /** Returns false when the presentation was replaced or removed in the meantime. */
    fun deletePresentation(seq: Long): Boolean =
      db.delete("presentations", "seq = ?", arrayOf(seq.toString())) > 0

    // Events

    /** Adds an event. An event with a [dedupeKey] that was used before is dropped. */
    fun addEvent(event: AlarmEvent, dedupeKey: String? = null): Boolean {
      val values =
        ContentValues().apply {
          put("event_id", event.eventId)
          put("dedupe_key", dedupeKey)
          put("json", event.toJson().toString())
        }
      if (dedupeKey == null) {
        db.insertOrThrow("events", null, values)
      } else if (
        db.insertWithOnConflict("events", null, values, SQLiteDatabase.CONFLICT_IGNORE) == -1L
      ) {
        return false
      }
      recorded += event
      return true
    }

    fun events(limit: Int): List<StoredEvent> =
      db
        .rawQuery(
          "SELECT event_id, json FROM events ORDER BY seq LIMIT ?",
          arrayOf(limit.toString()),
        )
        .use { rows -> rows.map { StoredEvent(it.getString(0), it.getString(1)) } }

    fun deleteEvents(eventIds: Collection<String>) {
      eventIds.forEach { db.delete("events", "event_id = ?", arrayOf(it)) }
    }

    // Values

    fun meta(name: String): String? =
      db.rawQuery("SELECT value FROM meta WHERE name = ?", arrayOf(name)).use {
        if (it.moveToFirst()) it.getString(0) else null
      }

    fun setMeta(name: String, value: String) {
      val values =
        ContentValues().apply {
          put("name", name)
          put("value", value)
        }
      db.insertWithOnConflict("meta", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }
  }

  private companion object {
    fun <T> Cursor.map(read: (Cursor) -> T): List<T> {
      val result = ArrayList<T>(count)
      while (moveToNext()) result += read(this)
      return result
    }

    fun Cursor.text(column: Int): String? = if (isNull(column)) null else getString(column)

    fun Cursor.instant(column: Int): Instant? =
      if (isNull(column)) null else Instant.ofEpochMilli(getLong(column))

    /** Reads a planned trigger from three columns that start at [column]. */
    fun Cursor.next(column: Int): PlannedNext? {
      val at = instant(column) ?: return null
      val occurrence = text(column + 1) ?: return null
      val level = text(column + 2)?.let { Level.fromJson(it) } ?: return null
      return PlannedNext(at, occurrence, level)
    }

    fun local(text: String): LocalDateTime? =
      try {
        LocalDateTime.parse(text)
      } catch (error: DateTimeParseException) {
        Log.e("PersistentAlarm", "Unreadable local time in the alarm database", error)
        null
      }
  }
}
