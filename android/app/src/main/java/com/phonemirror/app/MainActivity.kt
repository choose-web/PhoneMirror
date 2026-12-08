package com.phonemirror.app

import android.os.Bundle
import android.content.Intent
import android.media.projection.MediaProjectionManager
import androidx.activity.result.contract.ActivityResultContracts
import com.phonemirror.app.capture.ScreenCaptureService
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.phonemirror.app.network.WebRtcSession
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonemirror.app.network.SignalingClient

class MainActivity : ComponentActivity() {
    private var projectionResult by mutableStateOf<Intent?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screenCaptureLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                projectionResult = result.data
                /* val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_START
                    putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
                }
                startForegroundService(serviceIntent) */
            }
        }
        setContent {
            MaterialTheme {
                PairingScreen(projectionData = projectionResult, onProjectionHandled = { projectionResult = null }, onStartScreenShare = {
                    val manager = getSystemService(MediaProjectionManager::class.java)
                    screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
                })
            }
        }
    }
}

@Composable
fun PairingScreen(projectionData: Intent?, onProjectionHandled: () -> Unit, onStartScreenShare: () -> Unit) {
    var serverUrl by remember {
        mutableStateOf("wss://phonemirror-server.onrender.com")
    }
    var pairingCode by remember { mutableStateOf("") }
    var generatedCode by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Not connected") }
    var client by remember { mutableStateOf<SignalingClient?>(null) }
    var webRtc by remember { mutableStateOf<WebRtcSession?>(null) }
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    fun ensureWebRtc(): WebRtcSession {
        webRtc?.let { return it }
        return WebRtcSession(
            context = context,
            sendSignal = { message -> client?.sendSignal(message) },
            onStatus = { message ->
                mainHandler.post { status = message }
            },
            onRemoteVideo = {
                mainHandler.post { status = "Remote video track received" }
            }
        ).also { webRtc = it }
    }

    DisposableEffect(Unit) {
        onDispose {
            webRtc?.close()
            client?.disconnect()
        }
    }

    LaunchedEffect(projectionData) {
        projectionData?.let { data ->
            try {
                val session = ensureWebRtc()
                session.startScreenCapture(data)
                session.createOffer()
                status = "Screen capture started; sending connection offer"
            } catch (e: Exception) {
                status = "Screen sharing error: ${e.message}"
            } finally {
                onProjectionHandled()
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "PhoneMirror",
                style = MaterialTheme.typography.headlineLarge
            )

            Text("Two-way Android screen connection")

            HorizontalDivider()

            OutlinedTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                label = { Text("Server WebSocket URL") },
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = {
                    try {
                        client?.disconnect()

                        val newClient = SignalingClient(
                            endpoint = serverUrl.trim(),
                            onEvent = { event ->
                                mainHandler.post {
                                    when (event.optString("type")) {
                                        "pairing-created" -> {
                                            generatedCode =
                                                event.optString("pin")
                                            status = "Pairing code generated"
                                        }
                                        "pairing-joined" -> {
                                            ensureWebRtc()
                                            status = "Successfully paired!"
                                        }
                                        "peer-joined" -> {
                                            ensureWebRtc()
                                            status = "Another phone joined"
                                        }
                                        "offer" ->
                                            ensureWebRtc().handleOffer(event.optString("sdp"))
                                        "answer" ->
                                            ensureWebRtc().handleAnswer(event.optString("sdp"))
                                        "ice-candidate" ->
                                            ensureWebRtc().handleIceCandidate(event)
                                        "peer-left" ->
                                            status = "Other phone disconnected"
                                        "room-closed" ->
                                            status = "Pairing room closed"
                                        "error" ->
                                            status = event.optString("message")
                                    }
                                }
                            },
                            onStatus = { message ->
                                mainHandler.post {
                                    status = message
                                }
                            }
                        )

                        client = newClient
                        newClient.connect()
                        status = "Connecting..."
                    } catch (e: Exception) {
                        status = "Error: ${e.message}"
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Connect to server")
            }

            Button(
                onClick = {
                    client?.createTemporaryPairing()
                        ?: run { status = "Connect first" }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Generate pairing code")
            }

            if (generatedCode.isNotEmpty()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Your pairing code")
                        Text(
                            generatedCode,
                            style = MaterialTheme.typography.headlineLarge
                        )
                    }
                }
            }

            HorizontalDivider()

            OutlinedTextField(
                value = pairingCode,
                onValueChange = {
                    pairingCode = it.filter(Char::isDigit).take(6)
                },
                label = { Text("Enter six-digit code") },
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = {
                    try {
                        client?.joinWithPin(pairingCode)
                            ?: run { status = "Connect first" }
                    } catch (e: Exception) {
                        status = e.message ?: "Invalid code"
                    }
                },
                enabled = pairingCode.length == 6,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Pair with phone")
            }

            HorizontalDivider()

            Text("Connection status: $status")

            OutlinedButton(
                onClick = {
                    client?.disconnect()
                    client = null
                    generatedCode = ""
                    status = "Disconnected"
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Disconnect")
            }

            Button(
                onClick = onStartScreenShare,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Start screen sharing")
            }
        }
    }
}
