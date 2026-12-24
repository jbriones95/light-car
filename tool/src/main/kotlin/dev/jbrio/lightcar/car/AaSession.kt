package dev.jbrio.lightcar.car

import com.thelightphone.sdk.LightUsbAccessoryConnection
import javax.net.ssl.KeyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface CarSessionState {
    data object Idle : CarSessionState
    data class Connecting(val target: String) : CarSessionState
    data class Handshaking(val detail: String) : CarSessionState
    data object Discovering : CarSessionState
    data class ConnectingChannels(val open: Int, val total: Int) : CarSessionState
    data class Projecting(val videoSession: Int, val headUnit: String) : CarSessionState
    data class Connected(val detail: String) : CarSessionState
    data class Stopped(val reason: String) : CarSessionState
    data class Failed(val reason: String) : CarSessionState
}

enum class CarLogLevel { Info, Warn, Error }

data class CarLogLine(val timeMs: Long, val level: CarLogLevel, val text: String)

data class CarVideoFrame(val timestampMicros: Long, val h264: ByteArray)

/**
 * The phone side of an Android Auto projection session.
 *
 * Modelled on AARE (github.com/prototux/AARE), the open-source phone-side
 * implementation, plus the head-unit reference AASDK/OpenAuto:
 *
 * - version negotiation (answer 1.7 or 6.2 depending on the head unit),
 * - TLS 1.2 mutual TLS inside AA control frames (phone = TLS server),
 * - authentication, service discovery, channel opening,
 * - the media handshake SETUP -> CONFIG -> START -> VIDEO_FOCUS,
 * - H.264 DATA frames with an ack-paced window and separate codec config,
 * - ping keepalive and silence watchdog,
 * - touch/steering-wheel input and sensor requests.
 */
