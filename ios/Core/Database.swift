import Foundation
import SQLite3

struct DatabaseError: Error, CustomStringConvertible {
  let code: Int32
  let description: String

  /// The file is there but its content is not usable. Everything else may work again later, for
  /// example a file that is locked until the phone is unlocked for the first time.
  var isDamage: Bool { code & 0xFF == SQLITE_CORRUPT || code & 0xFF == SQLITE_NOTADB }
}

/// One row of a result. Columns are counted from 0.
struct Row {
  fileprivate let statement: OpaquePointer

  func isNull(_ column: Int32) -> Bool {
    sqlite3_column_type(statement, column) == SQLITE_NULL
  }

  func int(_ column: Int32) -> Int { Int(sqlite3_column_int64(statement, column)) }

  func text(_ column: Int32) -> String? {
    sqlite3_column_text(statement, column).map { String(cString: $0) }
  }

  func instant(_ column: Int32) -> Instant? {
    isNull(column) ? nil : Instant(millis: sqlite3_column_int64(statement, column))
  }
}

/// A small wrapper around SQLite. Use it from one thread at a time.
final class Database {
  static let schemaVersion = 1

  private var handle: OpaquePointer?

  /// Opens the database at `path` and brings its tables up to date.
  init(path: String) throws {
    var flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX
    #if os(iOS)
      // Reactions on a notification arrive while the phone is locked.
      flags |= SQLITE_OPEN_FILEPROTECTION_COMPLETEUNTILFIRSTUSERAUTHENTICATION
    #endif
    let result = sqlite3_open_v2(path, &handle, flags, nil)
    guard result == SQLITE_OK else {
      let error = lastError(result)
      sqlite3_close_v2(handle)
      throw error
    }
    do {
      sqlite3_busy_timeout(handle, 5000)
      // A finished transaction has to survive a sudden loss of power.
      try run("PRAGMA synchronous = FULL")
      let problems = try query("PRAGMA quick_check(1)") { $0.text(0) ?? "" }
      if problems != ["ok"] {
        throw DatabaseError(code: SQLITE_CORRUPT, description: "The check of the database failed")
      }
      try transaction { try migrate() }
    } catch {
      sqlite3_close_v2(handle)
      throw error
    }
  }

  deinit {
    sqlite3_close_v2(handle)
  }

  /// Runs a statement and returns the number of changed rows.
  @discardableResult
  func run(_ sql: String, _ arguments: Any?...) throws -> Int {
    try execute(sql, arguments) { _ in }
    return Int(sqlite3_changes(handle))
  }

  func query<T>(_ sql: String, _ arguments: Any?..., read: (Row) throws -> T) throws -> [T] {
    var rows: [T] = []
    try execute(sql, arguments) { rows.append(try read($0)) }
    return rows
  }

  /// All or nothing. The write lock is taken at once, so two connections never decide on old data.
  func transaction<T>(_ block: () throws -> T) throws -> T {
    try run("BEGIN IMMEDIATE")
    do {
      let result = try block()
      try run("COMMIT")
      return result
    } catch {
      _ = try? run("ROLLBACK")
      throw error
    }
  }

  private func execute(_ sql: String, _ arguments: [Any?], _ read: (Row) throws -> Void) throws {
    var statement: OpaquePointer?
    let prepared = sqlite3_prepare_v2(handle, sql, -1, &statement, nil)
    guard prepared == SQLITE_OK, let statement else { throw lastError(prepared) }
    defer { sqlite3_finalize(statement) }
    for (index, argument) in arguments.enumerated() {
      let result = bind(argument, to: statement, at: Int32(index + 1))
      guard result == SQLITE_OK else { throw lastError(result) }
    }
    while true {
      let step = sqlite3_step(statement)
      if step == SQLITE_DONE { return }
      guard step == SQLITE_ROW else { throw lastError(step) }
      try read(Row(statement: statement))
    }
  }

