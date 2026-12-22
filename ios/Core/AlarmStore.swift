import Foundation

/// An item as it is stored.
struct StoredItem: Equatable {
  let spec: ItemSpec
  let state: ItemState
}

/// A notification that has to be shown right away.
///
/// It is written in the same transaction as the event, so a crash between "due" and "shown" loses
/// nothing.
struct WaitingNotification: Equatable {
  let seq: Int
  let id: String
  let occurrence: String
  let stageIndex: Int
  let level: Level
  let plannedAt: Instant
  /// Tells about an alarm that did not ring.
  let missed: Bool
  let silent: Bool
  let attempts: Int
}

/// A trigger that iOS has confirmed.
struct Registration: Equatable {
  let identifier: String
  let system: TriggerSystem
  let id: String
  /// Nil for an alarm that repeats every week.
  let occurrence: String?
  /// Counts the repeats of an alarm that rings through notifications. 0 is the alarm itself.
  let nudge: Int
  /// When it fires. For a weekly alarm the time up to which its occurrences are recorded.
  let at: Instant
  /// Set when it fires at a local time, wherever the phone is then.
  let local: LocalDateTime?
  /// The time zone in which `at` was computed.
  let zone: String
}

struct StoredEvent: Equatable {
  let eventId: String
  let json: String
}

/// Typed access to the database. All access goes through `transaction`.
final class AlarmStore {
  private let database: Database

  init(_ database: Database) {
    self.database = database
  }

  func transaction<T>(_ block: (Transaction) throws -> T) throws -> T {
    try database.transaction { try block(Transaction(database)) }
  }

  final class Transaction {
    private let db: Database
    /// The events added in this transaction.
    private(set) var events: [AlarmEvent] = []

    fileprivate init(_ database: Database) {
      db = database
    }

    // Items

    func ids() throws -> [String] {
      try db.query("SELECT id FROM specs ORDER BY id") { $0.text(0) ?? "" }
    }

    func exists(_ id: String) throws -> Bool {
      try !db.query("SELECT 1 FROM specs WHERE id = ?", id) { _ in true }.isEmpty
    }

    /// Reads an item. Throws `SpecError` when the stored description cannot be read.
    func item(_ id: String) throws -> StoredItem? {
      let rows = try db.query(
        "SELECT kind, json, active_from, active_from_low FROM specs WHERE id = ?",
        id
      ) { row in
        (row.text(0) ?? "", row.text(1) ?? "", row.text(2) ?? "", row.text(3))
      }
      guard let (kindText, json, from, low) = rows.first else { return nil }
      guard let kind = ItemKind(rawValue: kindText) else {
        throw SpecError(path: "kind", reason: "is unknown")
      }
      guard let activeFrom = LocalTimes.parseKey(from) else {
        throw SpecError(path: "active_from", reason: "is not a local time")
      }
      return StoredItem(
        spec: try SpecParser(rejectUnknownKeys: false).parse(kind, json),
        state: ItemState(
          activeFrom: activeFrom,
          activeFromLow: low.flatMap { LocalTimes.parseKey($0) },
          occurrences: try occurrences(id)
        )
      )
    }

    func putItem(_ spec: ItemSpec, activeFrom: LocalDateTime, now: Instant) throws {
      try db.run(
        """
        INSERT OR REPLACE INTO specs (id, kind, json, active_from, active_from_low, updated_at)
        VALUES (?, ?, ?, ?, NULL, ?)
        """,
        spec.id, spec.kind.rawValue, Json.text(SpecWriter.write(spec)),
        LocalTimes.formatKey(activeFrom), now
      )
    }

    func setActiveFromLow(_ id: String, _ value: LocalDateTime) throws {
      try db.run(
        "UPDATE specs SET active_from_low = ? WHERE id = ?",
        LocalTimes.formatKey(value), id
      )
    }

