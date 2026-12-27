package com.samipya.host

import java.util.UUID

internal class RoomProblem(val status: Int, val code: String, message: String) : RuntimeException(message)

internal class RoomStore(private val now: () -> Long = System::currentTimeMillis) {
    data class Card(val place: String, val time: String, val note: String)
    data class Person(val id: String, val name: String, val badge: String, val online: Boolean, val isHost: Boolean = false)
    data class Message(val id: String, val clientId: String, val senderId: String, val text: String, val order: Long, val at: Long)
    data class ThreadView(val peerId: String, val messages: List<Message>)
    data class GuestRoom(val id: String, val title: String, val card: Card?, val people: List<Person>, val threads: List<ThreadView>, val blocked: List<String>)
    data class Snapshot(val guestId: String, val rooms: List<GuestRoom>, val closed: List<String>, val removed: List<String>)
    data class Join(val cookie: String, val roomId: String)
    data class HostRoom(val id: String, val title: String, val invite: String, val inviteUntil: Long, val card: Card?, val people: List<Person>)
    data class HostThread(val roomTitle: String, val person: Person, val messages: List<Message>)

    private data class Guest(val id: String, val number: Int, var seenAt: Long)
    private data class Room(
        val id: String, val title: String, var invite: String, var inviteUntil: Long,
        var card: Card? = null, var closed: Boolean = false,
        val members: MutableSet<String> = linkedSetOf(),
        val removed: MutableSet<String> = linkedSetOf(),
        val threads: MutableMap<Pair<String, String>, MutableList<Message>> = linkedMapOf(),
        val blocks: MutableSet<Pair<String, String>> = linkedSetOf(),
    )

    private val rooms = linkedMapOf<String, Room>()
    private val guests = linkedMapOf<String, Guest>()
    private val cookies = mutableMapOf<String, String>()
    private var sequence = 0L

    @Synchronized fun create(title: String): String {
        val name = title.trim()
        if (name.isEmpty() || name.length > 48) problem(400, "room_title", "Enter a room name of up to 48 characters.")
        if (rooms.values.count { !it.closed } >= 8 || rooms.size >= 64) problem(409, "host_capacity", "This hosting session has reached its room limit.")
        val room = Room(id(), name, id(), now() + INVITE_LIFETIME)
        rooms[room.id] = room
        return room.id
    }

    @Synchronized fun hostRooms(): List<HostRoom> = rooms.values.filterNot { it.closed }.map { room ->
        HostRoom(room.id, room.title, room.invite, room.inviteUntil, room.card, people(room))
    }

    @Synchronized fun hostThread(roomId: String, peerId: String): HostThread {
        val room = openRoom(roomId)
        val peer = people(room).firstOrNull { it.id == peerId }
            ?: problem(404, "person_unavailable", "This guest is no longer in the room.")
        return HostThread(room.title, peer, room.threads[pair(HOST_ID, peerId)].orEmpty().toList())
    }

    @Synchronized fun sendFromHost(roomId: String, peerId: String, clientId: String, text: String): Message =
        sendAs(openRoom(roomId), HOST_ID, peerId, clientId, text)

    @Synchronized fun rotate(roomId: String) {
        val room = openRoom(roomId)
        room.invite = id()
        room.inviteUntil = now() + INVITE_LIFETIME
    }

    @Synchronized fun pin(roomId: String, card: Card?) {
        if (card != null && (card.place.isBlank() || card.place.length > 80 || card.time.length > 40 || card.note.length > 240)) {
            problem(400, "card_size", "Enter a place up to 80 characters, a time up to 40, and a note up to 240.")
        }
        openRoom(roomId).card = card
    }

    @Synchronized fun remove(roomId: String, guestId: String) {
        val room = openRoom(roomId)
        if (!room.members.remove(guestId)) return
        room.removed.add(guestId)
        room.threads.keys.removeAll { guestId == it.first || guestId == it.second }
        room.blocks.removeAll { guestId == it.first || guestId == it.second }
    }

    @Synchronized fun close(roomId: String) {
        val room = openRoom(roomId)
        room.closed = true
        room.invite = ""
        room.card = null
        room.threads.clear()
        room.blocks.clear()
    }

    @Synchronized fun join(invite: String, cookie: String?): Join {
        val room = rooms.values.firstOrNull { !it.closed && it.invite == invite && it.inviteUntil > now() }
            ?: problem(404, "invite_expired", "This invite has expired. Scan the current room QR.")
        val existingId = cookie?.let(cookies::get)
        if (existingId != null && existingId in room.removed) problem(403, "removed", "The host removed you from this room.")
        if ((existingId == null || existingId !in room.members) && room.members.size >= 20) problem(409, "room_full", "This room is full.")
        if (existingId == null && guests.size >= 64) problem(409, "host_capacity", "This hosting session has reached its guest limit.")
        val guest = existingId?.let(guests::get) ?: Guest(id(), guests.size + 1, now()).also { guests[it.id] = it }
        val session = cookie?.takeIf { existingId != null } ?: id().also { cookies[it] = guest.id }
        guest.seenAt = now()
        room.members.add(guest.id)
        return Join(session, room.id)
    }

