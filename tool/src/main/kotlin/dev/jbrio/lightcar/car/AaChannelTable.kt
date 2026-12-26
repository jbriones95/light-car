package dev.jbrio.lightcar.car

import java.util.concurrent.ConcurrentHashMap

/**
 * Service-discovery channels, media channel state and the channel setup
 * handshake (open, config, start). Locking: [mediaLock] guards [mediaChannels],
 * [videoChannel]'s mutable fields, the video ACK counters and converter
 * channel selection; [channels] is a concurrent map because the audio thread
 * resolves channels while setup is still populating it.
 */
internal class AaChannelTable(private val session: AaSession) {

    class MediaChannel(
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

    var discovery: AaServiceDiscovery? = null

    /**
     * Channel descriptors from service discovery, read by the reader, audio
     * and control threads; entries are added on the reader thread in
     * [openChannels] and never change after.
     */
    val channels = ConcurrentHashMap<Int, AaHeadUnitChannel>()

    val mediaLock = Any()
    val mediaChannels = mutableMapOf<Int, MediaChannel>()

    @Volatile
    var videoChannel: MediaChannel? = null

    @Volatile
    var mediaAudioChannelId = -1
        private set

    @Volatile
    var mediaAudioConfig: AaAudioConfig? = null
        private set

    @Volatile
    var inputChannelId = -1
        private set

    @Volatile
    var sensorChannelId = -1
        private set

    /** Touch geometry advertised by the head unit, in its own pixels. */
    @Volatile
    var headUnitTouchWidth = 0
        private set

    @Volatile
    var headUnitTouchHeight = 0
        private set

    /** The video config chosen for the projection stream. */
    @Volatile
    var selectedVideoConfig: AaVideoConfig? = null
        private set

    private val sensorLock = Any()
    private val sensorQueue = ArrayDeque<Int>()
    private var sensorPending: Int? = null
    private val startedSensors = mutableSetOf<Int>()
    private val openedChannels = mutableSetOf<Int>()
    private var channelsToOpen = 0

    fun channel(channelId: Int): AaHeadUnitChannel? = channels[channelId]

    /** The first audio stream of [audioType] that has no video configs. */
    fun audioChannel(audioType: Int): Int? =
        channels.values.firstOrNull {
            it.avChannel?.audioType == audioType && it.avChannel.videoConfigs.isEmpty()
        }?.channelId

    /** Resolves the media-audio channel once and caches it for the audio thread. */
    fun ensureMediaAudioChannel(): Int? {
        val current = mediaAudioChannelId
        if (current >= 0) return current
        val resolved = audioChannel(AaEnums.AUDIO_MEDIA) ?: return null
        mediaAudioChannelId = resolved
        return resolved
    }

    fun headUnitLabel(): String {
        val d = discovery ?: return "Android Auto"
        return listOf(d.headUnitManufacturer, d.headUnitModel)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { d.displayName.ifBlank { "Android Auto" } }
    }

    fun openChannels(serviceDiscovery: AaServiceDiscovery) {
        discovery = serviceDiscovery
        serviceDiscovery.channels.forEach { channels[it.channelId] = it }
        val toOpen = mutableListOf<Int>()

        serviceDiscovery.channels.forEach { channel ->
            val av = channel.avChannel
            when {
                av != null && av.videoConfigs.isNotEmpty() && videoChannel == null -> {
                    val media = MediaChannel(channel.channelId, video = true, videoConfigs = av.videoConfigs)
                    synchronized(mediaLock) {
                        videoChannel = media
                        mediaChannels[channel.channelId] = media
                    }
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
                    if (av.audioType == AaEnums.AUDIO_MEDIA) mediaAudioChannelId = channel.channelId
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
            session.updateRunningState(CarSessionState.Connected("No supported channels on this head unit"))
            session.log(CarLogLevel.Warn, "The head unit did not advertise media, input or sensor channels")
            return
        }

        session.updateRunningState(CarSessionState.ConnectingChannels(0, toOpen.size))
        toOpen.forEach { channelId ->
            session.send(
                channelId,
                AaMessageType.CONTROL,
                encrypted = true,
                AaControlId.CHANNEL_OPEN_REQUEST,
                AaMessages.channelOpenRequest(channelId, 0),
            )
        }
    }

    fun onChannelOpenResponse(channelId: Int, body: ByteArray) {
        val status = AaMessages.parseChannelOpenResponse(body)
        if (status != AaEnums.STATUS_SUCCESS) {
            val name = when (status) {
                -4 -> "INVALID_SERVICE"
                -5 -> "INVALID_CHANNEL"
                -6 -> "INVALID_PRIORITY"
                else -> "status $status"
            }
            session.log(CarLogLevel.Warn, "Channel $channelId open failed ($name)")
            return
        }
        openedChannels += channelId
        session.updateRunningState(CarSessionState.ConnectingChannels(openedChannels.size, channelsToOpen))
        session.log(CarLogLevel.Info, "Channel $channelId open")

        val media = synchronized(mediaLock) { mediaChannels[channelId] }
        if (media != null) {
            session.send(
                channelId,
                AaMessageType.SPECIFIC,
                encrypted = true,
                AaMediaId.SETUP,
                AaMessages.mediaSetup(if (media.video) AaEnums.CODEC_VIDEO_H264_BP else AaEnums.CODEC_AUDIO_PCM),
            )
        }
        if (channelId == inputChannelId) {
            val keycodes = channels[channelId]?.inputChannel?.supportedKeycodes.orEmpty()
            session.send(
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

    fun startSensorRequests() {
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

    fun sensorAnswered() {
        synchronized(sensorLock) { sensorPending = null }
        requestNextSensor()
    }

    private fun requestNextSensor() {
        if (session.isStopped) return
        var type = -1
        synchronized(sensorLock) {
            if (sensorPending != null) return
            val next = sensorQueue.removeFirstOrNull() ?: return
            sensorPending = next
            startedSensors += next
            type = next
        }
        session.send(
            sensorChannelId,
            AaMessageType.SPECIFIC,
            encrypted = true,
            AaSensorId.REQUEST,
            AaMessages.sensorRequest(type, 0L),
        )
        session.launchDelayed(AaTimeouts.SENSOR_RESPONSE_MS) {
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

    fun onMediaConfig(channelId: Int, body: ByteArray) {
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
        if (!media.video && media.audioType == AaEnums.AUDIO_MEDIA) {
            mediaAudioConfig = media.audioConfigs.getOrNull(chosen)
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
        session.log(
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
        session.launchDelayed(AaTimeouts.MEDIA_START_GRACE_MS) {
            startMedia(media)
        }
    }

    private fun startMedia(media: MediaChannel) {
        if (session.isStopped) return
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
        session.send(media.id, AaMessageType.SPECIFIC, encrypted = true, AaMediaId.START, AaMessages.mediaStart(0, index))
        session.log(
            CarLogLevel.Info,
            "Started ${if (isVideo) "video" else "audio"} stream on channel ${media.id} (config $index)",
        )

        if (isVideo) {
            session.send(
                media.id,
                AaMessageType.SPECIFIC,
                encrypted = true,
                AaMediaId.VIDEO_FOCUS_REQUEST,
                AaMessages.videoFocusRequest(AaEnums.FOCUS_PROJECTED),
            )
            session.videoPump.sendStoredCodecConfig(media.id)
            session.updateRunningState(CarSessionState.Projecting(0, headUnitLabel()))
            session.requestAudioFocus()
            session.videoPump.pump()
        }
    }
}