class AaSession(
    private val targetLabel: String,
    private val linkFactory: () -> AaLink,
    private val keyManager: KeyManager,
    private val onInput: (AaInputEvent) -> Unit = {},
    private val onCarAudio: (ByteArray) -> Unit = {},
    private val onLogLine: (CarLogLine) -> Unit = {},
    private val phoneName: String = "Light Phone 3",
    private val certificateNote: String = "",
    /** Whether the phone originates pings; like the official phone, only on Wi-Fi. */
    private val sendPings: Boolean = true,
) {
    private val _state = MutableStateFlow<CarSessionState>(CarSessionState.Idle)
    val state: StateFlow<CarSessionState> = _state

    private val _log = MutableStateFlow<List<CarLogLine>>(emptyList())
    val log: StateFlow<List<CarLogLine>> = _log

    private var link: AaLink? = null
    private var tls: AaTls? = null
    private val assembler = AaMessageAssembler()
    private var job: Job? = null
    private var sessionScope: CoroutineScope? = null

    private val lifecycleLock = Any()
    @Volatile
    private var stopped = false
    private val resourceLock = Any()

    /** The exception behind the last [CarSessionState.Failed], for stack traces. */
    @Volatile
    var lastFailure: Throwable? = null
        private set

    @Volatile
    private var lastInboundMs = System.currentTimeMillis()

    @Volatile
    private var lastPingMs = 0L

    @Volatile
    private var pingsInFlight = 0

    /** Once the head unit has pinged, enforce the negotiated silence timeout. */
    @Volatile
    private var pingEvidence = false

    private var watchdog: Thread? = null
    private var pingIntervalMs = 1_000L
    private var deadAfterMs = 20_000L

    private var discovery: AaServiceDiscovery? = null
    private val channels = mutableMapOf<Int, AaHeadUnitChannel>()

    private class MediaChannel(
        val id: Int,
        val video: Boolean,
        val videoConfigs: List<AaVideoConfig> = emptyList(),
        val audioConfigs: List<AaAudioConfig> = emptyList(),
        val audioType: Int = 0,
    ) {
        var maxUnacked = 1
        var unacked = 0
        var started = false
        var focused = false
        var sessionId = 0
        var configurationIndices: List<Int> = emptyList()
        var chosenIndex = 0
        var startScheduled = false
    }

    private val mediaLock = Any()
    private val sendLock = Any()
    private val mediaChannels = mutableMapOf<Int, MediaChannel>()
    private var videoChannel: MediaChannel? = null
    private val videoQueue = ArrayDeque<CarVideoFrame>()
    private var codecConfig: ByteArray? = null
    @Volatile
    private var audioStreamLogged = false

    private var sensorChannelId = -1
    private var inputChannelId = -1
    private val sensorLock = Any()
    private val sensorQueue = ArrayDeque<Int>()
    private var sensorPending: Int? = null
    private val startedSensors = mutableSetOf<Int>()
    private val openedChannels = mutableSetOf<Int>()
    private var channelsToOpen = 0

    /** Touch geometry advertised by the head unit, in its own pixels. */
    @Volatile
    var headUnitTouchWidth: Int = 0
        private set

    @Volatile
    var headUnitTouchHeight: Int = 0
        private set

    /** The video config chosen for the projection stream. */
    @Volatile
    var selectedVideoConfig: AaVideoConfig? = null
        private set

    private val isStopped: Boolean get() = synchronized(lifecycleLock) { stopped }

    /** Publishes a state only while the session is still live. */
    private fun updateRunningState(newState: CarSessionState): Boolean = synchronized(lifecycleLock) {
        if (stopped) {
            false
        } else {
            _state.value = newState
            true
        }
    }

    fun start(scope: CoroutineScope): Job {
        val launched = synchronized(lifecycleLock) {
            if (stopped) {
                null
            } else {
                sessionScope = scope
                scope.launch(Dispatchers.IO) { runLoop() }
            }
        }
        launched?.let { job = it }
        return launched ?: kotlinx.coroutines.Job().apply { cancel() }
    }

    fun stop(reason: String = "Stopped") {
        val changed = synchronized(lifecycleLock) {
            if (stopped) {
                false
            } else {
                stopped = true
                val current = _state.value
                if (current !is CarSessionState.Failed && current !is CarSessionState.Stopped) {
                    _state.value = CarSessionState.Stopped(reason)
                }
                true
            }
        }
        if (changed) log(CarLogLevel.Info, reason)
        // Always run cleanup even if the reader loop already stopped: an
        // earlier failed session must still release its socket/TLS state.
        closeResources()
    }

    suspend fun awaitStop() {
        runCatching { job?.join() }
        job = null
    }

    /** Ends the session with a failure state and keeps the cause for the log. */
    private fun fail(reason: String, cause: Throwable? = null) {
        val changed = synchronized(lifecycleLock) {
            if (stopped) {
                false
            } else {
                stopped = true
                lastFailure = cause ?: AaProtocolException(reason)
                _state.value = CarSessionState.Failed(reason)
                true
            }
        }
        if (changed) log(CarLogLevel.Error, "Session failed: $reason")
        closeResources()
    }

    /** Closes the link/TLS once, from any thread, without holding [sendLock]. */
    private fun closeResources() {
        val currentLink: AaLink?
        val currentTls: AaTls?
        synchronized(resourceLock) {
            currentLink = link
            currentTls = tls
            link = null
            tls = null
        }
        runCatching { currentLink?.close() }
        runCatching { currentTls?.close() }
        stopWatchdog()
    }

    private fun stopWatchdog() {
        val thread = synchronized(resourceLock) {
            val current = watchdog
            watchdog = null
            current
        }
        thread?.interrupt()
    }

    /** Fails the session if [stillValid] holds after [delayMs], for silent refusals. */
    private fun scheduleFailure(delayMs: Long, reason: String, stillValid: () -> Boolean) {
        val scope = sessionScope ?: return
        scope.launch {
            delay(delayMs)
            if (!stopped && stillValid()) fail(reason)
        }
    }

    // -- outgoing media -----------------------------------------------------

    /** Queues an H.264 access unit produced by the video encoder. */
    fun offerVideoFrame(timestampMicros: Long, h264: ByteArray) {
        if (h264.isEmpty()) return
        synchronized(mediaLock) {
            if (videoQueue.size >= 12) videoQueue.removeFirst()
            videoQueue.addLast(CarVideoFrame(timestampMicros, h264))
        }
        pumpVideo()
    }

    /** SPS/PPS, sent as the video channel's CODEC_CONFIG message. */
    fun sendVideoCodecConfig(data: ByteArray) {
        if (data.isEmpty()) return
        val channel: Int
        synchronized(mediaLock) {
            codecConfig = data
            val media = videoChannel ?: return
            if (!media.started) return
            channel = media.id
        }
        send(channel, AaMessageType.SPECIFIC, encrypted = true, AaMediaId.CODEC_CONFIG, data)
    }

    fun sendMediaAudio(pcm: ByteArray) = sendMediaAudioPcm(pcm, pcm.size)

    /** Sends a captured PCM chunk on the car's media-audio channel. */
    fun sendMediaAudioPcm(pcm: ByteArray, length: Int) {
        if (length <= 0) return
        val channel = audioChannel(AaEnums.AUDIO_MEDIA) ?: return
        sendAudioData(channel, pcm, length)
    }

    fun sendSystemAudio(pcm: ByteArray) {
        val channel = audioChannel(AaEnums.AUDIO_SYSTEM) ?: return
        sendAudioData(channel, pcm, pcm.size)
    }

    /**
     * Android Auto audio DATA: 2-byte message id, 8-byte big-endian timestamp
     * (microseconds) and 16-bit PCM. Paced by the head unit's ACK window.
     */
    private fun sendAudioData(channelId: Int, pcm: ByteArray, length: Int) {
        val media = synchronized(mediaLock) { mediaChannels[channelId] } ?: return
        var firstChunk = false
        synchronized(mediaLock) {
            if (!media.started) return
            if (media.unacked >= media.maxUnacked + 4) return
            media.unacked++
            if (!audioStreamLogged) {
                audioStreamLogged = true
                firstChunk = true
            }
        }
        if (firstChunk) {
            val config = media.audioConfigs.getOrNull(media.chosenIndex)
            log(
                CarLogLevel.Info,
                "Sending audio PCM on channel $channelId" +
                    (config?.let { " (${it.sampleRate} Hz, ${it.channelCount} ch, ${it.bitDepth}-bit)" } ?: ""),
            )
        }
        val timestamp = System.nanoTime() / 1_000L
        val body = ByteArray(8 + length)
        for (i in 0 until 8) {
            body[i] = ((timestamp ushr ((7 - i) * 8)) and 0xFF).toByte()
        }
        pcm.copyInto(body, 8, 0, length)
        send(channelId, AaMessageType.SPECIFIC, encrypted = true, AaMediaId.DATA, body)
    }

    private fun audioChannel(audioType: Int): Int? =
        channels.values.firstOrNull {
            it.avChannel?.audioType == audioType && it.avChannel.videoConfigs.isEmpty()
        }?.channelId

    // Car sensors are requested by the phone; the car streams SensorBatch
    // updates to us. The phone does not send GPS/night/driving events, so
    // these entry points are intentionally no-ops (the location shown in the
    // projected UI comes from the phone itself).
    @Suppress("UNUSED_PARAMETER")
    fun sendGps(
        timestampMicros: Long,
        latitude: Double,
        longitude: Double,
        accuracyMeters: Int,
        speedMps: Int,
        bearingDegrees: Int,
    ) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun sendNightMode(isNight: Boolean) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun sendDrivingStatus(status: Int) = Unit

    fun requestAudioFocus(type: Int = AaEnums.AUDIO_FOCUS_GAIN) {
        send(
            AaChannel.CONTROL,
            AaMessageType.SPECIFIC,
            encrypted = true,
            AaControlId.AUDIO_FOCUS_REQUEST,
            AaMessages.audioFocusRequest(type),
        )
    }

    // -- main loop ----------------------------------------------------------

    private fun runLoop() {
        if (!updateRunningState(CarSessionState.Connecting(targetLabel))) return
        log(CarLogLevel.Info, "Connecting to $targetLabel")
        if (certificateNote.isNotBlank()) log(CarLogLevel.Info, certificateNote)
        try {
            val opened = linkFactory()
            // Stop may have been pressed while the socket/USB was connecting.
            val stillWanted = synchronized(lifecycleLock) {
                if (stopped) {
                    false
                } else {
                    link = opened
                    true
                }
            }
            if (!stillWanted) {
                runCatching { opened.close() }
                return
            }
            log(CarLogLevel.Info, "Connected to $targetLabel")
            if (!updateRunningState(CarSessionState.Handshaking("Waiting for the head unit"))) return

            while (!isStopped) {
                val frame = opened.readFrame() ?: break
                lastInboundMs = System.currentTimeMillis()
                val payload = when (frame.header.encryption) {
                    AaEncryption.PLAIN -> frame.payload
                    AaEncryption.ENCRYPTED -> {
                        val secure = tls
                            ?: throw AaProtocolException("Encrypted frame before the TLS handshake")
                        secure.decrypt(frame.payload)
                    }
                }
                val message = assembler.append(frame.header, payload) ?: continue
                handleMessage(message)
            }
            val closedByPeer = synchronized(lifecycleLock) {
                if (stopped) {
                    false
                } else {
                    stopped = true
                    _state.value = CarSessionState.Stopped("The head unit closed the connection")
                    true
                }
            }
            if (closedByPeer) {
                log(CarLogLevel.Warn, "Connection closed by the head unit")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!isStopped) {
                fail(describeFailure(e), e)
            }
        } finally {
            closeResources()
        }
    }

    private fun describeFailure(e: Throwable): String = when (e) {
        is java.net.SocketTimeoutException -> "Timed out reaching $targetLabel"
        is java.net.ConnectException -> "No head unit at $targetLabel"
        is java.net.UnknownHostException -> "Unknown address ${e.message.orEmpty()}"
        is javax.net.ssl.SSLException -> "TLS failed: ${e.message.orEmpty()}"
        is AaProtocolException -> e.message ?: "Android Auto protocol error"
        else -> e.message ?: e::class.simpleName ?: "Unknown error"
    }

    private fun handleMessage(message: AssembledMessage) {
        if (isStopped) return
        if (message.payload.size < 2) {
            log(CarLogLevel.Warn, "Ignoring a ${message.payload.size} byte message")
            return
        }
        val id = message.messageId()
        val body = message.body()
        val inputReport = id == AaInputId.INPUT_REPORT &&
            (channels[message.channelId]?.inputChannel != null || message.channelId == inputChannelId)
        if (id != AaMediaId.DATA && id != AaMediaId.ACK && !inputReport) {
            log(
                CarLogLevel.Info,
                "rx ch=${message.channelId} id=0x${id.toString(16).padStart(4, '0')} len=${body.size}" +
                    if (message.messageType == AaMessageType.CONTROL) " ctl" else "",
            )
        }
        if (message.channelId == AaChannel.CONTROL) {
            handleControl(id, body)
        } else {
            handleChannel(message.channelId, id, body)
        }
    }

    private fun handleControl(id: Int, body: ByteArray) {
        when (id) {
            AaControlId.VERSION_REQUEST -> {
                val (major, minor) = AaMessages.parseVersionRequest(body)
                val (replyMajor, replyMinor) = AaMessages.versionReply(major, minor)
                log(CarLogLevel.Info, "Head unit protocol $major.$minor, answering $replyMajor.$replyMinor")
                send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = false,
                    AaControlId.VERSION_RESPONSE,
                    AaMessages.versionResponse(replyMajor, replyMinor),
                )
                scheduleFailure(
                    15_000,
                    "TLS handshake did not complete (head unit rejected our certificate?)",
                ) { tls?.handshakeComplete != true }
            }

            AaControlId.SSL_HANDSHAKE -> {
                val secure = tls ?: AaTls.server(keyManager).also { tls = it }
                val reply = secure.handshakeStep(body)
                log(CarLogLevel.Info, "TLS rx ${body.size} B -> tx ${reply.size} B (done=${secure.handshakeComplete})")
                if (reply.isNotEmpty()) {
                    send(AaChannel.CONTROL, AaMessageType.SPECIFIC, encrypted = false, AaControlId.SSL_HANDSHAKE, reply)
                }
                if (secure.handshakeComplete) {
                    log(
                        CarLogLevel.Info,
                        "TLS up: ${secure.protocol} ${secure.cipherSuite}; head unit cert: " +
                            (secure.peerCertificate ?: "none"),
                    )
                    log(
                        CarLogLevel.Info,
                        "Head unit certificate SHA-256: ${secure.peerCertificateFingerprint ?: "none"}",
                    )
                    updateRunningState(CarSessionState.Handshaking("TLS established, authenticating"))
                    scheduleFailure(
                        10_000,
                        "No AUTH_COMPLETE after TLS (head unit may have rejected the certificate)",
                    ) { _state.value is CarSessionState.Handshaking }
                }
            }

            AaControlId.AUTH_COMPLETE -> {
                val status = AaMessages.parseAuthResponse(body)
                log(CarLogLevel.Info, "AUTH_COMPLETE status=$status")
                if (status != 0) {
                    throw AaProtocolException(authFailure(status))
                }
                check(tls?.handshakeComplete == true) { "Auth complete before the TLS handshake" }
                log(CarLogLevel.Info, "Authenticated")
                updateRunningState(CarSessionState.Discovering)
                send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaControlId.SERVICE_DISCOVERY_REQUEST,
                    AaMessages.serviceDiscoveryRequest(phoneName, "Light Car"),
                )
                scheduleFailure(10_000, "No service discovery response from the head unit") {
                    _state.value is CarSessionState.Discovering
                }
            }

            AaControlId.SERVICE_DISCOVERY_RESPONSE -> {
                val serviceDiscovery = AaMessages.parseServiceDiscoveryResponse(body)
                discovery = serviceDiscovery
                pingIntervalMs = serviceDiscovery.pingIntervalMs.toLong().coerceIn(250, 5_000)
                if (serviceDiscovery.pingTimeoutMs > 0) {
                    deadAfterMs = maxOf(serviceDiscovery.pingTimeoutMs.toLong() * 3, 20_000)
                }
                log(
                    CarLogLevel.Info,
                    "Head unit: ${serviceDiscovery.headUnitManufacturer} ${serviceDiscovery.headUnitModel}" +
                        " [${serviceDiscovery.displayName}] (${serviceDiscovery.channels.size} channels)",
                )
                log(
                    CarLogLevel.Info,
                    "Services: " + serviceDiscovery.channels.joinToString { channel ->
                        "#${channel.channelId} " + when {
                            channel.avChannel?.videoConfigs?.isNotEmpty() == true -> "video"
                            channel.avChannel != null -> "audio:${channel.avChannel.audioType}"
                            channel.avInputChannel != null -> "mic"
                            channel.inputChannel != null -> "input"
                            channel.sensorTypes.isNotEmpty() -> "sensors"
                            else -> "other"
                        }
                    },
                )
                log(
                    CarLogLevel.Info,
                    "Ping interval ${serviceDiscovery.pingIntervalMs} ms, timeout ${serviceDiscovery.pingTimeoutMs} ms",
                )
                serviceDiscovery.channels.firstOrNull { it.inputChannel != null }?.inputChannel?.let { input ->
                    log(
                        CarLogLevel.Info,
                        "Input touchscreen ${input.touchScreenWidth}x${input.touchScreenHeight}, " +
                            "${input.supportedKeycodes.size} keys",
                    )
                }
                openChannels(serviceDiscovery)
                startWatchdog()
            }

            AaControlId.PING_REQUEST -> {
                pingEvidence = true
                val timestamp = AaMessages.parsePing(body)
                // Everything after authentication is encrypted; AARE always
                // sends control replies through its encrypting send path.
                send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = tls?.handshakeComplete == true,
                    AaControlId.PING_RESPONSE,
                    AaMessages.ping(timestamp),
                )
            }

            AaControlId.PING_RESPONSE -> {
                pingEvidence = true
                pingsInFlight = (pingsInFlight - 1).coerceAtLeast(0)
            }

            AaControlId.SHUTDOWN_REQUEST -> {
                val reason = AaMessages.parseShutdownRequest(body)
                log(CarLogLevel.Info, "Head unit requested shutdown (reason $reason)")
                send(AaChannel.CONTROL, AaMessageType.SPECIFIC, encrypted = true, AaControlId.SHUTDOWN_RESPONSE, AaMessages.shutdownResponse())
                stop("Head unit shut the session down")
            }

            AaControlId.AUDIO_FOCUS_REQUEST -> {
                val type = AaMessages.parseAudioFocusRequest(body)
                val response = if (type == AaEnums.AUDIO_FOCUS_RELEASE) {
                    AaEnums.AUDIO_STATE_LOSS
                } else {
                    AaEnums.AUDIO_STATE_GAIN
                }
                send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaControlId.AUDIO_FOCUS_RESPONSE,
                    AaMessages.audioFocusNotification(response),
                )
            }

            AaControlId.AUDIO_FOCUS_RESPONSE -> {
                log(CarLogLevel.Info, "Audio focus state ${AaMessages.parseAudioFocusNotification(body)}")
            }

            AaControlId.NAVIGATION_FOCUS_REQUEST -> {
                send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaControlId.NAVIGATION_FOCUS_RESPONSE,
                    AaMessages.navigationFocusResponse(2),
                )
            }

            AaControlId.NAVIGATION_FOCUS_RESPONSE -> Unit

            AaControlId.VOICE_SESSION_REQUEST -> {
                log(CarLogLevel.Warn, "Voice session request is not supported yet")
            }

            else -> log(CarLogLevel.Warn, "Unhandled control message 0x${id.toString(16)}")
        }
    }

    private fun authFailure(status: Int): String = when (status) {
        AaEnums.STATUS_AUTHENTICATION_FAILURE -> "Head unit rejected the phone certificate"
        AaEnums.STATUS_CERT_NOT_YET_VALID -> "Phone certificate is not valid yet"
        AaEnums.STATUS_CERT_EXPIRED -> "Phone certificate has expired"
        else -> "Head unit rejected authentication (status $status)"
    }

    private fun handleChannel(channelId: Int, id: Int, body: ByteArray) {
        if (id == AaControlId.CHANNEL_OPEN_RESPONSE) {
            onChannelOpenResponse(channelId, body)
            return
        }
        val descriptor = channels[channelId]
        when {
            descriptor?.inputChannel != null || channelId == inputChannelId ->
                handleInputChannel(channelId, id, body)

            descriptor?.sensorTypes?.isNotEmpty() == true || channelId == sensorChannelId ->
                handleSensorChannel(channelId, id, body)

            else -> handleMediaChannel(channelId, id, body)
        }
    }

    private fun handleInputChannel(channelId: Int, id: Int, body: ByteArray) {
        when (id) {
            // All these message ids are shared across channel types (0x8001 is
            // also media START and sensor REQUEST), so route by channel first.
            AaInputId.INPUT_REPORT -> {
                val event = AaMessages.parseInputEvent(body)
                val location = event.touchLocations.firstOrNull()
                if (event.touchAction == AaEnums.TOUCH_PRESS || event.touchAction == AaEnums.TOUCH_RELEASE) {
                    val kind = if (event.touchAction == AaEnums.TOUCH_PRESS) "down" else "up"
                    log(
                        CarLogLevel.Info,
                        "Touch $kind x=${location?.x} y=${location?.y} " +
                            "(panel ${headUnitTouchWidth}x${headUnitTouchHeight})",
                    )
                } else if (event.buttonScanCode != null) {
                    log(CarLogLevel.Info, "Key ${event.buttonScanCode} pressed=${event.buttonPressed}")
                }
                onInput(event)
            }
            AaInputId.KEY_BINDING_RESPONSE -> Unit
            else -> log(CarLogLevel.Warn, "Unhandled input channel $channelId message 0x${id.toString(16)}")
        }
    }

    private fun handleSensorChannel(channelId: Int, id: Int, body: ByteArray) {
        when (id) {
            AaSensorId.RESPONSE, AaSensorId.ERROR -> sensorAnswered()
            AaSensorId.BATCH -> Unit
            else -> log(CarLogLevel.Warn, "Unhandled sensor channel $channelId message 0x${id.toString(16)}")
        }
    }

    private fun handleMediaChannel(channelId: Int, id: Int, body: ByteArray) {
        when (id) {
            AaMediaId.CONFIG -> onMediaConfig(channelId, body)

            AaMediaId.ACK -> {
                val ack = AaMessages.parseMediaAck(body)
                synchronized(mediaLock) {
                    mediaChannels[channelId]?.let { it.unacked = (it.unacked - ack.count).coerceAtLeast(0) }
                }
                pumpVideo()
            }

            AaMediaId.VIDEO_FOCUS_REQUEST -> {
                val request = AaMessages.parseVideoFocusRequest(body)
                val projected = request.focusMode == AaEnums.FOCUS_PROJECTED ||
                    request.focusMode == AaEnums.FOCUS_PROJECTED_NO_INPUT
                val reply = if (projected) request.focusMode else AaEnums.FOCUS_NATIVE
                log(CarLogLevel.Info, "Video focus request -> ${if (projected) "projected" else "native"}")
                send(
                    channelId,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaMediaId.VIDEO_FOCUS_NOTIFICATION,
                    AaMessages.videoFocusNotification(reply),
                )
                synchronized(mediaLock) {
                    mediaChannels[channelId]?.focused = projected
                }
                pumpVideo()
            }

            AaMediaId.VIDEO_FOCUS_NOTIFICATION -> {
                val focus = AaMessages.parseVideoFocusNotification(body)
                val projected = focus == AaEnums.FOCUS_PROJECTED || focus == AaEnums.FOCUS_PROJECTED_NO_INPUT
                synchronized(mediaLock) {
                    mediaChannels[channelId]?.focused = projected
                }
                log(CarLogLevel.Info, "Video focus: ${if (projected) "projected" else "native ($focus)"}")
                pumpVideo()
            }

            AaMediaId.START -> {
                // Older head units send START as an indication after setup.
                log(CarLogLevel.Info, "Head unit sent START on channel $channelId (legacy flow)")
                synchronized(mediaLock) {
                    mediaChannels[channelId]?.let {
                        it.started = true
                        it.focused = true
                    }
                }
                if (channelId == videoChannel?.id) {
                    updateRunningState(CarSessionState.Projecting(0, headUnitLabel()))
                }
                pumpVideo()
            }

            AaMediaId.STOP -> {
                synchronized(mediaLock) {
                    mediaChannels[channelId]?.started = false
                }
                log(CarLogLevel.Warn, "Channel $channelId stopped")
            }

            AaMediaId.DATA -> {
                if (body.size > 8) onCarAudio(body.copyOfRange(8, body.size))
            }

            else -> log(CarLogLevel.Warn, "Unhandled media channel $channelId message 0x${id.toString(16)}")
        }
    }

    private fun onChannelOpenResponse(channelId: Int, body: ByteArray) {
        val status = AaMessages.parseChannelOpenResponse(body)
        if (status != AaEnums.STATUS_SUCCESS) {
            val name = when (status) {
                -4 -> "INVALID_SERVICE"
                -5 -> "INVALID_CHANNEL"
                -6 -> "INVALID_PRIORITY"
                else -> "status $status"
            }
            log(CarLogLevel.Warn, "Channel $channelId open failed ($name)")
            return
        }
        openedChannels += channelId
        updateRunningState(CarSessionState.ConnectingChannels(openedChannels.size, channelsToOpen))
        log(CarLogLevel.Info, "Channel $channelId open")

        val media = synchronized(mediaLock) { mediaChannels[channelId] }
        if (media != null) {
            send(
                channelId,
                AaMessageType.SPECIFIC,
                encrypted = true,
                AaMediaId.SETUP,
                AaMessages.mediaSetup(if (media.video) AaEnums.CODEC_VIDEO_H264_BP else AaEnums.CODEC_AUDIO_PCM),
            )
        }
        if (channelId == inputChannelId) {
            val keycodes = channels[channelId]?.inputChannel?.supportedKeycodes.orEmpty()
            send(
                channelId,
                AaMessageType.SPECIFIC,
                encrypted = true,
                AaInputId.KEY_BINDING_REQUEST,
                AaMessages.keyBindingRequest(keycodes),
            )
        }
        // Car sensor requests are intentionally not sent: the VW MIB3 answers
        // them with UNEXPECTED_MESSAGE (0xff), and Light Car does not consume
        // sensor batches yet.
    }

    private fun startSensorRequests() {
        val offered = channels[sensorChannelId]?.sensorTypes.orEmpty()
        val preferred = listOf(
            AaEnums.SENSOR_DRIVING_STATUS,
            AaEnums.SENSOR_NIGHT_DATA,
            AaEnums.SENSOR_LOCATION,
        )
        val ordered = (preferred.filter { it in offered } + offered.filter { it !in preferred }).distinct()
        synchronized(sensorLock) {
            sensorQueue.clear()
            sensorQueue.addAll(ordered)
            sensorPending = null
        }
        requestNextSensor()
    }

    private fun sensorAnswered() {
        synchronized(sensorLock) { sensorPending = null }
        requestNextSensor()
    }

    private fun requestNextSensor() {
        if (stopped) return
        var type = -1
        synchronized(sensorLock) {
            if (sensorPending != null) return
            val next = sensorQueue.removeFirstOrNull() ?: return
            sensorPending = next
            startedSensors += next
            type = next
        }
        send(
            sensorChannelId,
            AaMessageType.SPECIFIC,
            encrypted = true,
            AaSensorId.REQUEST,
            AaMessages.sensorRequest(type, 0L),
        )
        sessionScope?.launch {
            delay(2_000)
            val timedOut = synchronized(sensorLock) {
                if (sensorPending == type) {
                    sensorPending = null
                    true
                } else {
                    false
                }
            }
            if (timedOut) requestNextSensor()
        }
    }

    private fun onMediaConfig(channelId: Int, body: ByteArray) {
        val media = synchronized(mediaLock) { mediaChannels[channelId] } ?: return
        val config = AaMessages.parseMediaConfig(body)
        val chosen = if (media.video) {
            AaMessages.chooseVideoIndex(media.videoConfigs, config.configurationIndices)
        } else {
            AaMessages.chooseAudioIndex(media.audioType, media.audioConfigs, config.configurationIndices)
        }
        synchronized(mediaLock) {
            media.maxUnacked = config.maxUnacked
            media.configurationIndices = config.configurationIndices
            media.chosenIndex = chosen
        }
        val selection = if (media.video) {
            val video = media.videoConfigs.getOrNull(chosen)
            selectedVideoConfig = video
            if (video != null) {
                val layout = ProjectionLayout.of(video)
                " -> config $chosen ${video.width}x${video.height} visible " +
                    "${layout.visibleWidth}x${layout.visibleHeight}${layout.describe()}" +
                    " dpi=${video.dpi}"
            } else {
                " -> config $chosen (head unit offered no video configuration)"
            }
        } else {
            val audio = media.audioConfigs.getOrNull(chosen)
            if (audio != null) {
                " -> config $chosen ${audio.sampleRate} Hz ${audio.channelCount} ch ${audio.bitDepth}-bit"
            } else {
                " -> config $chosen"
            }
        }
        log(
            CarLogLevel.Info,
            "Channel $channelId config: status=${config.status} maxUnacked=${config.maxUnacked} " +
                "indices=${config.configurationIndices}$selection",
        )
        if (config.status == AaEnums.CONFIG_READY || config.status == 0) {
            startMedia(media)
        } else {
            scheduleStart(media)
        }
    }

    /** A WAIT config starts anyway after a grace period, like AARE. */
    private fun scheduleStart(media: MediaChannel) {
        synchronized(mediaLock) {
            if (media.startScheduled || media.started) return
            media.startScheduled = true
        }
        sessionScope?.launch {
            delay(2_000)
            startMedia(media)
        }
    }

    private fun startMedia(media: MediaChannel) {
        if (stopped) return
        val index: Int
        val isVideo: Boolean
        synchronized(mediaLock) {
            if (media.started) return
            media.started = true
            index = media.chosenIndex
            media.sessionId = 0
            isVideo = media.video
            if (isVideo) media.focused = true // optimistic until the car answers
        }
        send(media.id, AaMessageType.SPECIFIC, encrypted = true, AaMediaId.START, AaMessages.mediaStart(0, index))
        log(CarLogLevel.Info, "Started ${if (isVideo) "video" else "audio"} stream on channel ${media.id} (config $index)")

        if (isVideo) {
            send(
                media.id,
                AaMessageType.SPECIFIC,
                encrypted = true,
                AaMediaId.VIDEO_FOCUS_REQUEST,
                AaMessages.videoFocusRequest(AaEnums.FOCUS_PROJECTED),
            )
            synchronized(mediaLock) { codecConfig }?.let { config ->
                send(media.id, AaMessageType.SPECIFIC, encrypted = true, AaMediaId.CODEC_CONFIG, config)
            }
            updateRunningState(CarSessionState.Projecting(0, headUnitLabel()))
            requestAudioFocus()
            pumpVideo()
        }
    }

    private fun pumpVideo() {
        synchronized(mediaLock) {
            val media = videoChannel ?: return
            if (!media.started || !media.focused) return
            if (link == null) return
            while (media.unacked < media.maxUnacked && videoQueue.isNotEmpty()) {
                val frame = videoQueue.removeFirst()
                val timestamp = ByteArray(8)
                for (i in 0 until 8) {
                    timestamp[i] = ((frame.timestampMicros ushr ((7 - i) * 8)) and 0xFF).toByte()
                }
                send(
                    media.id,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaMediaId.DATA,
                    timestamp + frame.h264,
                )
                media.unacked++
            }
        }
    }

    private fun openChannels(serviceDiscovery: AaServiceDiscovery) {
        serviceDiscovery.channels.forEach { channels[it.channelId] = it }
        val toOpen = mutableListOf<Int>()

        serviceDiscovery.channels.forEach { channel ->
            val av = channel.avChannel
            when {
                av != null && av.videoConfigs.isNotEmpty() && videoChannel == null -> {
                    videoChannel = MediaChannel(channel.channelId, video = true, videoConfigs = av.videoConfigs)
                    synchronized(mediaLock) { mediaChannels[channel.channelId] = videoChannel!! }
                    // The concrete resolution is selected when the head unit's
                    // media CONFIG names its preferred video configuration indices.
                    selectedVideoConfig = null
                    toOpen += channel.channelId
                }

                av != null && av.videoConfigs.isEmpty() && av.codecType == AaEnums.CODEC_AUDIO_PCM -> {
                    synchronized(mediaLock) {
                        mediaChannels[channel.channelId] = MediaChannel(
                            id = channel.channelId,
                            video = false,
                            audioConfigs = av.audioConfigs,
                            audioType = av.audioType,
                        )
                    }
                    toOpen += channel.channelId
                }

                channel.inputChannel != null && inputChannelId < 0 -> {
                    inputChannelId = channel.channelId
                    headUnitTouchWidth = channel.inputChannel.touchScreenWidth
                    headUnitTouchHeight = channel.inputChannel.touchScreenHeight
                    toOpen += channel.channelId
                }

                channel.sensorTypes.isNotEmpty() && sensorChannelId < 0 -> {
                    sensorChannelId = channel.channelId
                    toOpen += channel.channelId
                }
            }
        }

        channelsToOpen = toOpen.size
        if (toOpen.isEmpty()) {
            updateRunningState(CarSessionState.Connected("No supported channels on this head unit"))
            log(CarLogLevel.Warn, "The head unit did not advertise media, input or sensor channels")
            return
        }

        updateRunningState(CarSessionState.ConnectingChannels(0, toOpen.size))
        toOpen.forEach { channelId ->
            send(
                channelId,
                AaMessageType.CONTROL,
                encrypted = true,
                AaControlId.CHANNEL_OPEN_REQUEST,
                AaMessages.channelOpenRequest(channelId, 0),
            )
        }
    }

    private fun headUnitLabel(): String {
        val d = discovery ?: return "Android Auto"
        return listOf(d.headUnitManufacturer, d.headUnitModel)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { d.displayName.ifBlank { "Android Auto" } }
    }

    // -- keepalive ----------------------------------------------------------

    private fun startWatchdog() {
        if (isStopped) return
        lastPingMs = System.currentTimeMillis()
        val thread = Thread({
            while (!stopped) {
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                val now = System.currentTimeMillis()
                val silent = now - lastInboundMs
                val silenceLimit = if (pingEvidence) deadAfterMs else 60_000L
                if (silent > silenceLimit) {
                    stop("Head unit silent for $silent ms")
                    return@Thread
                }
                // On USB the phone only answers the head unit's pings, as the
                // phone side of Android Auto does (AARE SessionOptions.sendPings).
                if (sendPings && now - lastPingMs >= pingIntervalMs && pingsInFlight < 10) {
                    lastPingMs = now
                    pingsInFlight++
                    runCatching {
                        send(
                            AaChannel.CONTROL,
                            AaMessageType.SPECIFIC,
                            encrypted = true,
                            AaControlId.PING_REQUEST,
                            AaMessages.ping(System.nanoTime()),
                        )
                    }
                }
            }
        }, "lightcar-ping").apply {
            isDaemon = true
        }
        val alreadyStopped = synchronized(resourceLock) {
            if (stopped) {
                true
            } else {
                watchdog = thread
                false
            }
        }
        if (!alreadyStopped) thread.start()
    }

    // -- io -----------------------------------------------------------------

    private fun send(channelId: Int, messageType: AaMessageType, encrypted: Boolean, messageId: Int, body: ByteArray) {
        if (stopped || channelId < 0) return
        // TLS records and frame writes must stay in one order: multiple
        // threads (reader replies, keepalive, media) can send concurrently.
        var failure: Throwable? = null
        synchronized(sendLock) {
            if (stopped) return
            val l = link ?: return
            val payload = ByteArray(2 + body.size)
            payload[0] = (messageId ushr 8).toByte()
            payload[1] = messageId.toByte()
            body.copyInto(payload, 2)

            val secure = tls
            try {
                val frames = AaFraming.encode(
                    channelId = channelId,
                    messageType = messageType,
                    encryption = if (encrypted) AaEncryption.ENCRYPTED else AaEncryption.PLAIN,
                    payload = payload,
                    encrypt = if (encrypted) ({ chunk -> secure!!.encrypt(chunk) }) else null,
                )
                if (messageId != AaMediaId.DATA && messageId != AaMediaId.ACK) {
                    log(
                        CarLogLevel.Info,
                        "tx ch=$channelId id=0x${messageId.toString(16).padStart(4, '0')} len=${body.size}" +
                            (if (messageType == AaMessageType.CONTROL) " ctl" else "") +
                            (if (encrypted) " enc" else ""),
                    )
                }
                l.writeFrames(frames)
            } catch (e: Throwable) {
                failure = e
            }
        }
        // Surface a write failure instead of dropping the session silently:
        // waits for the head unit's reply or watchdog are otherwise long.
        failure?.let { error ->
            if (!isStopped) {
                fail("Connection lost: ${error.message ?: error::class.simpleName ?: "write failed"}", error)
            }
        }
    }

    private fun log(level: CarLogLevel, text: String) {
        val line = CarLogLine(System.currentTimeMillis(), level, text)
        _log.update { lines -> (lines + line).takeLast(200) }
        runCatching { onLogLine(line) }
    }

    companion object {
        fun tcp(
            host: String,
            port: Int,
            keyManager: KeyManager,
            onInput: (AaInputEvent) -> Unit = {},
            onCarAudio: (ByteArray) -> Unit = {},
            onLogLine: (CarLogLine) -> Unit = {},
            phoneName: String = "Light Phone 3",
            certificateNote: String = "",
        ): AaSession = AaSession(
            targetLabel = "$host:$port",
            linkFactory = { AaTransport.connect(host, port) },
            keyManager = keyManager,
            onInput = onInput,
            onCarAudio = onCarAudio,
            onLogLine = onLogLine,
            phoneName = phoneName,
            certificateNote = certificateNote,
        )

        fun usb(
            connection: LightUsbAccessoryConnection,
            keyManager: KeyManager,
            onInput: (AaInputEvent) -> Unit = {},
            onCarAudio: (ByteArray) -> Unit = {},
            onLogLine: (CarLogLine) -> Unit = {},
            phoneName: String = "Light Phone 3",
            certificateNote: String = "",
        ): AaSession = AaSession(
            targetLabel = "USB",
            linkFactory = { UsbAaLink(connection) },
            keyManager = keyManager,
            onInput = onInput,
            onCarAudio = onCarAudio,
            onLogLine = onLogLine,
            phoneName = phoneName,
            certificateNote = certificateNote,
            sendPings = false,
        )
    }
}

