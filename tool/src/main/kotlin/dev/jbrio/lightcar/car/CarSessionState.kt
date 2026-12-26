package dev.jbrio.lightcar.car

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
