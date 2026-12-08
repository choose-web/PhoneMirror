
package com.phonemirror.app.network

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import org.webrtc.*
import java.util.concurrent.atomic.AtomicBoolean

class WebRtcSession(
    context: Context,
    private val sendSignal: (JSONObject) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onRemoteVideo: (VideoTrack) -> Unit
) {
    companion object {
        private val initialized = AtomicBoolean(false)

        private fun initialize(context: Context) {
            if (initialized.compareAndSet(false, true)) {
                try {
                    PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions
                            .builder(context.applicationContext)
                            .createInitializationOptions()
                    )
                } catch (e: Exception) {
                    initialized.set(false)
                    throw e
                }
            }
        }
    }

    private val appContext = context.applicationContext
    private var eglBase: EglBase? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private val factory: PeerConnectionFactory
    private var peer: PeerConnection? = null
    private var screenCapturer: ScreenCapturerAndroid? = null
    private var screenSource: VideoSource? = null
    private var screenTrack: VideoTrack? = null

    init {
        initialize(context)

        factory = PeerConnectionFactory
            .builder()
            .createPeerConnectionFactory()

        createPeerConnection()
    }

    private fun createPeerConnection() {
        val iceServers = listOf(
            PeerConnection.IceServer.builder(
                "stun:stun.l.google.com:19302"
            ).createIceServer()
        )

        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(
                state: PeerConnection.SignalingState
            ) {}

            override fun onIceConnectionChange(
                state: PeerConnection.IceConnectionState
            ) {
                onStatus("WebRTC: $state")
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}

            override fun onIceGatheringChange(
                state: PeerConnection.IceGatheringState
            ) {}

            override fun onIceCandidate(candidate: IceCandidate) {
                sendSignal(
                    JSONObject()
                        .put("type", "ice-candidate")
                        .put("sdpMid", candidate.sdpMid)
                        .put("sdpMLineIndex", candidate.sdpMLineIndex)
                        .put("candidate", candidate.sdp)
                )
            }

            override fun onIceCandidatesRemoved(
                candidates: Array<out IceCandidate>
            ) {}

            override fun onAddStream(stream: MediaStream) {
                stream.videoTracks.firstOrNull()?.let(onRemoteVideo)
            }

            override fun onRemoveStream(stream: MediaStream) {}

            override fun onDataChannel(channel: DataChannel) {}

            override fun onRenegotiationNeeded() {}

            override fun onAddTrack(
                receiver: RtpReceiver,
                mediaStreams: Array<out MediaStream>
            ) {
                (receiver.track() as? VideoTrack)?.let(onRemoteVideo)
            }
        }

        peer = factory.createPeerConnection(iceServers, observer)
            ?: throw IllegalStateException("Could not create WebRTC connection")
    }

    fun startScreenCapture(permissionData: Intent) {
        if (screenTrack != null) {
            onStatus("Screen sharing is already active")
            return
        }

        val connection = peer ?: return

        try {
            val capturer = ScreenCapturerAndroid(
                permissionData,
                object : android.media.projection.MediaProjection.Callback() {
                    override fun onStop() {
                        onStatus("Screen capture permission was revoked")
                    }
                }
            )

            val egl = EglBase.create()
            val helper = SurfaceTextureHelper.create(
                "PhoneMirrorCapture",
                egl.eglBaseContext
            ) ?: throw IllegalStateException("Could not create texture helper")

            val source = factory.createVideoSource(capturer.isScreencast)
            capturer.initialize(helper, appContext, source.capturerObserver)

            val track = factory.createVideoTrack("phonemirror-screen", source)
            connection.addTrack(track, listOf("phonemirror-stream"))

            eglBase = egl
            textureHelper = helper
            screenCapturer = capturer
            screenSource = source
            screenTrack = track

            capturer.startCapture(1280, 720, 15)
            onStatus("Screen capture started")
        } catch (e: Exception) {
            onStatus("Screen capture failed: ${e.message}")
        }
    }

    fun createOffer() {
        val connection = peer ?: return

        connection.createOffer(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) {
                connection.setLocalDescription(object : SdpObserver {
                    override fun onSetSuccess() {
                        sendSignal(
                            JSONObject()
                                .put("type", "offer")
                                .put("sdp", description.description)
                            )
                    }

                    override fun onSetFailure(error: String) {
                        onStatus("Offer setup failed: $error")
                    }

                    override fun onCreateSuccess(description: SessionDescription) {}
                    override fun onCreateFailure(error: String) {}
                }, description)
            }

            override fun onCreateFailure(error: String) {
                onStatus("Offer creation failed: $error")
            }

            override fun onSetSuccess() {}
            override fun onSetFailure(error: String) {}
        }, MediaConstraints())
    }

    fun handleOffer(sdp: String) {
        val connection = peer ?: return
        val description = SessionDescription(
            SessionDescription.Type.OFFER,
            sdp
        )

        connection.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                connection.createAnswer(object : SdpObserver {
                    override fun onCreateSuccess(answer: SessionDescription) {
                        connection.setLocalDescription(object : SdpObserver {
                            override fun onSetSuccess() {
                                sendSignal(
                                    JSONObject()
                                        .put("type", "answer")
                                        .put("sdp", answer.description)
                                )
                            }

                            override fun onSetFailure(error: String) {
                                onStatus("Answer setup failed: $error")
                            }

                            override fun onCreateSuccess(description: SessionDescription) {}
                            override fun onCreateFailure(error: String) {}
                        }, answer)
                    }

                    override fun onCreateFailure(error: String) {
                        onStatus("Answer creation failed: $error")
                    }

                    override fun onSetSuccess() {}
                    override fun onSetFailure(error: String) {}
                }, MediaConstraints())
            }

            override fun onSetFailure(error: String) {
                onStatus("Offer rejected: $error")
            }

            override fun onCreateSuccess(description: SessionDescription) {}
            override fun onCreateFailure(error: String) {}
        }, description)
    }

    fun handleAnswer(sdp: String) {
        peer?.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                onStatus("Remote answer received")
            }

            override fun onSetFailure(error: String) {
                onStatus("Answer failed: $error")
            }

            override fun onCreateSuccess(description: SessionDescription) {}
            override fun onCreateFailure(error: String) {}
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    fun handleIceCandidate(message: JSONObject) {
        val candidate = IceCandidate(
            message.optString("sdpMid"),
            message.optInt("sdpMLineIndex"),
            message.optString("candidate")
        )
        peer?.addIceCandidate(candidate)
    }

    private fun stopScreenCapture() {
        try {
            screenCapturer?.stopCapture()
        } catch (e: Exception) {
            onStatus("Screen capture stopped: ${e.message}")
        }
        screenCapturer?.dispose()
        screenTrack?.dispose()
        screenSource?.dispose()
        textureHelper?.dispose()
        textureHelper = null
        eglBase?.release()
        eglBase = null
        screenCapturer = null
        screenTrack = null
        screenSource = null
    }

    fun close() {
        stopScreenCapture()
        peer?.close()
        peer?.dispose()
        peer = null
        factory.dispose()
    }
}

