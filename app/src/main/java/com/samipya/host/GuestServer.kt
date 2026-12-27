package com.samipya.host

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.security.MessageDigest

internal class GuestServer(
    private val address: String,
    port: Int,
    private val store: RoomStore,
    readAsset: (String) -> ByteArray,
) : NanoHTTPD(address, port) {
    private val authority get() = "$address:$listeningPort"
    private val origin get() = "http://$authority"
    private val routes = mapOf("/" to "index.html", "/join" to "index.html", "/app.js" to "app.js", "/app.css" to "app.css")
    private val cache = routes.values.distinct().associateWith(readAsset)
    private val joinAttempts = LinkedHashMap<String, Pair<Long, Int>>(16, 0.75f, true)

    override fun serve(session: IHTTPSession): Response {
        val result = try {
            if (session.headers["host"] != authority) problem(403, "invalid_host", "Scan the current room QR.")
            when (session.method) {
                Method.GET -> get(session)
                Method.POST -> post(session)
                else -> problem(405, "method", "This request is unsupported.")
            }
        } catch (error: RoomProblem) {
            json(status(error.status), obj("code" to error.code, "message" to error.message))
        } catch (_: JSONException) {
            json(Response.Status.BAD_REQUEST, obj("code" to "invalid_json", "message" to "This request was invalid."))
        } catch (_: IOException) {
            json(Response.Status.BAD_REQUEST, obj("code" to "invalid_body", "message" to "The request was interrupted."))
        }
        result.addHeader("Cache-Control", "no-store")
        result.addHeader("Referrer-Policy", "no-referrer")
        result.addHeader("X-Content-Type-Options", "nosniff")
        result.addHeader("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
        return result
    }

    private fun get(session: IHTTPSession): Response {
        routes[session.uri]?.let { file ->
            val bytes = cache.getValue(file)
            val mime = when (file) {
                "app.js" -> "text/javascript; charset=utf-8"
                "app.css" -> "text/css; charset=utf-8"
                else -> "text/html; charset=utf-8"
            }
            return newFixedLengthResponse(Response.Status.OK, mime, ByteArrayInputStream(bytes), bytes.size.toLong())
        }
        if (session.uri == "/health") return ok(obj("ready" to true))
        if (session.uri != "/api/state" && session.uri != "/api/updates") problem(404, "not_found", "This page was not found.")
        val snapshot = snapshotJson(store.snapshot(cookie(session)))
        val cursor = MessageDigest.getInstance("SHA-256").digest(snapshot.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        val previous = session.parameters["after"]?.firstOrNull()
        return ok(if (session.uri == "/api/updates" && previous == cursor) obj("cursor" to cursor)
        else obj("cursor" to cursor, "state" to snapshot))
    }

    private fun post(session: IHTTPSession): Response {
        val requestOrigin = session.headers["origin"]
        if ((requestOrigin != null && requestOrigin != origin) || session.headers["x-samipya"] != "1") {
            problem(403, "invalid_origin", "Open the room in your browser and try again.")
        }
        if (session.headers["content-type"]?.substringBefore(';')?.trim() != "application/json" || session.headers.containsKey("transfer-encoding")) {
            problem(400, "content_type", "A JSON request is required.")
        }
        val size = session.headers["content-length"]?.toIntOrNull()?.takeIf { it in 1..8_192 }
            ?: problem(400, "body_size", "The request body was missing or too large.")
        val bytes = ByteArray(size)
        DataInputStream(session.inputStream).readFully(bytes)
        val request = JSONObject(String(bytes, Charsets.UTF_8))
        val cookie = cookie(session)
        if (session.uri == "/api/join") {
            limitJoin(session.remoteIpAddress)
            val joined = store.join(request.getString("inviteToken"), cookie)
            return ok(obj("roomId" to joined.roomId)).also {
                it.addHeader("Set-Cookie", "$COOKIE=${joined.cookie}; HttpOnly; SameSite=Strict; Path=/")
            }
        }
        val route = ROOM_ROUTE.matchEntire(session.uri) ?: problem(404, "not_found", "This page was not found.")
        val (roomId, operation) = route.destructured
        val peer = request.getString(if (operation == "messages") "recipientId" else "guestId")
        return when (operation) {
            "messages" -> ok(messageJson(store.send(cookie, roomId, peer, request.getString("clientMessageId"), request.getString("text"))))
            else -> {
                store.block(cookie, roomId, peer, request.optBoolean("blocked", true))
                ok(obj("ok" to true))
            }
        }
    }

    @Synchronized private fun limitJoin(address: String) {
        val now = System.currentTimeMillis()
        val previous = joinAttempts[address]?.takeIf { now - it.first < 30_000 }
        if (previous != null && previous.second >= 15) problem(429, "slow_down", "Wait a moment before scanning again.")
        joinAttempts[address] = (previous?.first ?: now) to ((previous?.second ?: 0) + 1)
        if (joinAttempts.size > 128) joinAttempts.remove(joinAttempts.keys.first())
    }

    private fun cookie(session: IHTTPSession): String? = session.headers["cookie"]?.split(';')
        ?.firstOrNull { it.substringBefore('=').trim() == COOKIE }?.substringAfter('=')?.trim()

    private fun ok(body: JSONObject) = json(Response.Status.OK, body)
    private fun json(status: Response.IStatus, body: JSONObject) = newFixedLengthResponse(status, "application/json; charset=utf-8", body.toString())
    private fun status(code: Int): Response.IStatus = Response.Status.values().firstOrNull { it.requestStatus == code }
        ?: object : Response.IStatus {
            override fun getRequestStatus(): Int = code
            override fun getDescription(): String = if (code == 429) "429 Too Many Requests" else "$code Request Failed"
        }

    private fun snapshotJson(snapshot: RoomStore.Snapshot) = obj(
        "guestId" to snapshot.guestId, "closed" to JSONArray(snapshot.closed), "removed" to JSONArray(snapshot.removed),
        "rooms" to JSONArray(snapshot.rooms.map { room ->
            obj("id" to room.id, "title" to room.title,
                "card" to room.card?.let { obj("place" to it.place, "time" to it.time, "note" to it.note) },
                "people" to JSONArray(room.people.map { obj("id" to it.id, "name" to it.name, "badge" to it.badge, "online" to it.online, "isHost" to it.isHost) }),
                "threads" to JSONArray(room.threads.map { obj("peerId" to it.peerId, "messages" to JSONArray(it.messages.map(::messageJson))) }),
                "blocked" to JSONArray(room.blocked))
        }),
    )

    private fun messageJson(message: RoomStore.Message) = obj("id" to message.id, "clientId" to message.clientId,
        "senderId" to message.senderId, "text" to message.text, "order" to message.order, "at" to message.at)

    private fun obj(vararg fields: Pair<String, Any?>) = JSONObject().apply {
        fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
    }

    companion object {
        private const val COOKIE = "samipya_guest"
        private val ROOM_ROUTE = Regex("/api/rooms/([a-f0-9-]+)/(messages|block)")
    }
}
