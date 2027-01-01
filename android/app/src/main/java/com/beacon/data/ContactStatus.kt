package com.beacon.data

// D-119: whether the person behind a Peer row is one of this phone's contacts. Stored on
// the row as its name (Converters). A new row starts NOT_ACCEPTED: being seen nearby,
// or reaching this phone through the mesh, never makes someone a contact. They become
// ACCEPTED when added from their card, when this phone sends them anything, or when
// their request is accepted; blocked only by the person choosing Block.
//
// D-122: two blocked states, so Unblock puts someone back where they were: BLOCKED was
// not a contact (blocked from a request) and goes back to NOT_ACCEPTED; BLOCKED_CONTACT
// was one (blocked from their chat) and goes back to ACCEPTED. A new name rather than a
// new column, so no migration; BLOCKED keeps its meaning for rows already stored.
enum class ContactStatus { NOT_ACCEPTED, ACCEPTED, BLOCKED, BLOCKED_CONTACT }

// D-122: either blocked state. Everything that treats blocked people differently asks this.
val ContactStatus?.isBlocked: Boolean
    get() = this == ContactStatus.BLOCKED || this == ContactStatus.BLOCKED_CONTACT

// D-120: what this phone does with what arrives from someone, by their status. One rule
// for the Bluetooth link (ChatGattServer, ChatConnection) and the mesh (RelayGossipSession).
object IncomingPolicy {

    // Texts and voice notes. Kept for anyone not blocked; a NOT_ACCEPTED sender's land in
    // Requests (isMessageRequest). Both are acked either way (two ticks on the sender), a
    // blocked sender's included, so their phone looks no different and stops resending.
    fun keepsMessages(status: ContactStatus?): Boolean = !status.isBlocked

    // Photos, videos and files over Wi-Fi Direct: only from a contact. Anyone else's offer
    // is declined, as if this phone were busy (D-103); after an Accept, the sender's open
    // chat offers it again (D-102).
    fun acceptsAttachments(status: ContactStatus?): Boolean = status == ContactStatus.ACCEPTED

    // "typing…" and "recording audio…" (D-118): only shown for a contact.
    fun showsActivity(status: ContactStatus?): Boolean = status == ContactStatus.ACCEPTED

    // A conversation goes in Requests, not Chats, when its person isn't a contact and has
    // written. An empty one (you opened someone nearby and haven't written yet) stays in
    // Chats, as before; writing to them makes them a contact anyway.
    fun isMessageRequest(status: ContactStatus?, hasMessages: Boolean): Boolean =
        status != ContactStatus.ACCEPTED && !status.isBlocked && hasMessages

    fun showsInChats(status: ContactStatus?, hasMessages: Boolean): Boolean =
        !status.isBlocked && !isMessageRequest(status, hasMessages)
}
