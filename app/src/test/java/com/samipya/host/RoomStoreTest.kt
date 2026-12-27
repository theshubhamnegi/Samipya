package com.samipya.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class RoomStoreTest {
    private val store = RoomStore()
    private val friends = store.create("Friends")
    private val crew = store.create("Crew")

    private fun invite(room: String) = store.hostRooms().single { it.id == room }.invite
    private fun join(room: String, cookie: String? = null) = store.join(invite(room), cookie).cookie
    private fun guest(cookie: String) = store.snapshot(cookie).guestId

    @Test fun hostChatsInBothDirectionsWithoutGivingGuestsHostPermissions() {
        val maya = join(friends)
        val ravi = join(friends)
        val mayaId = guest(maya)
        assertTrue(store.snapshot(maya).rooms.single().people.single { it.id == RoomStore.HOST_ID }.isHost)
        store.send(maya, friends, RoomStore.HOST_ID, "guest-hello", "Are you at the gate?")
        val reply = store.sendFromHost(friends, mayaId, "host-reply", "Yes, at the east gate")
        assertEquals(RoomStore.HOST_ID, reply.senderId)
        assertEquals(reply, store.snapshot(maya).rooms.single().threads.single().messages.last())
        assertEquals(listOf(mayaId, RoomStore.HOST_ID), store.hostThread(friends, mayaId).messages.map { it.senderId })
        assertTrue(store.snapshot(ravi).rooms.single().threads.isEmpty())
        assertThrows(RoomProblem::class.java) { store.sendFromHost(crew, mayaId, "wrong-room", "Hello") }
    }

    @Test fun directMessagesAreVisibleOnlyToParticipantsAndStayInTheirRoom() {
        val maya = join(friends)
        val ravi = join(friends)
        val leah = join(friends)
        val raviId = guest(ravi)
        assertEquals(maya, join(crew, maya))
        join(crew, ravi)

        store.send(maya, friends, raviId, "message-1", "East entrance")
        store.send(ravi, friends, guest(maya), "message-2", "On my way")
        store.send(maya, crew, raviId, "message-3", "Stage check")

        val rooms = store.snapshot(maya).rooms.associateBy { it.id }
        assertEquals(listOf("East entrance", "On my way"), rooms.getValue(friends).threads.single().messages.map { it.text })
        assertEquals("Stage check", rooms.getValue(crew).threads.single().messages.single().text)
        assertEquals("East entrance", store.snapshot(ravi).rooms.first().threads.single().messages.first().text)
        assertTrue(store.snapshot(leah).rooms.single().threads.isEmpty())
        assertEquals(404, assertThrows(RoomProblem::class.java) { store.send(leah, crew, raviId, "message-4", "Hi") }.status)
    }

    @Test fun retryAndConcurrentFirstSendsShareOneThread() {
        val first = join(friends)
        val second = join(friends)
        val firstId = guest(first)
        val secondId = guest(second)
        val workers = Executors.newFixedThreadPool(3)
        try {
            val results = workers.invokeAll(listOf(
                Callable { store.send(first, friends, secondId, "first-message", "Hello") },
                Callable { store.send(first, friends, secondId, "first-message", "Hello") },
                Callable { store.send(second, friends, firstId, "second-message", "Hi") },
            )).map { it.get() }
            assertEquals(results[0], results[1])
            val messages = store.snapshot(first).rooms.single().threads.single().messages
            assertEquals(2, messages.size)
            assertTrue(messages[0].order < messages[1].order)
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun rotationRemovalAndClosureHaveIndependentEffects() {
        val cookie = join(friends)
        val person = guest(cookie)
        join(crew, cookie)
        val priorInvite = invite(crew)
        store.rotate(crew)
        assertThrows(RoomProblem::class.java) { store.join(priorInvite, null) }
        store.remove(friends, person)
        assertThrows(RoomProblem::class.java) { join(friends, cookie) }
        val snapshot = store.snapshot(cookie)
        assertEquals(listOf(friends), snapshot.removed)
        assertEquals(crew, snapshot.rooms.single().id)
        store.close(friends)
        assertEquals(crew, store.snapshot(cookie).rooms.single().id)
        store.close(crew)
        assertEquals(listOf(crew), store.snapshot(cookie).closed)
    }

    @Test fun blockingRejectsNewMessagesAndAllowsIdempotentAcknowledgment() {
        val first = join(friends)
        val second = join(friends)
        val firstId = guest(first)
        val secondId = guest(second)
        val accepted = store.send(first, friends, secondId, "before-block", "Before")
        store.block(second, friends, firstId, true)
        assertEquals(accepted, store.send(first, friends, secondId, "before-block", "Before"))
        assertEquals(403, assertThrows(RoomProblem::class.java) { store.send(first, friends, secondId, "after-block", "After") }.status)
    }

    @Test fun presenceExpiresAndReturnsWithActivity() {
        var timestamp = 10_000L
        val local = RoomStore { timestamp }
        val room = local.create("People")
        val cookie = local.join(local.hostRooms().single().invite, null).cookie
        assertTrue(local.hostRooms().single().people.single().online)
        timestamp += 20_000L
        assertFalse(local.hostRooms().single().people.single().online)
        assertTrue(local.snapshot(cookie).rooms.single().people.single { !it.isHost }.online)
        local.pin(room, RoomStore.Card("Lobby", "7:15", "By the stairs"))
        assertEquals("Lobby", local.snapshot(cookie).rooms.single().card?.place)
    }
}
