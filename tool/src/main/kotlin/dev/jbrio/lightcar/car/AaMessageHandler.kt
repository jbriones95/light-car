package dev.jbrio.lightcar.car

/**
 * Decodes and routes incoming Android Auto messages: control negotiation
 * (version, TLS, auth, discovery, focus, ping, shutdown) and the input,
 * sensor and media channels. All calls arrive on the session's reader thread.
 */
internal class AaMessageHandler(private val session: AaSession) {
    private val table: AaChannelTable get() = session.channelTable

    fun handleMessage(message: AssembledMessage) {
        if (session.isStopped) return
        if (message.payload.size < 2) {
            session.log(CarLogLevel.Warn, "Ignoring a ${message.payload.size} byte message")
            return
        }
        val id = message.messageId()
        val body = message.body()
        val inputReport = id == AaInputId.INPUT_REPORT &&
            (table.channel(message.channelId)?.inputChannel != null ||
                message.channelId == table.inputChannelId)
        if (id != AaMediaId.DATA && id != AaMediaId.ACK && !inputReport && !session.isRoutineControl(id)) {
            session.log(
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
                session.log(
                    CarLogLevel.Info,
                    "Head unit protocol $major.$minor, answering $replyMajor.$replyMinor",
                )
                session.handshakePolicy.onVersionRequest()
                session.send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = false,
                    AaControlId.VERSION_RESPONSE,
                    AaMessages.versionResponse(replyMajor, replyMinor),
                )
                session.scheduleFailure(
                    AaTimeouts.TLS_HANDSHAKE_MS,
                    "TLS handshake did not complete (head unit rejected our certificate?)",
                ) { !session.tlsHandshakeComplete() }
            }

            AaControlId.SSL_HANDSHAKE -> {
                val secure = session.getOrCreateTls()
                val reply = secure.handshakeStep(body)
                session.log(
                    CarLogLevel.Info,
                    "TLS rx ${body.size} B -> tx ${reply.size} B (done=${secure.handshakeComplete})",
                )
                if (reply.isNotEmpty()) {
                    session.send(
                        AaChannel.CONTROL,
                        AaMessageType.SPECIFIC,
                        encrypted = false,
                        AaControlId.SSL_HANDSHAKE,
                        reply,
                    )
                }
                if (secure.handshakeComplete) {
                    session.log(
                        CarLogLevel.Info,
                        "TLS up: ${secure.protocol} ${secure.cipherSuite}; head unit cert: " +
                            (secure.peerCertificate ?: "none"),
                    )
                    session.log(
                        CarLogLevel.Info,
                        "Head unit certificate SHA-256: ${secure.peerCertificateFingerprint ?: "none"}",
                    )
                    session.notifyTlsEstablished(secure)
                    session.updateRunningState(CarSessionState.Handshaking("TLS established, authenticating"))
                    session.scheduleFailure(
                        AaTimeouts.AUTH_AFTER_TLS_MS,
                        "No AUTH_COMPLETE after TLS (head unit may have rejected the certificate)",
                    ) { session.state.value is CarSessionState.Handshaking }
                }
            }

            AaControlId.AUTH_COMPLETE -> {
                val status = AaMessages.parseAuthResponse(body)
                session.log(CarLogLevel.Info, "AUTH_COMPLETE status=$status")
                if (status != 0) {
                    throw AaProtocolException(authFailure(status))
                }
                check(session.tlsHandshakeComplete()) { "Auth complete before the TLS handshake" }
                session.log(CarLogLevel.Info, "Authenticated")
                session.updateRunningState(CarSessionState.Discovering)
                session.send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaControlId.SERVICE_DISCOVERY_REQUEST,
                    AaMessages.serviceDiscoveryRequest(session.phoneName, "Light Car"),
                )
                session.scheduleFailure(AaTimeouts.SERVICE_DISCOVERY_MS, "No service discovery response from the head unit") {
                    session.state.value is CarSessionState.Discovering
                }
            }

