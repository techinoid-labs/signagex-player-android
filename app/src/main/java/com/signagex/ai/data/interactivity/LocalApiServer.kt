package com.signagex.ai.data.interactivity

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.signagex.ai.data.webapp.SignageJsBridge
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * The player's Local API (Trigger and Interactivity → "Local API"), on the same address and
 * paths as OnSign's so integrations port over:
 *
 * - `POST|GET /trigger/{value}`      fire every interactivity whose Local API value it contains
 * - `POST|GET /campaign/current/stop` end the current item and move the loop on
 * - `GET /playback/status`           what is playing, as JSON
 * - `GET /attribute[/{name}]`          player attributes (what web apps read with getPlayerAttribute)
 * - `PUT|POST /attribute/{name}/{value}` (or `?value=`, or a JSON/text body) sets one;
 *   `DELETE /attribute/{name}` removes it. Every open web app is told.
 *
 * It listens on loopback only (127.0.0.1:5544): apps, kiosk software and bridges running on the
 * device itself can drive the screen, but nothing on the LAN can. Requests are handed to the
 * player through local broadcasts, so this class never touches playback state directly.
 */
object LocalApiServer {
    private const val TAG = "LocalApiServer"
    const val PORT = 5544
    const val ACTION_TRIGGER = "com.signagex.ai.LOCAL_API_TRIGGER"
    const val EXTRA_VALUE = "value"
    private const val MAX_REQUEST_LINE = 2048

    /** What `/playback/status` reports; set by the player view model. */
    @Volatile var status: () -> JSONObject = { JSONObject() }

    /** Player attributes (the web app SDK's store); set by the MQTT service. */
    interface Attributes {
        fun all(): Map<String, Any>
        fun set(changes: Map<String, Any?>)
    }

    @Volatile var attributes: Attributes? = null
    private const val MAX_BODY = 4096

    @Volatile private var socket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(2)

    fun start(context: Context) {
        if (socket != null) return
        val appContext = context.applicationContext
        Thread({
            try {
                val server = ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"))
                socket = server
                Log.i(TAG, "Local API listening on 127.0.0.1:$PORT")
                while (!server.isClosed) {
                    val client = server.accept()
                    pool.execute { handle(appContext, client) }
                }
            } catch (e: SocketException) {
                Log.i(TAG, "Local API stopped: ${e.message}")
            } catch (e: Exception) {
                Log.w(TAG, "Local API unavailable: ${e.message}")
            } finally {
                socket = null
            }
        }, "local-api").apply { isDaemon = true }.start()
    }

    fun stop() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    private fun handle(context: Context, client: Socket) {
        client.use { sock ->
            try {
                sock.soTimeout = 5_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val requestLine = reader.readLine()?.take(MAX_REQUEST_LINE) ?: return
                var contentLength = 0
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) break
                    if (header.startsWith("content-length:", ignoreCase = true)) {
                        contentLength = header.substringAfter(':').trim().toIntOrNull() ?: 0
                    }
                }
                // Only attribute writes use a body, and only a small one.
                val requestBody = if (contentLength in 1..MAX_BODY) {
                    val buf = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = reader.read(buf, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    String(buf, 0, read)
                } else ""
                val parts = requestLine.split(" ")
                val method = parts.getOrNull(0)?.uppercase() ?: ""
                val target = parts.getOrNull(1) ?: ""
                val (code, body) = route(
                    context, method, target.substringBefore('?'), target.substringAfter('?', ""), requestBody,
                )
                respond(sock, code, body)
            } catch (e: Exception) {
                Log.w(TAG, "bad request: ${e.message}")
            }
        }
    }

    internal fun route(
        context: Context?,
        method: String,
        path: String,
        query: String = "",
        requestBody: String = "",
    ): Pair<Int, JSONObject> {
        if (path == "/attribute" || path.startsWith("/attribute/")) {
            return attribute(method, path, query, requestBody)
        }
        if (method != "GET" && method != "POST") return 405 to error("method not allowed")
        return when {
            path.startsWith("/trigger/") -> {
                val value = URLDecoder.decode(path.removePrefix("/trigger/"), "UTF-8").trim()
                if (value.isEmpty()) return 400 to error("missing trigger value")
                context?.let {
                    LocalBroadcastManager.getInstance(it)
                        .sendBroadcast(Intent(ACTION_TRIGGER).putExtra(EXTRA_VALUE, value))
                }
                Log.i(TAG, "trigger '$value'")
                202 to JSONObject().put("accepted", true).put("value", value)
            }
            path == "/campaign/current/stop" -> {
                context?.let {
                    LocalBroadcastManager.getInstance(it).sendBroadcast(Intent(SignageJsBridge.ACTION_STOP_CAMPAIGN))
                }
                202 to JSONObject().put("accepted", true)
            }
            path == "/playback/status" -> 200 to status()
            else -> 404 to error("unknown endpoint")
        }
    }

    private fun attribute(method: String, path: String, query: String, requestBody: String): Pair<Int, JSONObject> {
        val store = attributes ?: return 503 to error("attributes unavailable")
        val segments = path.removePrefix("/attribute").trim('/').split('/').filter { it.isNotEmpty() }
            .map { URLDecoder.decode(it, "UTF-8") }
        val name = segments.getOrNull(0)
        return when (method) {
            "GET" -> when (name) {
                null -> 200 to JSONObject(store.all())
                else -> store.all()[name]?.let { 200 to JSONObject().put("name", name).put("value", it) }
                    ?: (404 to error("no attribute '$name'"))
            }
            "PUT", "POST" -> {
                if (name.isNullOrBlank()) return 400 to error("missing attribute name")
                val value: Any = segments.getOrNull(1)
                    ?: queryValue(query)
                    ?: bodyValue(requestBody)
                    ?: return 400 to error("missing value")
                store.set(mapOf(name to value))
                200 to JSONObject().put("name", name).put("value", value)
            }
            "DELETE" -> {
                if (name.isNullOrBlank()) return 400 to error("missing attribute name")
                store.set(mapOf(name to null))
                200 to JSONObject().put("name", name).put("deleted", true)
            }
            else -> 405 to error("method not allowed")
        }
    }

    private fun queryValue(query: String): String? = query.split('&')
        .firstOrNull { it.startsWith("value=") }
        ?.let { URLDecoder.decode(it.removePrefix("value="), "UTF-8") }

    /** `{"value": x}` keeps x's JSON type; any other body is taken as text. */
    private fun bodyValue(body: String): Any? {
        val text = body.trim()
        if (text.isEmpty()) return null
        val json = try {
            JSONObject(text).takeIf { it.has("value") }?.get("value")
        } catch (_: Exception) {
            null
        }
        return json ?: text
    }

    private fun error(message: String) = JSONObject().put("error", message)

    private fun respond(sock: Socket, code: Int, body: JSONObject) {
        val reason = when (code) {
            200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 404 -> "Not Found"
            503 -> "Service Unavailable"; else -> "Method Not Allowed"
        }
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code $reason\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        sock.getOutputStream().apply {
            write(head.toByteArray(Charsets.US_ASCII))
            write(bytes)
            flush()
        }
    }
}