    /// Removes an item with its state. Events stay until the app has received them.
    func deleteItem(_ id: String) throws {
      try db.run("DELETE FROM occurrences WHERE spec_id = ?", id)
      try db.run("DELETE FROM outbox WHERE spec_id = ?", id)
      try db.run("DELETE FROM specs WHERE id = ?", id)
    }

    // Occurrences

    private func occurrences(_ id: String) throws -> [String: OccurrenceState] {
      let states = try db.query(
        """
        SELECT occurrence, status, started_at, progress_at, snoozed_until, stage, rings_until,
          rings_through
        FROM occurrences WHERE spec_id = ?
        """,
        id
      ) { row in
        OccurrenceState(
          key: row.text(0) ?? "",
          status: row.text(1).flatMap(OccurrenceStatus.init) ?? .expired,
          startedAt: row.instant(2),
          progressAt: row.instant(3),
          snoozedUntil: row.instant(4),
          stageIndex: row.int(5),
          ringing: row.instant(6).map {
            Ringing(until: $0, system: row.text(7).flatMap(TriggerSystem.init) ?? .notification)
          }
        )
      }
      return Dictionary(uniqueKeysWithValues: states.map { ($0.key, $0) })
    }

    func putOccurrence(_ id: String, _ state: OccurrenceState, now: Instant) throws {
      try db.run(
        """
        INSERT OR REPLACE INTO occurrences (spec_id, occurrence, status, started_at, progress_at,
          snoozed_until, stage, rings_until, rings_through, updated_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        id, state.key, state.status.rawValue, state.startedAt, state.progressAt,
        state.snoozedUntil, state.stageIndex, state.ringing?.until,
        state.ringing?.system.rawValue, now
      )
    }

    /// Marks an occurrence as completed. Returns true for exactly one caller, no matter how many
    /// try, because the database decides which update is the first.
    func markCompleted(_ id: String, _ occurrence: String, now: Instant) throws -> Bool {
      let updated = try db.run(
        """
        UPDATE occurrences
        SET status = 'completed', snoozed_until = NULL, rings_until = NULL, updated_at = ?
        WHERE spec_id = ? AND occurrence = ? AND status <> 'completed'
        """,
        now, id, occurrence
      )
      if updated > 0 { return true }
      return try db.run(
        """
        INSERT OR IGNORE INTO occurrences (spec_id, occurrence, status, updated_at)
        VALUES (?, ?, 'completed', ?)
        """,
        id, occurrence, now
      ) > 0
    }

    /// Never takes a completion back.
    func setStatus(
      _ id: String,
      _ occurrence: String,
      _ status: OccurrenceStatus,
      now: Instant
    ) throws {
      try db.run(
        """
        UPDATE occurrences
        SET status = ?, snoozed_until = NULL, rings_until = NULL, updated_at = ?
        WHERE spec_id = ? AND occurrence = ? AND status <> 'completed'
        """,
        status.rawValue, now, id, occurrence
      )
    }

    func deleteOccurrence(_ id: String, _ occurrence: String) throws {
      try db.run("DELETE FROM occurrences WHERE spec_id = ? AND occurrence = ?", id, occurrence)
    }

    /// Keeps the newest closed occurrences. Counting instead of comparing dates is safe when the
    /// clock is wrong.
    func pruneOccurrences(_ id: String, keep: Int) throws {
      try db.run(
        """
        DELETE FROM occurrences WHERE spec_id = ? AND status <> 'open' AND occurrence NOT IN
          (SELECT occurrence FROM occurrences WHERE spec_id = ? ORDER BY occurrence DESC LIMIT ?)
        """,
        id, id, keep
      )
    }

    // Notifications that have to be shown right away

    /// Replaces whatever is waiting to be shown for the item.
    func putWaiting(
      _ id: String,
      _ occurrence: String,
      stageIndex: Int,
      level: Level,
      plannedAt: Instant,
      missed: Bool = false,
      silent: Bool = false
    ) throws {
      try deleteWaiting(id)
      try db.run(
        """
        INSERT INTO outbox (spec_id, occurrence, stage, level, planned_at, missed, silent)
        VALUES (?, ?, ?, ?, ?, ?, ?)
        """,
        id, occurrence, stageIndex, level.rawValue, plannedAt, missed, silent
      )
    }

    func waiting() throws -> [WaitingNotification] {
      try db.query(
        """
        SELECT seq, spec_id, occurrence, stage, level, planned_at, missed, silent, attempts
        FROM outbox ORDER BY seq
        """
      ) { row in
        WaitingNotification(
          seq: row.int(0),
          id: row.text(1) ?? "",
          occurrence: row.text(2) ?? "",
          stageIndex: row.int(3),
          level: row.text(4).flatMap(Level.init) ?? .normal,
          plannedAt: row.instant(5) ?? Instant(millis: 0),
          missed: row.int(6) != 0,
          silent: row.int(7) != 0,
          attempts: row.int(8)
        )
      }
    }

    func deleteWaiting(_ id: String, occurrence: String? = nil) throws {
      try db.run(
        "DELETE FROM outbox WHERE spec_id = ?1 AND (?2 IS NULL OR occurrence = ?2)",
        id, occurrence
      )
    }

    func deleteWaiting(seq: Int) throws {
      try db.run("DELETE FROM outbox WHERE seq = ?", seq)
    }

    func countAttempt(seq: Int) throws {
      try db.run("UPDATE outbox SET attempts = attempts + 1 WHERE seq = ?", seq)
    }

    // Triggers

    func registrations() throws -> [Registration] {
      try db.query(
        "SELECT identifier, system, spec_id, occurrence, nudge, at, local, zone FROM registrations"
      ) { row in
        Registration(
          identifier: row.text(0) ?? "",
          system: row.text(1).flatMap(TriggerSystem.init) ?? .notification,
          id: row.text(2) ?? "",
          occurrence: row.text(3),
          nudge: row.int(4),
          at: row.instant(5) ?? Instant(millis: 0),
          local: row.text(6).flatMap { LocalTimes.parseKey($0) },
          zone: row.text(7) ?? ""
        )
      }
    }

    func putRegistration(_ entry: Registration) throws {
      try db.run(
        """
        INSERT OR REPLACE INTO registrations (identifier, system, spec_id, occurrence, nudge, at,
          local, zone)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """,
        entry.identifier, entry.system.rawValue, entry.id, entry.occurrence, entry.nudge, entry.at,
        entry.local.map { LocalTimes.formatKey($0) }, entry.zone
      )
    }

    func deleteRegistrations(_ identifiers: some Sequence<String>) throws {
      for identifier in identifiers {
        try db.run("DELETE FROM registrations WHERE identifier = ?", identifier)
      }
    }

    // Events

    /// Adds an event. An event with a `dedupeKey` that was used before is dropped.
    @discardableResult
    func addEvent(_ event: AlarmEvent, dedupeKey: String? = nil) throws -> Bool {
      let added = try db.run(
        "INSERT OR IGNORE INTO events (event_id, dedupe_key, json) VALUES (?, ?, ?)",
        event.eventId, dedupeKey, Json.text(event.json)
      )
      if added > 0 { events.append(event) }
      return added > 0
    }

    func events(limit: Int) throws -> [StoredEvent] {
      try db.query("SELECT event_id, json FROM events ORDER BY seq LIMIT ?", limit) {
        StoredEvent(eventId: $0.text(0) ?? "", json: $0.text(1) ?? "")
      }
    }

    func deleteEvents(_ eventIds: [String]) throws {
      for id in eventIds { try db.run("DELETE FROM events WHERE event_id = ?", id) }
    }

    // Values

    func meta(_ name: String) throws -> String? {
      try db.query("SELECT value FROM meta WHERE name = ?", name) { $0.text(0) }.first ?? nil
    }

    func setMeta(_ name: String, _ value: String) throws {
      try db.run("INSERT OR REPLACE INTO meta (name, value) VALUES (?, ?)", name, value)
    }
  }
}
