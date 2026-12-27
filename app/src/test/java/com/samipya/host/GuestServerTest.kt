package com.samipya.host

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URI

class GuestServerTest {
    private data class Reply(val status: Int, val body: String, val cookie: String?)

    @Test fun browsersJoinSendAndPollOnlyTheirMessagesOverHttp() {
        val store = RoomStore()
        val room = store.create("Friends")
        val invite = store.hostRooms().single().invite
        val server = GuestServer("127.0.0.1", 0, store) { "Samipya".toByteArray() }
        server.start(2000, true)
        try {
            val origin = "http://127.0.0.1:${server.listeningPort}"
            fun request(path: String, cookie: String? = null, body: JSONObject? = null): Reply {
                val connection = URI.create(origin + path).toURL().openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 3000
                    connection.readTimeout = 3000
                    if (cookie != null) connection.setRequestProperty("Cookie", cookie)
                    if (body != null) {
                        val bytes = body.toString().toByteArray(Charsets.UTF_8)
                        connection.requestMethod = "POST"
                        connection.doOutput = true
                        connection.setRequestProperty("X-Samipya", "1")
                        connection.setRequestProperty("Content-Type", "application/json")
                        connection.setFixedLengthStreamingMode(bytes.size)
                        connection.outputStream.use { it.write(bytes) }
                    }
                    val status = connection.responseCode
                    val stream = if (status >= 400) connection.errorStream else connection.inputStream
                    return Reply(status, stream.bufferedReader().use { it.readText() }, connection.getHeaderField("Set-Cookie"))
                } finally {
                    connection.disconnect()
                }
            }
            fun join(): String {
                val response = request("/api/join", body = JSONObject().put("inviteToken", invite))
                assertEquals(200, response.status)
                return requireNotNull(response.cookie).substringBefore(';')
            }
            assertEquals("Samipya", request("/join").body)
            assertEquals(401, request("/api/state").status)
            Socket("127.0.0.1", server.listeningPort).use { socket ->
                socket.soTimeout = 3000
                val request = "POST /api/join HTTP/1.1\r\nHost: 127.0.0.1:${server.listeningPort}\r\n" +
                    "Origin: http://elsewhere\r\nX-Samipya: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
                assertTrue(socket.getInputStream().bufferedReader().readLine().startsWith("HTTP/1.1 403"))
            }
            val sender = join()
            val recipient = join()
            val observer = join()
            val before = JSONObject(request("/api/state", recipient).body)
            val peer = before.getJSONObject("state").getString("guestId")
            val body = JSONObject().put("recipientId", peer).put("clientMessageId", "retry-over-http").put("text", "Meet at the stairs")
            val accepted = request("/api/rooms/$room/messages", sender, body)
            assertEquals(200, accepted.status)
            assertEquals(accepted.body, request("/api/rooms/$room/messages", sender, body).body)
            val after = JSONObject(request("/api/updates?after=${before.getString("cursor")}", recipient).body)
            assertTrue(after.getJSONObject("state").toString().contains("Meet at the stairs"))
            assertFalse(JSONObject(request("/api/updates?after=${after.getString("cursor")}", recipient).body).has("state"))
            assertFalse(request("/api/state", observer).body.contains("Meet at the stairs"))

            val senderId = JSONObject(request("/api/state", sender).body).getJSONObject("state").getString("guestId")
            val hostBody = JSONObject().put("recipientId", RoomStore.HOST_ID).put("clientMessageId", "host-over-http").put("text", "Can you see this, host?")
            assertEquals(200, request("/api/rooms/$room/messages", sender, hostBody).status)
            assertEquals("Can you see this, host?", store.hostThread(room, senderId).messages.single().text)
            store.sendFromHost(room, senderId, "native-host-reply", "Host reply from Android")
            assertTrue(request("/api/state", sender).body.contains("Host reply from Android"))
            assertFalse(request("/api/state", observer).body.contains("Host reply from Android"))
        } finally {
            server.stop()
        }
    }
}
