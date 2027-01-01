package com.beacon.data

import androidx.room.TypeConverter

class Converters {

    @TypeConverter
    fun fromMessageDirection(value: MessageDirection): String = value.name

    @TypeConverter
    fun toMessageDirection(value: String): MessageDirection = MessageDirection.valueOf(value)

    @TypeConverter
    fun fromMessageStatus(value: MessageStatus): String = value.name

    @TypeConverter
    fun toMessageStatus(value: String): MessageStatus = MessageStatus.valueOf(value)

    // Nullable, unlike the two above: Message.attachmentState is null for every plain
    // text message, the overwhelming majority of rows (Milestone 7, D-037).
    @TypeConverter
    fun fromAttachmentState(value: AttachmentState?): String? = value?.name

    @TypeConverter
    fun toAttachmentState(value: String?): AttachmentState? = value?.let { AttachmentState.valueOf(it) }

    @TypeConverter
    fun fromRelayEnvelopeKind(value: RelayEnvelopeKind): String = value.name

    @TypeConverter
    fun toRelayEnvelopeKind(value: String): RelayEnvelopeKind = RelayEnvelopeKind.valueOf(value)

    // D-119: stored by name, like the others; MIGRATION_6_7's default is the same name.
    @TypeConverter
    fun fromContactStatus(value: ContactStatus): String = value.name

    @TypeConverter
    fun toContactStatus(value: String): ContactStatus = ContactStatus.valueOf(value)
}
