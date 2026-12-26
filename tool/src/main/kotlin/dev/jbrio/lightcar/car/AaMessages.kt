package dev.jbrio.lightcar.car

object AaMessages {

    // -- control channel ----------------------------------------------------

    /** 4 byte big-endian major/minor version request from the head unit. */
    fun parseVersionRequest(body: ByteArray): Pair<Int, Int> {
        if (body.size < 4) return 0 to 0
        val major = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        val minor = ((body[2].toInt() and 0xFF) shl 8) or (body[3].toInt() and 0xFF)
        return major to minor
    }

    /**
     * The version the phone answers a head unit asking for [major].[minor]
     * with (AARE `versionReply`): head units up to 1.7 get 1.7, newer ones 6.2.
     */
    fun versionReply(major: Int, minor: Int): Pair<Int, Int> =
        if (major < 1 || (major == 1 && minor <= 7)) 1 to 7 else 6 to 2

    /** 6 byte big-endian major/minor/status version response. */
    fun versionResponse(major: Int, minor: Int, status: Int = 0): ByteArray = byteArrayOf(
        ((major ushr 8) and 0xFF).toByte(), (major and 0xFF).toByte(),
        ((minor ushr 8) and 0xFF).toByte(), (minor and 0xFF).toByte(),
        ((status ushr 8) and 0xFF).toByte(), (status and 0xFF).toByte(),
    )

    /** ServiceDiscoveryRequest: label_text = 4, device_name = 5. */
    fun serviceDiscoveryRequest(deviceName: String, labelText: String): ByteArray =
        ProtoWriter().apply {
            string(4, labelText)
            string(5, deviceName)
        }.toByteArray()