            AaControlId.SERVICE_DISCOVERY_RESPONSE -> {
                val serviceDiscovery = AaMessages.parseServiceDiscoveryResponse(body)
                session.watchdog.configure(serviceDiscovery.pingIntervalMs, serviceDiscovery.pingTimeoutMs)
                session.log(
                    CarLogLevel.Info,
                    "Head unit: ${serviceDiscovery.headUnitManufacturer} ${serviceDiscovery.headUnitModel}" +
                        " [${serviceDiscovery.displayName}] (${serviceDiscovery.channels.size} channels)",
                )
                session.log(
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
                session.log(
                    CarLogLevel.Info,
                    "Ping interval ${serviceDiscovery.pingIntervalMs} ms, timeout ${serviceDiscovery.pingTimeoutMs} ms",
                )
                serviceDiscovery.channels.firstOrNull { it.inputChannel != null }?.inputChannel?.let { input ->
                    session.log(
                        CarLogLevel.Info,
                        "Input touchscreen ${input.touchScreenWidth}x${input.touchScreenHeight}, " +
                            "${input.supportedKeycodes.size} keys",
                    )
                }
                table.openChannels(serviceDiscovery)
                session.watchdog.start()
            }

            AaControlId.PING_REQUEST -> {
                session.watchdog.onPingRequest()
                val timestamp = AaMessages.parsePing(body)
                // Everything after authentication is encrypted; AARE always
                // sends control replies through its encrypting send path.
                session.send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = session.tlsHandshakeComplete(),
                    AaControlId.PING_RESPONSE,
                    AaMessages.ping(timestamp),
                )
            }

            AaControlId.PING_RESPONSE -> session.watchdog.onPingResponse()

