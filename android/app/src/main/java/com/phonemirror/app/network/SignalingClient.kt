package com.phonemirror.app.network

import okhttp3.*
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Minimal WebSocket signaling client.
 * Use wss:// in production. The server currently supports temporary PIN pairing.
 */
class SignalingClient(
    private val endpoint: String,
    private val onEvent: (JSONObject) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var socket: WebSocket? = null

    fun connect() {
        val request = Request.Builder().url(endpoint).build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onStatus("Connected to PhoneMirror server")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try { onEvent(JSONObject(text)) }
                catch (_: Exception) { onStatus("Received an invalid server message") }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                onStatus("Unexpected binary signaling message")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                onStatus("Server is closing the connection")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onStatus("Connection failed: ${t.message ?: "network error"}")
            }
        })
    }

    fun createTemporaryPairing() = send(JSONObject().put("type", "create-pairing"))

    fun joinWithPin(pin: String) {
        require(pin.matches(Regex("\\d{6}"))) { "Pairing code must contain six digits" }
        send(JSONObject().put("type", "join-by-pin").put("pin", pin))
    }

    fun sendSignal(message: JSONObject) = send(message)

    private fun send(message: JSONObject) {
        socket?.send(message.toString())
            ?: onStatus("Connect to the server first")
    }

    fun disconnect() {
        socket?.close(1000, "User disconnected")
        socket = null
        http.dispatcher.executorService.shutdown()
    }
}
