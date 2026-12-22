package com.persistentalarm.store

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * The database of the library.
 *
 * It lives in device protected storage, because alarms have to work after a reboot before the phone
 * is unlocked for the first time. Use [get], so the whole process shares one connection.
 */
internal class AlarmDatabase(context: Context, name: String? = NAME) :
  SQLiteOpenHelper(
    context.createDeviceProtectedStorageContext(),
    name,
    null,
    VERSION,
    { database -> keepCorruptFile(database) },
  ) {

  init {
    // Without write-ahead logging a finished transaction survives a sudden loss of power.
    setWriteAheadLoggingEnabled(false)
  }

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE specs (
        id TEXT PRIMARY KEY NOT NULL,
        kind TEXT NOT NULL,
        json TEXT NOT NULL,
        active_from TEXT NOT NULL,
        active_from_low TEXT,
        next_at INTEGER,
        next_occurrence TEXT,
        next_level TEXT,
        updated_at INTEGER NOT NULL
      )
      """
    )
    db.execSQL(
      """
      CREATE TABLE occurrences (
        spec_id TEXT NOT NULL,
        occurrence TEXT NOT NULL,
        status TEXT NOT NULL,
        started_at INTEGER,
        progress_at INTEGER,
        snoozed_until INTEGER,
        stage INTEGER NOT NULL DEFAULT 0,
        visible INTEGER NOT NULL DEFAULT 0,
        updated_at INTEGER NOT NULL,
        PRIMARY KEY (spec_id, occurrence)
      )
      """
    )
    db.execSQL(
      """
      CREATE TABLE presentations (
        seq INTEGER PRIMARY KEY AUTOINCREMENT,
        spec_id TEXT NOT NULL UNIQUE,
        occurrence TEXT NOT NULL,
        mode TEXT NOT NULL,
        silent INTEGER NOT NULL DEFAULT 0,
        stage INTEGER NOT NULL,
        level TEXT NOT NULL,
        planned_at INTEGER NOT NULL,
        started_at INTEGER,
        attempts INTEGER NOT NULL DEFAULT 0
      )
      """
    )
    db.execSQL(
      """
      CREATE TABLE events (
        seq INTEGER PRIMARY KEY AUTOINCREMENT,
        event_id TEXT NOT NULL UNIQUE,
        dedupe_key TEXT UNIQUE,
        json TEXT NOT NULL
      )
      """
    )
    db.execSQL("CREATE TABLE meta (name TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
  }

  /**
   * Add one step per version here and never drop or recreate a table, so no item and no undelivered
   * event is lost by an app update. Every step needs a test that starts with old data.
   */
  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    var version = oldVersion
    while (version < newVersion) {
      when (version) {
        // 1 -> migrateFrom1(db)
        else -> Log.w(TAG, "No migration needed from schema version $version")
      }
      version += 1
    }
  }

  /** Keeps the data when the user installs an older app version. Newer columns are ignored. */
  override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    Log.w(TAG, "Schema version $oldVersion is newer than $newVersion, keeping the data")
  }

  companion object {
    const val NAME = "persistent-alarm.db"
    const val VERSION = 1
    private const val TAG = "PersistentAlarm"
    private const val CORRUPT_SUFFIX = ".corrupt"

    @Volatile private var instance: AlarmDatabase? = null

    fun get(context: Context): AlarmDatabase =
      instance
        ?: synchronized(this) {
          instance ?: AlarmDatabase(context.applicationContext ?: context).also { instance = it }
        }

    /** True once after a damaged database had to be replaced by an empty one. */
    fun takeCorruptionNotice(context: Context): Boolean {
      val database = context.createDeviceProtectedStorageContext().getDatabasePath(NAME)
      val notice = File(database.path + CORRUPT_SUFFIX + ".notice")
      return notice.exists() && notice.delete()
    }

    /** Android deletes a damaged database. This keeps a copy and leaves a note for the app. */
    private fun keepCorruptFile(database: SQLiteDatabase) {
      val path = database.path
      Log.e(TAG, "The alarm database is damaged and has to be replaced")
      if (path != null && path != ":memory:") {
        try {
          File(path).copyTo(File(path + CORRUPT_SUFFIX), overwrite = true)
          File("$path$CORRUPT_SUFFIX.notice").createNewFile()
        } catch (error: IOException) {
          Log.e(TAG, "Could not keep a copy of the damaged database", error)
        }
      }
      android.database.DefaultDatabaseErrorHandler().onCorruption(database)
    }
  }
}
