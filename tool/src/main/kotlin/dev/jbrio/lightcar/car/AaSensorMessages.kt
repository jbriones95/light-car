package dev.jbrio.lightcar.car

/** Sensor-channel codecs. */
internal object AaSensorMessages {
    /** SensorRequest { type = 1, min_update_period = 2 } (car -> phone sensor stream). */
    fun sensorRequest(type: Int, minUpdatePeriod: Long): ByteArray = ProtoWriter().apply {
        int32(1, type)
        if (minUpdatePeriod != 0L) int64(2, minUpdatePeriod)
    }.toByteArray()

    fun parseSensorStartRequest(body: ByteArray): Pair<Int, Long> {
        val reader = ProtoReader(body)
        var type = 0
        var interval = 0L
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> type = reader.readInt32()
                2 -> interval = reader.readInt64()
                else -> reader.skipField(tag)
            }
        }
        return type to interval
    }

    fun sensorStartResponse(status: Int): ByteArray =
        ProtoWriter().apply { int32(1, status) }.toByteArray()

    /** GPS sensor event. lat/lon are int32 microdegrees, as in AASDK's schema. */
    fun sensorGpsEvent(
        timestampMicros: Long,
        latitudeDegrees: Double,
        longitudeDegrees: Double,
        accuracyMeters: Int,
        speedMps: Int,
        bearingDegrees: Int,
    ): ByteArray = ProtoWriter().apply {
        message(1) { // SensorEventIndication.gps_location (repeated GPSLocation)
            tag(1, ProtoWriter.WIRE_VARINT)
            varint(timestampMicros)
            int32(2, (latitudeDegrees * 1_000_000).toInt())
            int32(3, (longitudeDegrees * 1_000_000).toInt())
            uint32(4, accuracyMeters)
            int32(6, speedMps)
            int32(7, bearingDegrees)
        }
    }.toByteArray()

    fun sensorNightModeEvent(isNight: Boolean): ByteArray = ProtoWriter().apply {
        message(10) { // SensorEventIndication.night_mode
            bool(1, isNight)
        }
    }.toByteArray()

    fun sensorDrivingStatusEvent(status: Int): ByteArray = ProtoWriter().apply {
        message(13) { // SensorEventIndication.driving_status
            int32(1, status)
        }
    }.toByteArray()
}