  private func bind(_ value: Any?, to statement: OpaquePointer, at index: Int32) -> Int32 {
    switch value {
    case nil: return sqlite3_bind_null(statement, index)
    case let value as String:
      // SQLite copies the text, because Swift frees it right after this call.
      let copy = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
      return sqlite3_bind_text(statement, index, value, -1, copy)
    case let value as Instant: return sqlite3_bind_int64(statement, index, value.millis)
    case let value as Bool: return sqlite3_bind_int64(statement, index, value ? 1 : 0)
    case let value as Int: return sqlite3_bind_int64(statement, index, Int64(value))
    default: return SQLITE_MISMATCH
    }
  }

  private func lastError(_ code: Int32) -> DatabaseError {
    let text = handle.map { String(cString: sqlite3_errmsg($0)) } ?? "out of memory"
    return DatabaseError(code: code, description: text)
  }

  // Tables

  /// Add one step per version and never drop or recreate a table, so no item and no undelivered
  /// event is lost by an app update. Every step needs a test that starts with old data.
  ///
  /// A newer version than this one stays as it is: the user installed an older app, and newer
  /// columns are ignored.
  private func migrate() throws {
    let version = try query("PRAGMA user_version") { $0.int(0) }.first ?? 0
    if version >= Database.schemaVersion { return }
    if version < 1 { try createTables() }
    try run("PRAGMA user_version = \(Database.schemaVersion)")
  }

  private func createTables() throws {
    try run(
      """
      CREATE TABLE specs (
        id TEXT PRIMARY KEY NOT NULL,
        kind TEXT NOT NULL,
        json TEXT NOT NULL,
        active_from TEXT NOT NULL,
        active_from_low TEXT,
        updated_at INTEGER NOT NULL
      )
      """
    )
    try run(
      """
      CREATE TABLE occurrences (
        spec_id TEXT NOT NULL,
        occurrence TEXT NOT NULL,
        status TEXT NOT NULL,
        started_at INTEGER,
        progress_at INTEGER,
        snoozed_until INTEGER,
        stage INTEGER NOT NULL DEFAULT 0,
        rings_until INTEGER,
        rings_through TEXT,
        updated_at INTEGER NOT NULL,
        PRIMARY KEY (spec_id, occurrence)
      )
      """
    )
    try run(
      """
      CREATE TABLE outbox (
        seq INTEGER PRIMARY KEY AUTOINCREMENT,
        spec_id TEXT NOT NULL UNIQUE,
        occurrence TEXT NOT NULL,
        stage INTEGER NOT NULL,
        level TEXT NOT NULL,
        planned_at INTEGER NOT NULL,
        missed INTEGER NOT NULL,
        silent INTEGER NOT NULL,
        attempts INTEGER NOT NULL DEFAULT 0
      )
      """
    )
    try run(
      """
      CREATE TABLE registrations (
        identifier TEXT PRIMARY KEY NOT NULL,
        system TEXT NOT NULL,
        spec_id TEXT NOT NULL,
        occurrence TEXT,
        nudge INTEGER NOT NULL,
        at INTEGER NOT NULL,
        local TEXT,
        zone TEXT NOT NULL
      )
      """
    )
    try run(
      """
      CREATE TABLE events (
        seq INTEGER PRIMARY KEY AUTOINCREMENT,
        event_id TEXT NOT NULL UNIQUE,
        dedupe_key TEXT UNIQUE,
        json TEXT NOT NULL
      )
      """
    )
    try run("CREATE TABLE meta (name TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
  }
}

extension Database {
  /// Opens the database in `folder`. A damaged file is kept as a copy and replaced by an empty one.
  static func open(in folder: URL) throws -> (database: Database, wasDamaged: Bool) {
    var folder = folder
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    // What is planned belongs to this phone. On a new one the app plans again.
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try? folder.setResourceValues(values)

    let file = folder.appendingPathComponent("persistent-alarm.db")
    do {
      return (try Database(path: file.path), false)
    } catch let error as DatabaseError where error.isDamage {
      let copy = file.appendingPathExtension("corrupt")
      try? FileManager.default.removeItem(at: copy)
      try FileManager.default.moveItem(at: file, to: copy)
      try? FileManager.default.removeItem(atPath: file.path + "-journal")
      return (try Database(path: file.path), true)
    }
  }
}
