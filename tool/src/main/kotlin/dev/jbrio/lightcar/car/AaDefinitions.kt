package dev.jbrio.lightcar.car

/**
 * Android Auto channel ids (AASDK/AARE `ChannelId` order).
 */
object AaChannel {
    const val CONTROL = 0
    const val INPUT = 1
    const val SENSOR = 2
    const val VIDEO = 3
    const val MEDIA_AUDIO = 4
    const val SPEECH_AUDIO = 5
    const val SYSTEM_AUDIO = 6
    const val AV_INPUT = 7
    const val BLUETOOTH = 8
}

/** Control-channel message ids. */
object AaControlId {
    const val VERSION_REQUEST = 0x0001
    const val VERSION_RESPONSE = 0x0002
    const val SSL_HANDSHAKE = 0x0003
    const val AUTH_COMPLETE = 0x0004
    const val SERVICE_DISCOVERY_REQUEST = 0x0005
    const val SERVICE_DISCOVERY_RESPONSE = 0x0006
    const val CHANNEL_OPEN_REQUEST = 0x0007
    const val CHANNEL_OPEN_RESPONSE = 0x0008
    const val PING_REQUEST = 0x000b
    const val PING_RESPONSE = 0x000c
    const val NAVIGATION_FOCUS_REQUEST = 0x000d
    const val NAVIGATION_FOCUS_RESPONSE = 0x000e
    const val SHUTDOWN_REQUEST = 0x000f
    const val SHUTDOWN_RESPONSE = 0x0010
    const val VOICE_SESSION_REQUEST = 0x0011
    const val AUDIO_FOCUS_REQUEST = 0x0012
    const val AUDIO_FOCUS_RESPONSE = 0x0013
    const val SERVICE_DISCOVERY_UPDATE = 0x0014
    const val CHANNEL_CLOSE_NOTIFICATION = 0x0015
    const val FRAMING_ERROR = 0x0016
}

/** Media-channel message ids (AARE `MediaMessageId`). */
object AaMediaId {
    const val DATA = 0x0000
    const val CODEC_CONFIG = 0x0001
    const val SETUP = 0x8000
    const val START = 0x8001
    const val STOP = 0x8002
    const val CONFIG = 0x8003
    const val ACK = 0x8004
    const val MICROPHONE_REQUEST = 0x8005
    const val MICROPHONE_RESPONSE = 0x8006
    const val VIDEO_FOCUS_REQUEST = 0x8007
    const val VIDEO_FOCUS_NOTIFICATION = 0x8008
    const val UPDATE_UI_CONFIG_REQUEST = 0x8009
    const val UPDATE_UI_CONFIG_REPLY = 0x800a
    const val MEDIA_STATS = 0x800b
}

/** Sensor-channel message ids (AARE `SensorMsg`). */
object AaSensorId {
    const val REQUEST = 0x8001
    const val RESPONSE = 0x8002
    const val BATCH = 0x8003
    const val ERROR = 0x8004

    // Older names kept for existing tests/helpers.
    const val START_REQUEST = REQUEST
    const val START_RESPONSE = RESPONSE
    const val EVENT_INDICATION = BATCH
}

object AaInputId {
    const val INPUT_REPORT = 0x8001
    const val KEY_BINDING_REQUEST = 0x8002
    const val KEY_BINDING_RESPONSE = 0x8003
    const val INPUT_FEEDBACK = 0x8004
    const val EVENT_INDICATION = INPUT_REPORT
}

object AaEnums {
    // MediaCodecType
    const val CODEC_AUDIO_PCM = 1
    const val CODEC_VIDEO_H264_BP = 3

    // AudioStreamType
    const val AUDIO_GUIDANCE = 1
    const val AUDIO_SYSTEM = 2
    const val AUDIO_MEDIA = 3
    const val AUDIO_TELEPHONY = 4
    const val AUDIO_SPEECH = AUDIO_GUIDANCE

    // MessageStatus
    const val STATUS_SUCCESS = 0
    const val STATUS_AUTHENTICATION_FAILURE = -3
    const val STATUS_CERT_NOT_YET_VALID = -23
    const val STATUS_CERT_EXPIRED = -24

    // Media Config.Status
    const val CONFIG_WAIT = 1
    const val CONFIG_READY = 2

    // VideoFocusMode
    const val FOCUS_PROJECTED = 1
    const val FOCUS_NATIVE = 2
    const val FOCUS_NATIVE_TRANSIENT = 3
    const val FOCUS_PROJECTED_NO_INPUT = 4