            AaControlId.SHUTDOWN_REQUEST -> {
                val reason = AaMessages.parseShutdownRequest(body)
                session.log(CarLogLevel.Info, "Head unit requested shutdown (reason $reason)")
                session.send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaControlId.SHUTDOWN_RESPONSE,
                    AaMessages.shutdownResponse(),
                )
                session.stop("Head unit shut the session down")
            }

            AaControlId.AUDIO_FOCUS_REQUEST -> {
                val type = AaMessages.parseAudioFocusRequest(body)
                val response = if (type == AaEnums.AUDIO_FOCUS_RELEASE) {
                    AaEnums.AUDIO_STATE_LOSS
                } else {
                    AaEnums.AUDIO_STATE_GAIN
                }
                session.send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaControlId.AUDIO_FOCUS_RESPONSE,
                    AaMessages.audioFocusNotification(response),
                )
            }

            AaControlId.AUDIO_FOCUS_RESPONSE -> {
                session.log(
                    CarLogLevel.Info,
                    "Audio focus state ${AaMessages.parseAudioFocusNotification(body)}",
                )
            }

            AaControlId.NAVIGATION_FOCUS_REQUEST -> {
                session.send(
                    AaChannel.CONTROL,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaControlId.NAVIGATION_FOCUS_RESPONSE,
                    AaMessages.navigationFocusResponse(2),
                )
            }

            AaControlId.NAVIGATION_FOCUS_RESPONSE -> Unit

            AaControlId.VOICE_SESSION_REQUEST -> {
                // The protocol has no voice-session response; Light Car has no
                // voice assistant to launch, so the request is ignored on purpose.
                session.log(CarLogLevel.Info, "Voice session request ignored (no voice assistant)")
            }

            else -> session.log(CarLogLevel.Warn, "Unhandled control message 0x${id.toString(16)}")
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
            table.onChannelOpenResponse(channelId, body)
            return
        }
        val descriptor = table.channel(channelId)
        when {
            descriptor?.inputChannel != null || channelId == table.inputChannelId ->
                handleInputChannel(channelId, id, body)

            descriptor?.sensorTypes?.isNotEmpty() == true || channelId == table.sensorChannelId ->
                handleSensorChannel(channelId, id, body)

            else -> handleMediaChannel(channelId, id, body)
        }
    }

    private fun handleInputChannel(channelId: Int, id: Int, body: ByteArray) {
        when (id) {
            // All these message ids are shared across channel types (0x8001 is
            // also media START and sensor REQUEST), so route by channel first.
            // Input reports are not written to the connection log: touch
            // coordinates and steering-wheel presses are user input, not
            // connection diagnostics. Debug builds log touch actions to
            // logcat from the controller instead.
            AaInputId.INPUT_REPORT -> session.deliverInput(AaMessages.parseInputEvent(body))
            AaInputId.KEY_BINDING_RESPONSE -> Unit
            else -> session.log(
                CarLogLevel.Warn,
                "Unhandled input channel $channelId message 0x${id.toString(16)}",
            )
        }
    }

    private fun handleSensorChannel(channelId: Int, id: Int, body: ByteArray) {
        when (id) {
            AaSensorId.RESPONSE, AaSensorId.ERROR -> table.sensorAnswered()
            AaSensorId.BATCH -> Unit
            else -> session.log(
                CarLogLevel.Warn,
                "Unhandled sensor channel $channelId message 0x${id.toString(16)}",
            )
        }
    }

    private fun handleMediaChannel(channelId: Int, id: Int, body: ByteArray) {
        when (id) {
            AaMediaId.CONFIG -> table.onMediaConfig(channelId, body)

            AaMediaId.ACK -> {
                val ack = AaMessages.parseMediaAck(body)
                synchronized(table.mediaLock) {
                    table.mediaChannels[channelId]?.let {
                        it.unacked = (it.unacked - ack.count).coerceAtLeast(0)
                    }
                }
                session.videoPump.pump()
            }

            AaMediaId.VIDEO_FOCUS_REQUEST -> {
                val request = AaMessages.parseVideoFocusRequest(body)
                val projected = request.focusMode == AaEnums.FOCUS_PROJECTED ||
                    request.focusMode == AaEnums.FOCUS_PROJECTED_NO_INPUT
                val reply = if (projected) request.focusMode else AaEnums.FOCUS_NATIVE
                session.log(
                    CarLogLevel.Info,
                    "Video focus request -> ${if (projected) "projected" else "native"}",
                )
                session.send(
                    channelId,
                    AaMessageType.SPECIFIC,
                    encrypted = true,
                    AaMediaId.VIDEO_FOCUS_NOTIFICATION,
                    AaMessages.videoFocusNotification(reply),
                )
                synchronized(table.mediaLock) {
                    table.mediaChannels[channelId]?.focused = projected
                }
                if (projected && channelId == table.videoChannel?.id) {
                    runCatching { session.triggerVideoRefresh() }
                }
                session.videoPump.pump()
            }

            AaMediaId.VIDEO_FOCUS_NOTIFICATION -> {
                val focus = AaMessages.parseVideoFocusNotification(body)
                val projected = focus == AaEnums.FOCUS_PROJECTED ||
                    focus == AaEnums.FOCUS_PROJECTED_NO_INPUT
                synchronized(table.mediaLock) {
                    table.mediaChannels[channelId]?.focused = projected
                }
                session.log(
                    CarLogLevel.Info,
                    "Video focus: ${if (projected) "projected" else "native ($focus)"}",
                )
                if (projected && channelId == table.videoChannel?.id) {
                    runCatching { session.triggerVideoRefresh() }
                }
                session.videoPump.pump()
            }

            AaMediaId.START -> {
                // Older head units send START as an indication after setup.
                session.log(CarLogLevel.Info, "Head unit sent START on channel $channelId (legacy flow)")
                synchronized(table.mediaLock) {
                    table.mediaChannels[channelId]?.let {
                        it.started = true
                        it.focused = true
                    }
                }
                if (channelId == table.videoChannel?.id) {
                    session.updateRunningState(CarSessionState.Projecting(0, table.headUnitLabel()))
                    runCatching { session.triggerVideoRefresh() }
                }
                session.videoPump.pump()
            }

            AaMediaId.STOP -> {
                synchronized(table.mediaLock) {
                    table.mediaChannels[channelId]?.started = false
                }
                session.log(CarLogLevel.Warn, "Channel $channelId stopped")
            }

            AaMediaId.DATA -> {
                if (body.size > 8) session.deliverCarAudio(body.copyOfRange(8, body.size))
            }

            else -> session.log(
                CarLogLevel.Warn,
                "Unhandled media channel $channelId message 0x${id.toString(16)}",
            )
        }
    }
}
