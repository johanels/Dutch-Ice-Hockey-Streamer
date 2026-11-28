package com.example.dutch_ice_hockey_streamer

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.replay.ReplayLocation
import com.example.dutch_ice_hockey_streamer.replay.ReplayMetadataRepository
import com.example.dutch_ice_hockey_streamer.replay.ReplayPreparationStatus
import com.example.dutch_ice_hockey_streamer.replay.ReplayRecord
import com.example.dutch_ice_hockey_streamer.replay.ReplaySaveStatus
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ReplayMetadataDeviceTest {
    @Test fun historyPersistsAndRefreshIsAtomic() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-replay-${UUID.randomUUID()}.db"
        fun record(id: String, time: Long, local: Boolean = true, status: ReplaySaveStatus = ReplaySaveStatus.READY) =
            ReplayRecord(
                captureId = id, capturedAtMs = time, durationUs = 10_000_000,
                location = if (local) ReplayLocation.THIS_DEVICE else ReplayLocation.SECOND_PHONE,
                locationId = if (local) "local" else "peer",
                localUri = if (local) "content://test/$id" else null,
                remoteClipId = if (local) null else "remote-$id",
                saveStatus = status, available = true
            )
        try {
            ReplayMetadataRepository(context, name).use { repository ->
                repository.put(record("one", 1))
                repository.put(record("two", 2))
                repository.put(record("two", 2, local = false))
                repository.put(record("three", 3, local = false))
                repository.put(record("four", 4))
                repository.put(record("pending", 5, status = ReplaySaveStatus.PENDING))
                repository.put(record("six", 6).copy(
                    preparationStatus = ReplayPreparationStatus.PREPARING, available = false
                ))
                assertEquals(listOf("four", "three", "two"), repository.recentAvailable().map { it.captureId })
                assertEquals(ReplayLocation.THIS_DEVICE, repository.recentAvailable().last().location)
                assertThrows(IllegalArgumentException::class.java) {
                    repository.put(record("two", 99, local = false))
                }
                assertThrows(IllegalArgumentException::class.java) {
                    repository.refreshRemoteAvailability("peer", setOf(""))
                }
                assertEquals(listOf("four", "three", "two"), repository.recentAvailable().map { it.captureId })
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE)
                    .use { db ->
                        db.execSQL("""CREATE TRIGGER reject_test_write BEFORE INSERT ON replay_copies
                            BEGIN SELECT RAISE(ABORT, 'injected write failure'); END""")
                    }
                assertThrows(SQLiteException::class.java) {
                    repository.put(record("four", 4).copy(available = false))
                }
                assertTrue(repository.find("four", ReplayLocation.THIS_DEVICE, "local")!!.available)
                SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE)
                    .use { db -> db.execSQL("DROP TRIGGER reject_test_write") }
                repository.refreshRemoteAvailability("peer", emptySet())
                assertEquals(listOf("four", "two", "one"), repository.recentAvailable().map { it.captureId })
            }
            ReplayMetadataRepository(context, name).use { reopened ->
                assertEquals(listOf("four", "two", "one"), reopened.recentAvailable().map { it.captureId })
                reopened.refreshRemoteAvailability("peer", setOf("remote-three"))
                assertEquals(listOf("four", "three", "two"), reopened.recentAvailable().map { it.captureId })
                reopened.recoverInterruptedWork()
                assertEquals(ReplaySaveStatus.FAILED,
                    reopened.find("pending", ReplayLocation.THIS_DEVICE, "local")?.saveStatus)
                assertEquals(ReplayPreparationStatus.FAILED,
                    reopened.find("six", ReplayLocation.THIS_DEVICE, "local")?.preparationStatus)
                assertFalse(reopened.find("three", ReplayLocation.SECOND_PHONE, "peer")!!.available)
                assertEquals(listOf("four", "two", "one"), reopened.recentAvailable().map { it.captureId })
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
