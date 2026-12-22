package com.persistentalarm.store

import android.database.sqlite.SQLiteDatabase
import com.persistentalarm.core.AlarmEvent
import com.persistentalarm.core.EventType
import com.persistentalarm.core.OccurrenceStatus
import com.persistentalarm.engine.EngineHarness.Companion.TODAY
import com.persistentalarm.engine.EngineHarness.Companion.reminder
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AlarmStoreTest {
  private val context = RuntimeEnvironment.getApplication()
  private val now = Instant.parse("2026-12-22T07:00:00Z")
  private val from = LocalDateTime.parse("2026-12-22T07:00")

  private fun <T> withStore(name: String = "test.db", block: (AlarmStore) -> T): T {
    val database = AlarmDatabase(context, name)
    return try {
      block(AlarmStore(database))
    } finally {
      database.close()
    }
  }

  private fun event(type: EventType = EventType.FIRED) =
    AlarmEvent(type = type, id = "plants", occurrence = TODAY, at = now)

  @Test
  fun `items and events survive the end of the process`() {
    withStore { store ->
      store.transaction { tx ->
        tx.putItem(reminder(), from, now)
        tx.markCompleted("plants", TODAY, now)
        tx.addEvent(event())
      }
    }
    withStore { store ->
      store.transaction { tx ->
        val item = checkNotNull(tx.item("plants"))
        assertEquals(reminder(), item.spec)
        assertEquals(from, item.state.activeFrom)
        assertEquals(OccurrenceStatus.COMPLETED, item.state.occurrences[TODAY]?.status)
        assertEquals(1, tx.events(10).size)
      }
    }
  }

  @Test
  fun `the database is available before the first unlock and is not in the way of backups`() {
    withStore { store -> store.transaction { it.putItem(reminder(), from, now) } }
    val path = context.createDeviceProtectedStorageContext().getDatabasePath("test.db")
    assertTrue(path.exists())
    assertTrue(path.path != context.getDatabasePath("test.db").path)
  }

  @Test
  fun `a failing transaction leaves nothing behind`() {
    withStore { store ->
      assertThrows(IllegalStateException::class.java) {
        store.transaction { tx ->
          tx.putItem(reminder(), from, now)
          tx.addEvent(event())
          throw IllegalStateException()
        }
      }
      store.transaction { tx ->
        assertNull(tx.item("plants"))
        assertTrue(tx.events(10).isEmpty())
      }
    }
  }

  @Test
  fun `the database lets exactly one of many callers complete an occurrence`() {
    withStore { store ->
      val threads = 12
      val pool = Executors.newFixedThreadPool(threads)
      try {
        repeat(20) { round ->
          val barrier = CyclicBarrier(threads)
          val tasks =
            List(threads) {
              Callable {
                barrier.await(10, TimeUnit.SECONDS)
                store.transaction { tx ->
                  tx.markCompleted("plants", "occurrence-$round", now).also { first ->
                    if (first) tx.addEvent(event(EventType.COMPLETED))
                  }
                }
              }
            }
          assertEquals(1, pool.invokeAll(tasks).count { it.get(30, TimeUnit.SECONDS) })
        }
      } finally {
        pool.shutdownNow()
      }
      assertEquals(20, store.transaction { it.events(1000) }.size)
    }
  }

  @Test
  fun `a completed occurrence is never downgraded`() {
    withStore { store ->
      store.transaction { tx ->
        tx.markCompleted("plants", TODAY, now)
        tx.putItem(reminder(), from, now)
        tx.setStatus("plants", TODAY, OccurrenceStatus.EXPIRED, now)
        assertEquals(
          OccurrenceStatus.COMPLETED,
          tx.item("plants")?.state?.occurrences?.get(TODAY)?.status,
        )
      }
    }
  }

  @Test
  fun `an event with a known key is dropped even after a restart`() {
    withStore { store ->
      assertTrue(store.transaction { it.addEvent(event(), dedupeKey = "key") })
    }
    withStore { store ->
      assertFalse(store.transaction { it.addEvent(event(), dedupeKey = "key") })
    }
  }

  @Test
  fun `an item written by a newer version keeps working`() {
    withStore { store -> store.transaction { it.putItem(reminder(), from, now) } }
    val path = context.createDeviceProtectedStorageContext().getDatabasePath("test.db")
    SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
      db.execSQL("ALTER TABLE specs ADD COLUMN brand_new TEXT")
      db.execSQL("UPDATE specs SET json = replace(json, '{\"id\"', '{\"brandNew\":1,\"id\"')")
      db.version = AlarmDatabase.VERSION + 1
    }
    withStore { store ->
      assertEquals(reminder(), store.transaction { it.item("plants") }?.spec)
    }
  }

  @Test
  fun `a damaged database is replaced, kept as a copy and reported once`() {
    val path = context.createDeviceProtectedStorageContext().getDatabasePath(AlarmDatabase.NAME)
    checkNotNull(path.parentFile).mkdirs()
    path.writeBytes(ByteArray(8192) { 7 })
    withStore(AlarmDatabase.NAME) { store ->
      store.transaction { it.putItem(reminder(), from, now) }
      assertEquals(listOf("plants"), store.transaction { it.ids() })
    }
    assertTrue(File(path.path + ".corrupt").exists())
    assertTrue(AlarmDatabase.takeCorruptionNotice(context))
    assertFalse(AlarmDatabase.takeCorruptionNotice(context))
  }
}
