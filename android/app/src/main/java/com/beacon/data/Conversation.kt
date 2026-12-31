package com.beacon.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "conversation",
    foreignKeys = [
        ForeignKey(
            entity = Peer::class,
            parentColumns = ["id"],
            childColumns = ["peerId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("peerId", unique = true)]
)
data class Conversation(
    @PrimaryKey val id: String,
    val peerId: String,
    val createdAt: Long,
    val lastMessageAt: Long,
    // D-111: when this conversation was last on screen. An incoming message that arrived
    // after it is unread. Arrival time on both sides (receiveIncoming stores createdAt as
    // arrival), so a message relayed for days still counts as new. The default matches
    // MIGRATION_5_6, which Room checks the table against.
    @ColumnInfo(defaultValue = "0") val lastReadAt: Long = 0L
)