    // AudioFocusStateType
    const val AUDIO_STATE_NONE = 0
    const val AUDIO_STATE_GAIN = 1
    const val AUDIO_STATE_GAIN_TRANSIENT = 2
    const val AUDIO_STATE_LOSS = 3
    const val AUDIO_STATE_LOSS_TRANSIENT_CAN_DUCK = 4
    const val AUDIO_STATE_LOSS_TRANSIENT = 5
    const val AUDIO_STATE_GAIN_MEDIA_ONLY = 6
    const val AUDIO_STATE_GAIN_TRANSIENT_GUIDANCE_ONLY = 7

    // AudioFocusRequestType
    const val AUDIO_FOCUS_GAIN = 1
    const val AUDIO_FOCUS_GAIN_TRANSIENT = 2
    const val AUDIO_FOCUS_GAIN_NAVI = 3
    const val AUDIO_FOCUS_RELEASE = 4

    // VideoCodecResolutionType
    const val RES_480P = 1
    const val RES_720P = 2
    const val RES_1080P = 3

    // VideoFrameRateType
    const val FPS_60 = 1
    const val FPS_30 = 2

    // DriverPosition
    const val DRIVER_LEFT = 0
    const val DRIVER_RIGHT = 1

    // TouchAction
    const val TOUCH_PRESS = 0
    const val TOUCH_RELEASE = 1
    const val TOUCH_DRAG = 2

    // SensorType
    const val SENSOR_LOCATION = 1
    const val SENSOR_NIGHT_DATA = 10
    const val SENSOR_DRIVING_STATUS = 13
    const val SENSOR_GPS = 21
}

// ---------------------------------------------------------------------------
// Channel descriptions advertised by the head unit in ServiceDiscoveryResponse
// ---------------------------------------------------------------------------

data class AaInsets(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
)

data class AaVideoConfig(
    val resolution: Int,
    val fps: Int,
    val marginWidth: Int,
    val marginHeight: Int,
    val dpi: Int,
    val additionalDepth: Int,
    val codecType: Int,
    val pixelAspectRatioE4: Int = 0,
    /** UiConfig.margins when the head unit sends explicit per-side margins. */
    val uiMargins: AaInsets? = null,
    /** UiConfig.content_insets, or stable_content_insets when the former is absent. */
    val contentInsets: AaInsets? = null,
    val stableContentInsets: AaInsets? = null,
) {
    val width: Int get() = AaMessages.videoResolutionSize(resolution).first
    val height: Int get() = AaMessages.videoResolutionSize(resolution).second
}

data class AaAudioConfig(
    val sampleRate: Int,
    val bitDepth: Int,
    val channelCount: Int,
)

data class AaAvChannel(
    /** MediaCodecType: PCM audio or H.264/H.265 video. */
    val codecType: Int,
    val audioType: Int,
    val audioConfigs: List<AaAudioConfig>,
    val videoConfigs: List<AaVideoConfig>,
    val availableWhileInCall: Boolean,
)

data class AaAvInputChannel(
    val codecType: Int,
    val audioConfig: AaAudioConfig?,
)

data class AaInputChannel(
    val supportedKeycodes: List<Int>,
    val touchScreenWidth: Int,
    val touchScreenHeight: Int,
)

data class AaHeadUnitChannel(
    val channelId: Int,
    val avChannel: AaAvChannel? = null,
    val inputChannel: AaInputChannel? = null,
    val avInputChannel: AaAvInputChannel? = null,
    val sensorTypes: List<Int> = emptyList(),
    val bluetoothAdapterAddress: String? = null,
    val navigationChannel: Boolean = false,
)

data class AaServiceDiscovery(
    val channels: List<AaHeadUnitChannel>,
    val headUnitName: String,
    val carModel: String,
    val carYear: String,
    val driverPosition: Int,
    val headUnitManufacturer: String,
    val headUnitModel: String,
    val softwareVersion: String,
    val displayName: String,
    val pingIntervalMs: Int,
    val pingTimeoutMs: Int,
)

data class AaTouchLocation(val x: Int, val y: Int, val pointerId: Int)

data class AaInputEvent(
    val timestamp: Long,
    val displayChannel: Int,
    val touchAction: Int? = null,
    val touchLocations: List<AaTouchLocation> = emptyList(),
    val buttonScanCode: Int? = null,
    val buttonPressed: Boolean = false,
    val buttonLongPress: Boolean = false,
)

data class AaVideoFocusRequest(
    val displayIndex: Int,
    val focusMode: Int,
    val focusReason: Int,
)

data class AaMediaConfig(
    val status: Int,
    val maxUnacked: Int,
    val configurationIndices: List<Int>,
)

data class AaMediaAck(
    val sessionId: Int,
    val count: Int,
)
