package com.beacon.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D-111: the first migration with a captured starting schema (5.json, exported since
 * Milestone 14), so the first one MigrationTestHelper can actually run. It builds a real
 * version 5 database from that JSON, fills it the way a phone's would be, runs
 * MIGRATION_5_6, and has Room check the result against the version 6 entities. Plain
 * SQLite rather than SQLCipher: the migration's SQL is the same either way, and the
 * encrypted open path is covered by BeaconDatabaseTest. D-119 adds MIGRATION_6_7 the same way.
 */
@RunWith(AndroidJUnit4::class)
@MediumTest
class MigrationTest {

    private val databaseName = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), BeaconDatabase::class.java)

    @Test
    fun migrate5To6KeepsConversationsAndStartsThemAsRead() {
        helper.createDatabase(databaseName, 5).apply {
            execSQL("INSERT INTO peer (id, displayName, firstSeenAt, lastSeenAt, encryptionPublicKey) VALUES ('peer-1', 'Ama', 1000, 2000, NULL)")
            execSQL("INSERT INTO conversation (id, peerId, createdAt, lastMessageAt) VALUES ('chat-1', 'peer-1', 1000, 5000)")
            execSQL(
                "INSERT INTO message (id, conversationId, direction, content, status, createdAt, retryCount) " +
                    "VALUES ('m-1', 'chat-1', 'INCOMING', 'hello', 'DELIVERED', 5000, 0)"
            )
            close()
        }

        // Validates the migrated tables against the version 6 schema Room generated from
        // the entities, including lastReadAt's NOT NULL and its default.
        val migrated = helper.runMigrationsAndValidate(databaseName, 6, true, MIGRATION_5_6)

        migrated.query("SELECT lastMessageAt, lastReadAt FROM conversation WHERE id = 'chat-1'").use { cursor ->
            cursor.moveToFirst()
            assertEquals(5000L, cursor.getLong(0))
            // Read up to the newest message, so nothing received before the upgrade shows as new.
            assertEquals(5000L, cursor.getLong(1))
        }
        migrated.query("SELECT COUNT(*) FROM message").use { cursor ->
            cursor.moveToFirst()
            assertEquals(1, cursor.getInt(0))
        }
        migrated.close()
    }

    // D-119: everyone with a conversation becomes a contact, so no chat moves to Requests
    // on the upgrade; someone only seen nearby starts as not accepted.
    @Test
    fun migrate6To7MakesEveryoneWithAChatAContact() {
        val name = "migration-test-7.db"
        helper.createDatabase(name, 6).apply {
            execSQL("INSERT INTO peer (id, displayName, firstSeenAt, lastSeenAt, encryptionPublicKey) VALUES ('peer-1', 'Ama', 1000, 2000, NULL)")
            execSQL("INSERT INTO peer (id, displayName, firstSeenAt, lastSeenAt, encryptionPublicKey) VALUES ('peer-2', 'Kojo', 1000, 2000, NULL)")
            execSQL("INSERT INTO conversation (id, peerId, createdAt, lastMessageAt, lastReadAt) VALUES ('chat-1', 'peer-1', 1000, 5000, 5000)")
            close()
        }

        // Validates against the version 7 schema, including contactStatus's NOT NULL and default.
        val migrated = helper.runMigrationsAndValidate(name, 7, true, MIGRATION_6_7)

        migrated.query("SELECT id, contactStatus FROM peer ORDER BY id").use { cursor ->
            cursor.moveToFirst()
            assertEquals("peer-1", cursor.getString(0))
            assertEquals("ACCEPTED", cursor.getString(1))
            cursor.moveToNext()
            assertEquals("peer-2", cursor.getString(0))
            assertEquals("NOT_ACCEPTED", cursor.getString(1))
        }
        migrated.close()
    }
}
