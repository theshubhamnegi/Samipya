package com.samipya.host

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

class GuestServerTest {
    @Test fun browsersJoinSendAndPollOnlyTheirMessagesOverHttp() {
        val store = RoomStore()
        val room = store.create("Friends")
        val invite = store.hostRooms().single().invite
        val server = GuestServer("127.0.0.1", 0, store) { "Samipya".toByteArray() }
        server.start(2000, true)
        try {
            val origin = "http://127.0.0.1:${server.listeningPort}"
            val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build()
            fun request(path: String, cookie: String? = null, body: JSONObject? = null, requestOrigin: String = origin): HttpResponse<String> {
                val request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(3))
                if (cookie != null) request.header("Cookie", cookie)
                if (body != null) request.header("Origin", requestOrigin).header("X-Samipya", "1")
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
            }
            fun join(): String {
                val response = request("/api/join", body = JSONObject().put("inviteToken", invite))
                assertEquals(200, response.statusCode())
                return response.headers().firstValue("set-cookie").orElseThrow().substringBefore(';')
            }
            assertEquals("Samipya", request("/join").body())
            assertEquals(401, request("/api/state").statusCode())
            assertEquals(403, request("/api/join", body = JSONObject().put("inviteToken", invite), requestOrigin = "http://elsewhere").statusCode())
            val sender = join()
            val recipient = join()
            val observer = join()
            val before = JSONObject(request("/api/state", recipient).body())
            val peer = before.getJSONObject("state").getString("guestId")
            val body = JSONObject().put("recipientId", peer).put("clientMessageId", "retry-over-http").put("text", "Meet at the stairs")
            val accepted = request("/api/rooms/$room/messages", sender, body)
            assertEquals(200, accepted.statusCode())
            assertEquals(accepted.body(), request("/api/rooms/$room/messages", sender, body).body())
            val after = JSONObject(request("/api/updates?after=${before.getString("cursor")}", recipient).body())
            assertTrue(after.getJSONObject("state").toString().contains("Meet at the stairs"))
            assertFalse(JSONObject(request("/api/updates?after=${after.getString("cursor")}", recipient).body()).has("state"))
            assertFalse(request("/api/state", observer).body().contains("Meet at the stairs"))
        } finally {
            server.stop()
        }
    }
}
