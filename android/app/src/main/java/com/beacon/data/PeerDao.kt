package com.beacon.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * D-076: saving a peer is update-then-insert, done by PeerRepository.save, never a
 * single "upsert" annotation:
 * - not @Insert(onConflict = REPLACE): SQLite carries REPLACE out as delete-then-insert,
 *   and the delete fires Conversation's ON DELETE CASCADE, wiping the peer's conversation
 *   and every message in it each time the peer is seen again;
 * - not Room's @Upsert either: it decides "row already exists" by catching
 *   android.database.sqlite.SQLiteConstraintException, but SQLCipher throws its own
 *   net.sqlcipher.database.SQLiteConstraintException, so the conflict escapes as a crash
 *   (caught by BeaconDatabaseTest on its first run, 2026-12-28).
 */
@Dao
interface PeerDao {

    /** Rows changed: 1 if the peer existed and was updated in place, 0 if it didn't exist. */
    @Update
    suspend fun update(peer: Peer): Int

    // IGNORE, not ABORT: if another save inserted the same peer between our update and
    // this insert, that row stands and this one is skipped instead of throwing.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(peer: Peer)

    @Query("SELECT * FROM peer ORDER BY lastSeenAt DESC")
    fun observeAll(): Flow<List<Peer>>

    @Query("SELECT * FROM peer WHERE id = :peerId")
    suspend fun get(peerId: String): Peer?
}