    fun parseServiceDiscoveryResponse(body: ByteArray): AaServiceDiscovery {
        var channels = emptyList<AaHeadUnitChannel>()
        var make = ""
        var model = ""
        var year = ""
        var driverPosition = AaEnums.DRIVER_LEFT
        var headUnitMake = ""
        var headUnitModel = ""
        var swVersion = ""
        var displayName = ""
        var pingInterval = 1_000
        var pingTimeout = 0

        val reader = ProtoReader(body)
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> channels = channels + parseChannelDescriptor(reader.readMessage(tag))
                2 -> make = reader.readString()
                3 -> model = reader.readString()
                4 -> year = reader.readString()
                6 -> driverPosition = reader.readInt32()
                7 -> headUnitMake = reader.readString()
                8 -> headUnitModel = reader.readString()
                10 -> swVersion = reader.readString()
                14 -> displayName = reader.readString()
                16 -> {
                    val connection = reader.readMessage(tag)
                    while (connection.hasNext()) {
                        val connectionTag = connection.readTag()
                        if (connection.fieldNumber(connectionTag) == 1) {
                            val ping = connection.readMessage(connectionTag)
                            while (ping.hasNext()) {
                                val pingTag = ping.readTag()
                                when (ping.fieldNumber(pingTag)) {
                                    1 -> pingTimeout = ping.readUInt32()
                                    2 -> pingInterval = ping.readUInt32()
                                    else -> ping.skipField(pingTag)
                                }
                            }
                        } else {
                            connection.skipField(connectionTag)
                        }
                    }
                }

                17 -> {
                    val info = reader.readMessage(tag)
                    while (info.hasNext()) {
                        val infoTag = info.readTag()
                        when (info.fieldNumber(infoTag)) {
                            1 -> make = info.readString()
                            2 -> model = info.readString()
                            5 -> headUnitMake = info.readString()
                            6 -> headUnitModel = info.readString()
                            8 -> swVersion = info.readString()
                            else -> info.skipField(infoTag)
                        }
                    }
                }

                else -> reader.skipField(tag)
            }
        }
        return AaServiceDiscovery(
            channels = channels,
            headUnitName = headUnitModel.ifEmpty { model },
            carModel = model,
            carYear = year,
            driverPosition = driverPosition,
            headUnitManufacturer = headUnitMake.ifEmpty { make },
            headUnitModel = headUnitModel,
            softwareVersion = swVersion,
            displayName = displayName,
            pingIntervalMs = pingInterval,
            pingTimeoutMs = pingTimeout,
        )
    }

    private fun parseChannelDescriptor(reader: ProtoReader): AaHeadUnitChannel {
        var channelId = 0
        var av: AaAvChannel? = null
        var input: AaInputChannel? = null
        var avInput: AaAvInputChannel? = null
        var sensors = emptyList<Int>()
        var bluetoothAddress: String? = null
        var navigation = false

        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> channelId = reader.readUInt32()
                2 -> sensors = parseSensorChannel(reader.readMessage(tag))
                3 -> av = parseAvChannel(reader.readMessage(tag))
                4 -> input = parseInputChannel(reader.readMessage(tag))
                5 -> avInput = parseAvInputChannel(reader.readMessage(tag))
                6 -> bluetoothAddress = parseBluetoothChannel(reader.readMessage(tag))
                8 -> {
                    navigation = true
                    reader.skipField(tag)
                }

                else -> reader.skipField(tag)
            }
        }
        return AaHeadUnitChannel(channelId, av, input, avInput, sensors, bluetoothAddress, navigation)
    }

    private fun parseAvChannel(reader: ProtoReader): AaAvChannel {
        var codecType = 0
        var audioType = 0
        var audioConfigs = emptyList<AaAudioConfig>()
        var videoConfigs = emptyList<AaVideoConfig>()
        var availableWhileInCall = false
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> codecType = reader.readInt32()
                2 -> audioType = reader.readInt32()
                3 -> audioConfigs = audioConfigs + parseAudioConfig(reader.readMessage(tag))
                4 -> videoConfigs = videoConfigs + parseVideoConfig(reader.readMessage(tag))
                5 -> availableWhileInCall = reader.readBool()
                else -> reader.skipField(tag)
            }
        }
        return AaAvChannel(codecType, audioType, audioConfigs, videoConfigs, availableWhileInCall)
    }

    private fun parseAudioConfig(reader: ProtoReader): AaAudioConfig {
        var sampleRate = 0
        var bitDepth = 0
        var channels = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> sampleRate = reader.readUInt32()
                2 -> bitDepth = reader.readUInt32()
                3 -> channels = reader.readUInt32()
                else -> reader.skipField(tag)
            }
        }
        return AaAudioConfig(sampleRate, bitDepth, channels)
    }

    private fun parseVideoConfig(reader: ProtoReader): AaVideoConfig {
        var resolution = 0
        var fps = 0
        var marginWidth = 0
        var marginHeight = 0
        var dpi = 0
        var depth = 0
        var codecType = 0
        var pixelAspect = 0
        var uiMargins: AaInsets? = null
        var contentInsets: AaInsets? = null
        var stableContentInsets: AaInsets? = null
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> resolution = reader.readUInt32()
                2 -> fps = reader.readUInt32()
                3 -> marginWidth = reader.readUInt32()
                4 -> marginHeight = reader.readUInt32()
                5 -> dpi = reader.readUInt32()
                6 -> depth = reader.readUInt32()
                8 -> pixelAspect = reader.readUInt32()
                10 -> codecType = reader.readInt32()
                11 -> {
                    val ui = reader.readMessage(tag)
                    while (ui.hasNext()) {
                        val uiTag = ui.readTag()
                        when (ui.fieldNumber(uiTag)) {
                            1 -> uiMargins = parseInsets(ui.readMessage(uiTag))
                            2 -> contentInsets = parseInsets(ui.readMessage(uiTag))
                            3 -> stableContentInsets = parseInsets(ui.readMessage(uiTag))
                            else -> ui.skipField(uiTag)
                        }
                    }
                }

                else -> reader.skipField(tag)
            }
        }
        return AaVideoConfig(
            resolution = resolution,
            fps = fps,
            marginWidth = marginWidth,
            marginHeight = marginHeight,
            dpi = dpi,
            additionalDepth = depth,
            codecType = codecType,
            pixelAspectRatioE4 = pixelAspect,
            uiMargins = uiMargins,
            contentInsets = contentInsets,
            stableContentInsets = stableContentInsets,
        )
    }

    private fun parseInsets(reader: ProtoReader): AaInsets {
        var top = 0
        var bottom = 0
        var left = 0
        var right = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> top = reader.readUInt32()
                2 -> bottom = reader.readUInt32()
                3 -> left = reader.readUInt32()
                4 -> right = reader.readUInt32()
                else -> reader.skipField(tag)
            }
        }
        return AaInsets(left = left, top = top, right = right, bottom = bottom)
    }

    /** Physical size of a VideoCodecResolutionType enum. */
    fun videoResolutionSize(resolution: Int): Pair<Int, Int> = when (resolution) {
        1 -> 800 to 480
        2 -> 1280 to 720
        3 -> 1920 to 1080
        4 -> 2560 to 1440
        5 -> 3840 to 2160
        6 -> 720 to 1280
        7 -> 1080 to 1920
        8 -> 1440 to 2560
        9 -> 2160 to 3840
        else -> 1280 to 720
    }

    /**
     * Picks the head unit's audio configuration for a stream. A preferred
     * index wins; otherwise media uses 48 kHz stereo and everything else 16 kHz
     * mono (AARE chooseConfig for protocol 1.5 head units).
     */
    fun chooseAudioIndex(
        audioType: Int,
        configs: List<AaAudioConfig>,
        preferred: List<Int>,
    ): Int {
        preferred.firstOrNull { it in configs.indices }?.let { return it }
        if (configs.isEmpty()) return 0
        fun find(rate: Int, stereo: Boolean) = configs.indexOfFirst {
            it.sampleRate == rate && (it.channelCount == 2) == stereo
        }
        val wanted = if (audioType == AaEnums.AUDIO_MEDIA) {
            find(48_000, stereo = true)
        } else {
            find(16_000, stereo = false).takeIf { it >= 0 } ?: find(48_000, stereo = false)
        }
        return wanted.takeIf { it >= 0 } ?: 0
    }

    /**
     * Picks which of the head unit's video configurations to start, mirroring
     * AARE's chooseVideo: prefer the head unit's configuration indices, an
     * H.264 config, the screen's orientation, and the largest visible short
     * side that still fits [maxHeight].
     */
    fun chooseVideoIndex(
        configs: List<AaVideoConfig>,
        preferred: List<Int>,
        maxHeight: Int = 720,
    ): Int {
        if (configs.isEmpty()) return 0
        val preferredValid = preferred.filter { it in configs.indices }.distinct()
        var candidates = preferredValid.ifEmpty { configs.indices.toList() }
        // H.264 Baseline is what Light Car encodes; a missing codec means H.264.
        val h264 = candidates.filter {
            val codec = configs[it].codecType
            codec == 0 || codec == AaEnums.CODEC_VIDEO_H264_BP
        }
        if (h264.isNotEmpty()) candidates = h264
        val portrait = configs[candidates.first()].let { it.height > it.width }
        candidates.filter { (configs[it].height > configs[it].width) == portrait }
            .takeIf { it.isNotEmpty() }
            ?.let { candidates = it }

        fun score(index: Int): Long {
            val layout = ProjectionLayout.of(configs[index])
            val short = minOf(layout.visibleWidth, layout.visibleHeight)
            val long = maxOf(layout.visibleWidth, layout.visibleHeight)
            val fits = short <= maxHeight
            return (if (fits) 1_000_000_000L else 0L) +
                (if (fits) short else -short) * 100_000L + long * 10L
        }
        return candidates.maxByOrNull(::score) ?: 0
    }

    private fun parseInputChannel(reader: ProtoReader): AaInputChannel {
        var keycodes = emptyList<Int>()
        var width = 0
        var height = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> keycodes = keycodes + readRepeatedUInt32(reader, tag)
                2 -> {
                    val touch = reader.readMessage(tag)
                    while (touch.hasNext()) {
                        val touchTag = touch.readTag()
                        when (touch.fieldNumber(touchTag)) {
                            1 -> width = touch.readUInt32()
                            2 -> height = touch.readUInt32()
                            else -> touch.skipField(touchTag)
                        }
                    }
                }

                else -> reader.skipField(tag)
            }
        }
        return AaInputChannel(keycodes, width, height)
    }

    private fun parseAvInputChannel(reader: ProtoReader): AaAvInputChannel {
        var codecType = 0
        var audioConfig: AaAudioConfig? = null
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> codecType = reader.readInt32()
                2 -> audioConfig = parseAudioConfig(reader.readMessage(tag))
                else -> reader.skipField(tag)
            }
        }
        return AaAvInputChannel(codecType, audioConfig)
    }

    private fun parseSensorChannel(reader: ProtoReader): List<Int> {
        val types = mutableListOf<Int>()
        while (reader.hasNext()) {
            val tag = reader.readTag()
            if (reader.fieldNumber(tag) == 1) {
                val sensor = reader.readMessage(tag)
                while (sensor.hasNext()) {
                    val sensorTag = sensor.readTag()
                    if (sensor.fieldNumber(sensorTag) == 1) {
                        types += sensor.readUInt32()
                    } else {
                        sensor.skipField(sensorTag)
                    }
                }
            } else {
                reader.skipField(tag)
            }
        }
        return types
    }

    private fun parseBluetoothChannel(reader: ProtoReader): String? {
        var address: String? = null
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> address = reader.readString()
                else -> reader.skipField(tag)
            }
        }
        return address
    }

    /** Handles both packed (proto3 default) and unpacked repeated uint32. */
    private fun readRepeatedUInt32(reader: ProtoReader, tag: Int): List<Int> {
        if (reader.wireType(tag) == ProtoWriter.WIRE_LENGTH_DELIMITED) {
            val packed = ProtoReader(reader.readBytes())
            val values = mutableListOf<Int>()
            while (packed.hasNext()) values += packed.readUInt32()
            return values
        }
        return listOf(reader.readUInt32())
    }

    // -- per-channel control messages ---------------------------------------

    /**
     * ChannelOpenRequest. The priority is always written, even when 0, as the
     * phone side does (proto2 presence): some head units ignore an open request
     * that omits it.
     */
    fun channelOpenRequest(channelId: Int, priority: Int): ByteArray =
        ProtoWriter().apply {
            sint32(1, priority)
            int32(2, channelId)
        }.toByteArray()

    /** A response with no status means SUCCESS (proto3 head units omit the 0). */
    fun parseChannelOpenResponse(body: ByteArray): Int {
        val reader = ProtoReader(body)
        var status = AaEnums.STATUS_SUCCESS
        while (reader.hasNext()) {
            val tag = reader.readTag()
            if (reader.fieldNumber(tag) == 1) status = reader.readInt32() else reader.skipField(tag)
        }
        return status
    }

    fun mediaSetup(codecType: Int): ByteArray =
        ProtoWriter().apply { int32(1, codecType) }.toByteArray()

    fun parseMediaConfig(body: ByteArray): AaMediaConfig {
        val reader = ProtoReader(body)
        var status = 0
        var maxUnacked = 1
        var indices = emptyList<Int>()
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> status = reader.readInt32()
                2 -> maxUnacked = reader.readUInt32()
                3 -> indices = indices + readRepeatedUInt32(reader, tag)
                else -> reader.skipField(tag)
            }
        }
        return AaMediaConfig(status, maxUnacked.coerceAtLeast(1), indices)
    }

    fun mediaStart(sessionId: Int, configurationIndex: Int): ByteArray =
        ProtoWriter().apply {
            int32(1, sessionId)
            uint32(2, configurationIndex)
        }.toByteArray()

    fun mediaAck(sessionId: Int, count: Int): ByteArray =
        ProtoWriter().apply {
            int32(1, sessionId)
            if (count != 0) uint32(2, count)
        }.toByteArray()

    fun microphoneRequest(open: Boolean, maxUnacked: Int = 2): ByteArray =
        ProtoWriter().apply {
            bool(1, open)
            if (open) {
                bool(2, false)
                bool(3, false)
                int32(4, maxUnacked)
            }
        }.toByteArray()

    fun parseMicrophoneResponse(body: ByteArray): Pair<Int, Int> {
        val reader = ProtoReader(body)
        var status = 0
        var session = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> status = reader.readInt32()
                2 -> session = reader.readInt32()
                else -> reader.skipField(tag)
            }
        }
        return status to session
    }

    fun parseMediaAck(body: ByteArray): AaMediaAck {
        val reader = ProtoReader(body)
        var sessionId = 0
        var ack = 0
        var timestampCount = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> sessionId = reader.readInt32()
                2 -> ack = reader.readUInt32()
                3 -> {
                    if (reader.wireType(tag) == ProtoWriter.WIRE_LENGTH_DELIMITED) {
                        val packed = ProtoReader(reader.readBytes())
                        while (packed.hasNext()) {
                            packed.readVarint()
                            timestampCount++
                        }
                    } else {
                        reader.readVarint()
                        timestampCount++
                    }
                }

                else -> reader.skipField(tag)
            }
        }
        val count = when {
            timestampCount > 0 -> timestampCount
            ack > 0 -> ack
            else -> 1
        }
        return AaMediaAck(sessionId, count)
    }

    fun videoFocusRequest(mode: Int, reason: Int = 0): ByteArray =
        ProtoWriter().apply {
            if (mode != 0) int32(2, mode)
            if (reason != 0) int32(3, reason)
        }.toByteArray()

    fun parseVideoFocusRequest(body: ByteArray): AaVideoFocusRequest {
        val reader = ProtoReader(body)
        var index = 0
        var mode = 0
        var reason = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> index = reader.readInt32()
                2 -> mode = reader.readInt32()
                3 -> reason = reader.readInt32()
                else -> reader.skipField(tag)
            }
        }
        return AaVideoFocusRequest(index, mode, reason)
    }

    fun videoFocusNotification(focus: Int, unsolicited: Boolean = false): ByteArray =
        ProtoWriter().apply {
            if (focus != 0) int32(1, focus)
            if (unsolicited) bool(2, true)
        }.toByteArray()

    fun parseVideoFocusNotification(body: ByteArray): Int = singleIntField(body)

    fun audioFocusRequest(type: Int): ByteArray =
        ProtoWriter().apply { if (type != 0) int32(1, type) }.toByteArray()

    fun parseAudioFocusRequest(body: ByteArray): Int = singleIntField(body)

    fun audioFocusNotification(state: Int, unsolicited: Boolean = false): ByteArray =
        ProtoWriter().apply {
            if (state != 0) int32(1, state)
            if (unsolicited) bool(2, true)
        }.toByteArray()

    fun parseAudioFocusNotification(body: ByteArray): Int = singleIntField(body)

    fun ping(timestamp: Long): ByteArray =
        ProtoWriter().apply { if (timestamp != 0L) int64(1, timestamp) }.toByteArray()

    fun parsePing(body: ByteArray): Long {
        val reader = ProtoReader(body)
        var timestamp = 0L
        while (reader.hasNext()) {
            val tag = reader.readTag()
            if (reader.fieldNumber(tag) == 1) timestamp = reader.readInt64() else reader.skipField(tag)
        }
        return timestamp
    }

    fun shutdownRequest(reason: Int): ByteArray =
        ProtoWriter().apply { if (reason != 0) int32(1, reason) }.toByteArray()

    fun parseShutdownRequest(body: ByteArray): Int = singleIntField(body)

    fun shutdownResponse(): ByteArray = ByteArray(0)

    /** AuthResponse.status: 0 accepted, -3 failure, -23 not yet valid, -24 expired. */
    fun authResponse(status: Int): ByteArray =
        ProtoWriter().apply { int32(1, status) }.toByteArray()

    fun parseAuthResponse(body: ByteArray): Int = singleIntField(body)

    fun navigationFocusResponse(type: Int): ByteArray =
        ProtoWriter().apply { if (type != 0) uint32(1, type) }.toByteArray()

    private fun singleIntField(body: ByteArray): Int {
        val reader = ProtoReader(body)
        var value = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            if (reader.fieldNumber(tag) == 1) value = reader.readInt32() else reader.skipField(tag)
        }
        return value
    }


    // -- input (implemented in AaInputMessages) ------------------------------

    /** KeyBindingRequest { repeated int32 keycodes = 1 [packed = true] }. */
    fun keyBindingRequest(keycodes: List<Int>): ByteArray = AaInputMessages.keyBindingRequest(keycodes)

    fun parseInputEvent(body: ByteArray): AaInputEvent = AaInputMessages.parseInputEvent(body)

    // -- sensor (implemented in AaSensorMessages) ----------------------------

    /** SensorRequest { type = 1, min_update_period = 2 } (car -> phone sensor stream). */
    fun sensorRequest(type: Int, minUpdatePeriod: Long): ByteArray =
        AaSensorMessages.sensorRequest(type, minUpdatePeriod)

    fun parseSensorStartRequest(body: ByteArray): Pair<Int, Long> =
        AaSensorMessages.parseSensorStartRequest(body)

    fun sensorStartResponse(status: Int): ByteArray = AaSensorMessages.sensorStartResponse(status)

    /** GPS sensor event. lat/lon are int32 microdegrees, as in AASDK schema. */
    fun sensorGpsEvent(
        timestampMicros: Long,
        latitudeDegrees: Double,
        longitudeDegrees: Double,
        accuracyMeters: Int,
        speedMps: Int,
        bearingDegrees: Int,
    ): ByteArray = AaSensorMessages.sensorGpsEvent(
        timestampMicros,
        latitudeDegrees,
        longitudeDegrees,
        accuracyMeters,
        speedMps,
        bearingDegrees,
    )

    fun sensorNightModeEvent(isNight: Boolean): ByteArray = AaSensorMessages.sensorNightModeEvent(isNight)

    fun sensorDrivingStatusEvent(status: Int): ByteArray = AaSensorMessages.sensorDrivingStatusEvent(status)
}
