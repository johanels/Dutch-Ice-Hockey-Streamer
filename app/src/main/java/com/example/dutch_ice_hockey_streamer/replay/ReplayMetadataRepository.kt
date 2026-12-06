package com.example.dutch_ice_hockey_streamer.replay

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

/**
 * Persistent metadata only: removing or refreshing a record never deletes media.
 * Calls perform disk I/O and must run off the main thread.
 */
class ReplayMetadataRepository(
    context: Context,
    databaseName: String = "replay_metadata.db"
) : AutoCloseable {
    private val helper = object : SQLiteOpenHelper(context.applicationContext, databaseName, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE replay_copies (
                    capture_id TEXT NOT NULL, captured_at_ms INTEGER NOT NULL,
                    duration_us INTEGER NOT NULL, location TEXT NOT NULL, location_id TEXT NOT NULL,
                    local_uri TEXT, remote_clip_id TEXT, playback_offset_us INTEGER NOT NULL,
                    thumbnail_uri TEXT, save_status TEXT NOT NULL, preparation_status TEXT NOT NULL,
                    available INTEGER NOT NULL, PRIMARY KEY (capture_id, location, location_id)
                )"""
            )
            db.execSQL("CREATE INDEX replay_recent ON replay_copies (captured_at_ms DESC, capture_id DESC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            throw IllegalStateException("Unsupported replay metadata migration $oldVersion to $newVersion")
        }
    }

    fun put(record: ReplayRecord) {
        val db = helper.writableDatabase
        db.transaction {
            try {
                rawQuery(
                    "SELECT captured_at_ms, duration_us FROM replay_copies WHERE capture_id = ? LIMIT 1",
                    arrayOf(record.captureId)
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        require(cursor.getLong(0) == record.capturedAtMs && cursor.getLong(1) == record.durationUs) {
                            "Replay copies disagree on capture time or duration"
                        }
                    }
                }
                val values = ContentValues().apply {
                    put("capture_id", record.captureId)
                    put("captured_at_ms", record.capturedAtMs)
                    put("duration_us", record.durationUs)
                    put("location", record.location.name)
                    put("location_id", record.locationId)
                    put("local_uri", record.localUri)
                    put("remote_clip_id", record.remoteClipId)
                    put("playback_offset_us", record.playbackOffsetUs)
                    put("thumbnail_uri", record.thumbnailUri)
                    put("save_status", record.saveStatus.name)
                    put("preparation_status", record.preparationStatus.name)
                    put("available", if (record.available) 1 else 0)
                }
                check(
                    insertWithOnConflict(
                        "replay_copies",
                        null,
                        values,
                        SQLiteDatabase.CONFLICT_REPLACE
                    ) != -1L
                ) {
                    "Could not save replay metadata"
                }
            } finally {
            }
        }
    }

    /** A successful, complete peer listing replaces availability for that peer atomically. */
    fun refreshRemoteAvailability(peerId: String, clipIds: Set<String>) {
        require(peerId.isNotBlank() && peerId.length <= 256)
        require(clipIds.size <= 10_000 && clipIds.all { it.isNotBlank() && it.length <= 256 })
        val db = helper.writableDatabase
        db.transaction {
            try {
                execSQL(
                    "UPDATE replay_copies SET available = 0 WHERE location = ? AND location_id = ?",
                    arrayOf(ReplayLocation.SECOND_PHONE.name, peerId)
                )
                val statement = compileStatement(
                    "UPDATE replay_copies SET available = 1 WHERE location = ? AND location_id = ? AND remote_clip_id = ?"
                )
                statement.use { statement ->
                    clipIds.forEach { id ->
                        statement.bindString(1, ReplayLocation.SECOND_PHONE.name)
                        statement.bindString(2, peerId)
                        statement.bindString(3, id)
                        statement.executeUpdateDelete()
                    }
                }
            } finally {
            }
        }
    }

    /** Invoke once after process startup, before starting any new replay jobs. */
    fun recoverInterruptedWork() {
        val db = helper.writableDatabase
        db.transaction {
            try {
                execSQL(
                    "UPDATE replay_copies SET save_status = ?, available = 0 WHERE save_status = ?",
                    arrayOf(ReplaySaveStatus.FAILED.name, ReplaySaveStatus.PENDING.name)
                )
                execSQL(
                    "UPDATE replay_copies SET preparation_status = ? WHERE preparation_status = ?",
                    arrayOf(
                        ReplayPreparationStatus.FAILED.name,
                        ReplayPreparationStatus.PREPARING.name
                    )
                )
                execSQL(
                    "UPDATE replay_copies SET available = 0 WHERE location = ?",
                    arrayOf(ReplayLocation.SECOND_PHONE.name)
                )
            } finally {
            }
        }
    }

    fun find(captureId: String, location: ReplayLocation, locationId: String): ReplayRecord? {
        return helper.readableDatabase.rawQuery(
            """SELECT capture_id, captured_at_ms, duration_us, location, location_id, local_uri,
                remote_clip_id, playback_offset_us, thumbnail_uri, save_status, preparation_status, available
                FROM replay_copies WHERE capture_id = ? AND location = ? AND location_id = ?""",
            arrayOf(captureId, location.name, locationId)
        ).use { cursor -> if (cursor.moveToFirst()) readRecord(cursor) else null }
    }

    /** Returns up to three distinct completed, available captures without deleting older entries. */
    fun recentAvailable(): List<ReplayRecord> {
        val result = ArrayList<ReplayRecord>(3)
        val seen = HashSet<String>(3)
        helper.readableDatabase.rawQuery(
            """SELECT capture_id, captured_at_ms, duration_us, location, location_id, local_uri,
                remote_clip_id, playback_offset_us, thumbnail_uri, save_status, preparation_status, available
                FROM replay_copies WHERE save_status = ? AND available = 1
                ORDER BY captured_at_ms DESC, capture_id DESC,
                CASE location WHEN ? THEN 0 ELSE 1 END, location_id ASC""",
            arrayOf(ReplaySaveStatus.READY.name, ReplayLocation.THIS_DEVICE.name)
        ).use { cursor ->
            while (result.size < 3 && cursor.moveToNext()) {
                val id = cursor.getString(0)
                if (!seen.add(id)) continue
                result += readRecord(cursor)
            }
        }
        return result
    }

    fun localCopies(locationId: String): List<ReplayRecord> =
        helper.readableDatabase.rawQuery(
            """SELECT capture_id, captured_at_ms, duration_us, location, location_id, local_uri,
                remote_clip_id, playback_offset_us, thumbnail_uri, save_status, preparation_status, available
                FROM replay_copies WHERE location = ? AND location_id = ?
                ORDER BY captured_at_ms DESC, capture_id DESC""",
            arrayOf(ReplayLocation.THIS_DEVICE.name, locationId)
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(readRecord(cursor)) }
        }

    fun localUris(): List<String> =
        helper.readableDatabase.rawQuery(
            "SELECT local_uri FROM replay_copies WHERE location = ? AND local_uri IS NOT NULL",
            arrayOf(ReplayLocation.THIS_DEVICE.name)
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    fun removeLocalCopy(captureId: String, locationId: String) {
        helper.writableDatabase.delete(
            "replay_copies", "capture_id = ? AND location = ? AND location_id = ?",
            arrayOf(captureId, ReplayLocation.THIS_DEVICE.name, locationId)
        )
    }

    private fun readRecord(cursor: Cursor) = ReplayRecord(
        captureId = cursor.getString(0),
        capturedAtMs = cursor.getLong(1),
        durationUs = cursor.getLong(2),
        location = ReplayLocation.valueOf(cursor.getString(3)),
        locationId = cursor.getString(4),
        localUri = cursor.getString(5),
        remoteClipId = cursor.getString(6),
        playbackOffsetUs = cursor.getLong(7),
        thumbnailUri = cursor.getString(8),
        saveStatus = ReplaySaveStatus.valueOf(cursor.getString(9)),
        preparationStatus = ReplayPreparationStatus.valueOf(cursor.getString(10)),
        available = cursor.getInt(11) == 1
    )

    override fun close() = helper.close()
}