    @Synchronized fun snapshot(cookie: String?): Snapshot {
        val guest = guest(cookie)
        val visible = rooms.values.filter { !it.closed && guest.id in it.members }.map { room ->
            val threads = room.threads.mapNotNull { (pair, messages) ->
                when (guest.id) {
                    pair.first -> ThreadView(pair.second, messages.toList())
                    pair.second -> ThreadView(pair.first, messages.toList())
                    else -> null
                }
            }
            GuestRoom(room.id, room.title, room.card, listOf(HOST) + people(room), threads, room.blocks.filter { it.first == guest.id }.map { it.second })
        }
        return Snapshot(guest.id, visible, rooms.values.filter { it.closed && guest.id in it.members }.map { it.id },
            rooms.values.filter { guest.id in it.removed }.map { it.id })
    }

    @Synchronized fun send(cookie: String?, roomId: String, peerId: String, clientId: String, text: String): Message {
        val guest = guest(cookie)
        return sendAs(memberRoom(roomId, guest.id), guest.id, peerId, clientId, text)
    }

    private fun sendAs(room: Room, senderId: String, peerId: String, clientId: String, text: String): Message {
        if (peerId == senderId || (peerId != HOST_ID && peerId !in room.members)) problem(404, "person_unavailable", "This person is no longer available.")
        val body = text.trim()
        if (body.isEmpty() || body.length > 1_000 || !clientId.matches(CLIENT_ID)) problem(400, "invalid_message", "Enter a message of up to 1,000 characters.")
        val pair = pair(senderId, peerId)
        val thread = room.threads[pair]
        thread?.firstOrNull { it.senderId == senderId && it.clientId == clientId }?.let { return it }
        if ((senderId to peerId) in room.blocks || (peerId to senderId) in room.blocks) problem(403, "message_blocked", "This conversation cannot accept messages.")
        if ((thread?.size ?: 0) >= 200 || room.threads.values.sumOf { it.size } >= 2_000) problem(409, "message_capacity", "This room or conversation has reached its message limit.")
        if (room.threads.values.sumOf { messages -> messages.count { it.senderId == senderId && now() - it.at < 10_000 } } >= 20) {
            problem(429, "slow_down", "Wait a moment before sending again.")
        }
        return Message(id(), clientId, senderId, body, ++sequence, now()).also { room.threads.getOrPut(pair) { mutableListOf() }.add(it) }
    }

    @Synchronized fun block(cookie: String?, roomId: String, peerId: String, blocked: Boolean) {
        val guest = guest(cookie)
        val room = memberRoom(roomId, guest.id)
        if (peerId == guest.id || (peerId != HOST_ID && peerId !in room.members)) problem(404, "person_unavailable", "This person is no longer available.")
        val pair = guest.id to peerId
        if (blocked) room.blocks.add(pair) else room.blocks.remove(pair)
    }

    private fun people(room: Room) = room.members.mapNotNull { guests[it] }.map {
        Person(it.id, "Guest ${it.number}", it.id.take(4).uppercase(), now() - it.seenAt < 18_000)
    }

    private fun guest(cookie: String?): Guest = (cookie?.let(cookies::get)?.let(guests::get)
        ?: problem(401, "session_expired", "Scan a current room QR to reconnect.")).also { it.seenAt = now() }

    private fun openRoom(roomId: String): Room = rooms[roomId]?.takeUnless { it.closed }
        ?: problem(404, "room_unavailable", "This room is unavailable.")

    private fun memberRoom(roomId: String, guestId: String): Room {
        val room = rooms[roomId] ?: problem(404, "room_unavailable", "This room is unavailable.")
        if (guestId in room.removed) problem(403, "removed", "The host removed you from this room.")
        if (guestId !in room.members) problem(404, "room_unavailable", "This room is unavailable.")
        if (room.closed) problem(409, "room_closed", "This room has ended.")
        return room
    }

    private fun id() = UUID.randomUUID().toString()
    private fun pair(first: String, second: String) = if (first < second) first to second else second to first

    companion object {
        const val HOST_ID = "host"
        private val HOST = Person(HOST_ID, "Host", "", true, isHost = true)
        private const val INVITE_LIFETIME = 60 * 60 * 1_000L
        private val CLIENT_ID = Regex("[a-zA-Z0-9_-]{8,80}")
    }
}

internal fun problem(status: Int, code: String, message: String): Nothing = throw RoomProblem(status, code, message)
