package dev.jbrio.lightcar.car

import com.thelightphone.sdk.LightUsbAccessoryConnection
import dev.jbrio.lightcar.CarLogRing
import javax.net.ssl.KeyManager
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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
 *
 * The session owns lifecycle, framing, TLS setup and sends. Incoming message
 * routing lives in [AaMessageHandler], channels in [AaChannelTable], audio in
 * [AaAudioSender], video pacing in [AaVideoPump] and keepalive in
 * [AaWatchdog].
 */
class AaSession internal constructor(
    private val targetLabel: String,
    private val linkFactory: () -> AaLink,
    private val keyManager: KeyManager,
    private val onInput: (AaInputEvent) -> Unit = {},
    private val onCarAudio: (ByteArray) -> Unit = {},
    private val onLogLine: (CarLogLine) -> Unit = {},
    internal val phoneName: String = "Light Phone 3",
    private val certificateNote: String = "",
    /** Trust policy for the head unit certificate; USB keeps the cable as its boundary. */
    private val trustManager: X509TrustManager = AaTls.trustAllManager(),
    /** Called once TLS is up with the head unit certificate fingerprint, if one was sent. */
    private val onTlsEstablished: (String?) -> Unit = {},
    /** Whether the phone originates pings; like the official phone, only on Wi-Fi. */
    private val sendPings: Boolean = true,
    /** Called when the head unit regains video focus or starts video. */
    private val onVideoRefresh: () -> Unit = {},
    /** Pre-TLS rules for this link; tests shorten its timeout and stale limit. */
    internal val handshakePolicy: AaHandshakePolicy = AaHandshakePolicy(),
) {
    private val _state = MutableStateFlow<CarSessionState>(CarSessionState.Idle)
    val state: StateFlow<CarSessionState> = _state

    private val _log = MutableStateFlow<List<CarLogLine>>(emptyList())
    val log: StateFlow<List<CarLogLine>> = _log
    private val logLock = Any()
    private val logRing = CarLogRing(LOG_CAPACITY)

    @Volatile
    private var link: AaLink? = null
    @Volatile
    private var tls: AaTls? = null
    private val assembler = AaMessageAssembler()
    @Volatile
    private var job: Job? = null
    @Volatile
    private var sessionScope: CoroutineScope? = null

    private val lifecycleLock = Any()
    @Volatile
    private var stopped = false
    private val resourceLock = Any()
    private val sendLock = Any()

    /** The exception behind the last [CarSessionState.Failed], for stack traces. */
    @Volatile
    var lastFailure: Throwable? = null
        private set

    /**
     * True when the link failed before the head unit started talking, so a
     * fresh accessory connection may succeed.
     */
    @Volatile
    var retryableFailure: Boolean = false
        private set

    internal val channelTable = AaChannelTable(this)

    internal val videoPump = AaVideoPump(
        table = channelTable,
        canSend = { link != null },
        stopped = { isStopped },
        sendData = { channelId, body ->
            send(channelId, AaMessageType.SPECIFIC, encrypted = true, AaMediaId.DATA, body)
        },
        sendConfig = { channelId, data ->
            send(channelId, AaMessageType.SPECIFIC, encrypted = true, AaMediaId.CODEC_CONFIG, data)
        },
    )

    private val audioSender = AaAudioSender(
        table = channelTable,
        sendPayload = { channelId, messageType, encrypted, payload ->
            sendPayload(channelId, messageType, encrypted, payload)
        },
        log = { level, text -> log(level, text) },
    )

    internal val watchdog = AaWatchdog(
        sendPings = sendPings,
        running = { !isStopped },
        onPing = {
            send(
                AaChannel.CONTROL,
                AaMessageType.SPECIFIC,
                encrypted = true,
                AaControlId.PING_REQUEST,
                AaMessages.ping(System.nanoTime()),
            )
        },
        onSilent = { silent -> stop("Head unit silent for $silent ms") },
    )

    private val messages = AaMessageHandler(this)

    /** Touch geometry advertised by the head unit, in its own pixels. */
    val headUnitTouchWidth: Int get() = channelTable.headUnitTouchWidth

    val headUnitTouchHeight: Int get() = channelTable.headUnitTouchHeight

    /** The video config chosen for the projection stream. */
    val selectedVideoConfig: AaVideoConfig? get() = channelTable.selectedVideoConfig

    internal val isStopped: Boolean get() = synchronized(lifecycleLock) { stopped }

    /** Publishes a state only while the session is still live. */
    internal fun updateRunningState(newState: CarSessionState): Boolean = synchronized(lifecycleLock) {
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
    private fun fail(reason: String, cause: Throwable? = null, retryable: Boolean = false) {
        val changed = synchronized(lifecycleLock) {
            if (stopped) {
                false
            } else {
                stopped = true
                lastFailure = cause ?: AaProtocolException(reason)
                retryableFailure = retryable
                _state.value = CarSessionState.Failed(reason)
                true
            }
        }
        if (changed) log(CarLogLevel.Error, "Session failed: $reason")
        closeResources()
    }

    private fun fail(failure: AaLinkFailure) {
        fail(failure.reason, retryable = failure.retryable)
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
        watchdog.stop()
    }

    /** Fails the session if [stillValid] holds after [delayMs], for silent refusals. */
    internal fun scheduleFailure(
        delayMs: Long,
        reason: String,
        retryable: Boolean = false,
        stillValid: () -> Boolean,
    ) {
        val scope = sessionScope ?: return
        scope.launch {
            delay(delayMs)
            if (!stopped && stillValid()) fail(reason, retryable = retryable)
        }
    }

    /** Runs [block] on the session scope after [delayMs] (channel/sensor timers). */
    internal fun launchDelayed(delayMs: Long, block: () -> Unit) {
        val scope = sessionScope ?: return
        scope.launch {
            delay(delayMs)
            block()
        }
    }

    // -- outgoing media -----------------------------------------------------

    /** Queues an H.264 access unit produced by the video encoder. */
    fun offerVideoFrame(timestampMicros: Long, h264: ByteArray) {
        videoPump.offer(timestampMicros, h264)
    }

    /** SPS/PPS, sent as the video channel's CODEC_CONFIG message. */
    fun sendVideoCodecConfig(data: ByteArray) {
        videoPump.updateCodecConfig(data)
    }

    fun sendMediaAudio(pcm: ByteArray) = audioSender.sendMediaAudio(pcm)

    /** Sends a captured PCM chunk on the car's media-audio channel. */
    fun sendMediaAudioPcm(pcm: ByteArray, length: Int) {
        audioSender.sendMediaAudioPcm(pcm, length)
    }

    /**
     * Sends a 48 kHz mono short sound (connection chime) using whichever audio
     * stream the head unit offers, converting to that stream's PCM format.
     */
    fun sendSystemAudio(pcm: ByteArray): Boolean = audioSender.sendSystemAudio(pcm)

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

    // -- collaborators' views ------------------------------------------------

    internal fun deliverInput(event: AaInputEvent) {
        onInput(event)
    }

    internal fun deliverCarAudio(pcm: ByteArray) {
        onCarAudio(pcm)
    }

    internal fun triggerVideoRefresh() {
        onVideoRefresh()
    }

    internal fun getOrCreateTls(): AaTls =
        tls ?: AaTls.server(keyManager, trustManager).also { tls = it }

    internal fun notifyTlsEstablished(secure: AaTls) {
        onTlsEstablished(secure.peerCertificateFingerprint)
    }

    internal fun tlsHandshakeComplete(): Boolean = tls?.handshakeComplete == true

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
            // Each link starts from scratch: no partial messages or TLS state
            // from an earlier accessory may leak into this handshake.
            assembler.reset()
            handshakePolicy.reset()
            synchronized(resourceLock) { tls = null }
            if (!updateRunningState(CarSessionState.Handshaking("Waiting for the head unit"))) return
            scheduleFailure(
                handshakePolicy.timeoutMs,
                AaLinkFailure.PreHandshakeTimeout.reason,
                retryable = AaLinkFailure.PreHandshakeTimeout.retryable,
            ) { handshakePolicy.preHandshakeTimedOut() }

            while (!isStopped) {
                val frame = opened.readFrame() ?: break
                watchdog.markInbound()
                val secure = tls
                if (frame.header.encryption == AaEncryption.ENCRYPTED && secure == null) {
                    // Leftovers from an earlier accessory session can arrive
                    // before this head unit's handshake.
                    when (handshakePolicy.onEncryptedBeforeTls()) {
                        PreTlsEncryptedFrame.Skip -> {
                            if (handshakePolicy.staleEncryptedFrames == 1) {
                                log(CarLogLevel.Warn, "Ignoring encrypted frame received before the TLS handshake")
                            }
                            continue
                        }
                        PreTlsEncryptedFrame.Fail -> {
                            fail(AaLinkFailure.StaleEncryptedFrame)
                            return
                        }
                    }
                }
                val payload = when (frame.header.encryption) {
                    AaEncryption.PLAIN -> frame.payload
                    AaEncryption.ENCRYPTED -> secure!!.decrypt(frame.payload)
                }
                val message = assembler.append(frame.header, payload, frame.totalSize) ?: continue
                messages.handleMessage(message)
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

    // -- io -----------------------------------------------------------------

    internal fun send(
        channelId: Int,
        messageType: AaMessageType,
        encrypted: Boolean,
        messageId: Int,
        body: ByteArray,
        bodyLength: Int = body.size,
    ) {
        if (stopped || channelId < 0) return
        val payload = ByteArray(2 + bodyLength)
        payload[0] = (messageId ushr 8).toByte()
        payload[1] = messageId.toByte()
        body.copyInto(payload, 2, 0, bodyLength)
        sendPayload(channelId, messageType, encrypted, payload)
    }

    /** [payload] is a complete AA message: 2-byte message id, then the body. */
    internal fun sendPayload(
        channelId: Int,
        messageType: AaMessageType,
        encrypted: Boolean,
        payload: ByteArray,
    ) {
        if (stopped || channelId < 0) return
        // TLS records and frame writes must stay in one order: multiple
        // threads (reader replies, keepalive, media) can send concurrently.
        var failure: Throwable? = null
        synchronized(sendLock) {
            if (stopped) return
            val l = link ?: return
            val secure = tls
            try {
                val frames = AaFraming.encode(
                    channelId = channelId,
                    messageType = messageType,
                    encryption = if (encrypted) AaEncryption.ENCRYPTED else AaEncryption.PLAIN,
                    payload = payload,
                    encrypt = if (encrypted) ({ chunk -> secure!!.encrypt(chunk) }) else null,
                )
                val messageId = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                if (!isRoutineControl(messageId)) {
                    log(
                        CarLogLevel.Info,
                        "tx ch=$channelId id=0x${messageId.toString(16).padStart(4, '0')} len=${payload.size - 2}" +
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

    internal fun isRoutineControl(messageId: Int): Boolean =
        messageId == AaMediaId.DATA ||
            messageId == AaMediaId.ACK ||
            messageId == AaControlId.PING_REQUEST ||
            messageId == AaControlId.PING_RESPONSE

    internal fun log(level: CarLogLevel, text: String) {
        val line = CarLogLine(System.currentTimeMillis(), level, text)
        val snapshot = synchronized(logLock) {
            logRing.add(line)
            logRing.snapshot()
        }
        _log.value = snapshot
        runCatching { onLogLine(line) }
    }

    companion object {
        private const val LOG_CAPACITY = 200

        fun tcp(
            host: String,
            port: Int,
            keyManager: KeyManager,
            onInput: (AaInputEvent) -> Unit = {},
            onCarAudio: (ByteArray) -> Unit = {},
            onLogLine: (CarLogLine) -> Unit = {},
            phoneName: String = "Light Phone 3",
            certificateNote: String = "",
            trustManager: X509TrustManager = AaTls.trustAllManager(),
            onTlsEstablished: (String?) -> Unit = {},
            onVideoRefresh: () -> Unit = {},
        ): AaSession = AaSession(
            targetLabel = "$host:$port",
            linkFactory = { AaTransport.connect(host, port) },
            keyManager = keyManager,
            onInput = onInput,
            onCarAudio = onCarAudio,
            onLogLine = onLogLine,
            phoneName = phoneName,
            certificateNote = certificateNote,
            trustManager = trustManager,
            onTlsEstablished = onTlsEstablished,
            onVideoRefresh = onVideoRefresh,
        )

        fun usb(
            connection: LightUsbAccessoryConnection,
            keyManager: KeyManager,
            onInput: (AaInputEvent) -> Unit = {},
            onCarAudio: (ByteArray) -> Unit = {},
            onLogLine: (CarLogLine) -> Unit = {},
            phoneName: String = "Light Phone 3",
            certificateNote: String = "",
            onVideoRefresh: () -> Unit = {},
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
            onVideoRefresh = onVideoRefresh,
        )
    }
}
