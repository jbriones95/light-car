package dev.jbrio.lightcar.car

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AaMessagesTest {

    /** Builds a ServiceDiscoveryResponse shaped like a real head unit's. */
    private fun headUnitDiscovery(): ByteArray = ProtoWriter().apply {
        // Video channel 3
        message(1) {
            uint32(1, AaChannel.VIDEO)
            message(3) {
                int32(1, AaEnums.CODEC_VIDEO_H264_BP)
                message(4) {
                    int32(1, AaEnums.RES_720P)
                    int32(2, AaEnums.FPS_30)
                    uint32(5, 160)
                    int32(10, AaEnums.CODEC_VIDEO_H264_BP)
                }
            }
        }
        // Media audio channel 4
        message(1) {
            uint32(1, AaChannel.MEDIA_AUDIO)
            message(3) {
                int32(1, AaEnums.CODEC_AUDIO_PCM)
                int32(2, AaEnums.AUDIO_MEDIA)
                message(3) {
                    uint32(1, 48_000)
                    uint32(2, 16)
                    uint32(3, 2)
                }
            }
        }
        // Input channel 1 with packed keycodes
        message(1) {
            uint32(1, AaChannel.INPUT)
            message(4) {
                val keycodes = ProtoWriter().apply {
                    varint(0x03)
                    varint(0x04)
                    varint(0x13)
                }
                bytes(1, keycodes.toByteArray())
                message(2) {
                    uint32(1, 1080)
                    uint32(2, 600)
                }
            }
        }
        // Sensor channel 2
        message(1) {
            uint32(1, AaChannel.SENSOR)
            message(2) {
                message(1) { int32(1, AaEnums.SENSOR_DRIVING_STATUS) }
                message(1) { int32(1, AaEnums.SENSOR_NIGHT_DATA) }
                message(1) { int32(1, AaEnums.SENSOR_GPS) }
            }
        }
        int32(6, AaEnums.DRIVER_LEFT)
        string(14, "Car Display")
        message(16) {
            message(1) {
                uint32(1, 5_000)
                uint32(2, 800)
            }
        }
        message(17) {
            string(1, "Toyota")
            string(2, "Camry")
            string(5, "Denso")
            string(6, "E-DA2")
            string(8, "1.0")
        }
    }.toByteArray()

    @Test
    fun `parses a head unit discovery response`() {
        val discovery = AaMessages.parseServiceDiscoveryResponse(headUnitDiscovery())
        assertEquals("Denso", discovery.headUnitManufacturer)
        assertEquals("E-DA2", discovery.headUnitModel)
        assertEquals("Camry", discovery.carModel)
        assertEquals("Car Display", discovery.displayName)
        assertEquals(AaEnums.DRIVER_LEFT, discovery.driverPosition)
        assertEquals(800, discovery.pingIntervalMs)
        assertEquals(5_000, discovery.pingTimeoutMs)
        assertEquals(4, discovery.channels.size)

        val video = discovery.channels.first { it.channelId == AaChannel.VIDEO }
        assertNotNull(video.avChannel)
        assertEquals(AaEnums.CODEC_VIDEO_H264_BP, video.avChannel.codecType)
        assertEquals(AaEnums.RES_720P, video.avChannel.videoConfigs.single().resolution)
        assertEquals(160, video.avChannel.videoConfigs.single().dpi)
        assertEquals(AaEnums.CODEC_VIDEO_H264_BP, video.avChannel.videoConfigs.single().codecType)

        val audio = discovery.channels.first { it.channelId == AaChannel.MEDIA_AUDIO }
        assertEquals(AaEnums.AUDIO_MEDIA, audio.avChannel?.audioType)
        assertEquals(48_000, audio.avChannel?.audioConfigs?.single()?.sampleRate)

        val input = discovery.channels.first { it.channelId == AaChannel.INPUT }
        assertEquals(listOf(0x03, 0x04, 0x13), input.inputChannel?.supportedKeycodes)
        assertEquals(1080, input.inputChannel?.touchScreenWidth)
        assertEquals(600, input.inputChannel?.touchScreenHeight)

        val sensor = discovery.channels.first { it.channelId == AaChannel.SENSOR }
        assertEquals(
            listOf(AaEnums.SENSOR_DRIVING_STATUS, AaEnums.SENSOR_NIGHT_DATA, AaEnums.SENSOR_GPS),
            sensor.sensorTypes,
        )
    }

    @Test
    fun `parses unpacked repeated keycodes too`() {
        val bytes = ProtoWriter().apply {
            message(1) {
                uint32(1, AaChannel.INPUT)
                message(4) {
                    int32(1, 0x03)
                    int32(1, 0x04)
                }
            }
        }.toByteArray()
        val input = AaMessages.parseServiceDiscoveryResponse(bytes).channels.single().inputChannel
        assertEquals(listOf(0x03, 0x04), input?.supportedKeycodes)
    }

    @Test
    fun `version messages are big endian and version aware`() {
        val request = byteArrayOf(0, 1, 0, 1)
        assertEquals(1 to 1, AaMessages.parseVersionRequest(request))
        val (major, minor) = AaMessages.versionReply(1, 1)
        assertContentEquals(
            byteArrayOf(0, major.toByte(), 0, minor.toByte(), 0, 0),
            AaMessages.versionResponse(major, minor),
        )
        assertEquals(1 to 7, AaMessages.versionReply(1, 1))
        assertEquals(1 to 7, AaMessages.versionReply(1, 7))
        assertEquals(6 to 2, AaMessages.versionReply(1, 8))
        assertEquals(6 to 2, AaMessages.versionReply(6, 2))
        assertEquals(1 to 7, AaMessages.versionReply(0, 0))
    }

    @Test
    fun `channel open messages round trip and default to success`() {
        val request = AaMessages.channelOpenRequest(AaChannel.VIDEO, 0)
        // priority is explicit (sint32 zig-zag 0), like AARE's proto2 encoding
        assertContentEquals(
            byteArrayOf(0x08, 0x00, 0x10, AaChannel.VIDEO.toByte()),
            request,
        )
        assertContentEquals(
            byteArrayOf(0x08, 0x04, 0x10, AaChannel.VIDEO.toByte()),
            AaMessages.channelOpenRequest(AaChannel.VIDEO, 2),
        )
        var channel = 0
        var priority = -1
        val reader = ProtoReader(request)
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> priority = reader.readInt32()
                2 -> channel = reader.readUInt32()
                else -> reader.skipField(tag)
            }
        }
        assertEquals(AaChannel.VIDEO, channel)
        assertEquals(0, priority)

        assertEquals(AaEnums.STATUS_SUCCESS, AaMessages.parseChannelOpenResponse(ByteArray(0)))
        val refused = ProtoWriter().apply { int32(1, -5) }.toByteArray()
        assertEquals(-5, AaMessages.parseChannelOpenResponse(refused))
    }

    @Test
    fun `media handshake messages parse`() {
        assertContentEquals(
            byteArrayOf(0x08, 0x03),
            AaMessages.mediaSetup(AaEnums.CODEC_VIDEO_H264_BP),
        )

        val packedIndices = ProtoWriter().apply {
            varint(0)
            varint(1)
        }.toByteArray()
        val config = ProtoWriter().apply {
            int32(1, AaEnums.CONFIG_READY)
            uint32(2, 3)
            bytes(3, packedIndices)
        }.toByteArray()
        val parsed = AaMessages.parseMediaConfig(config)
        assertEquals(AaEnums.CONFIG_READY, parsed.status)
        assertEquals(3, parsed.maxUnacked)
        assertEquals(listOf(0, 1), parsed.configurationIndices)

        val start = AaMessages.mediaStart(0, 1)
        val startReader = ProtoReader(start)
        var session = -1
        var index = -1
        while (startReader.hasNext()) {
            val tag = startReader.readTag()
            when (startReader.fieldNumber(tag)) {
                1 -> session = startReader.readInt32()
                2 -> index = startReader.readUInt32()
                else -> startReader.skipField(tag)
            }
        }
        assertEquals(0, session)
        assertEquals(1, index)
    }

    @Test
    fun `media acks count messages`() {
        val ackByCount = ProtoWriter().apply {
            int32(1, 0)
            uint32(2, 4)
        }.toByteArray()
        assertEquals(AaMediaAck(0, 4), AaMessages.parseMediaAck(ackByCount))

        val timestamps = ProtoWriter().apply {
            varint(11)
            varint(22)
        }.toByteArray()
        val ackByTimestamps = ProtoWriter().apply {
            int32(1, 7)
            bytes(3, timestamps)
        }.toByteArray()
        assertEquals(AaMediaAck(7, 2), AaMessages.parseMediaAck(ackByTimestamps))

        assertEquals(1, AaMessages.parseMediaAck(ByteArray(0)).count)
    }

    @Test
    fun `video focus messages parse`() {
        val request = AaMessages.videoFocusRequest(AaEnums.FOCUS_PROJECTED)
        val parsed = AaMessages.parseVideoFocusRequest(request)
        assertEquals(AaEnums.FOCUS_PROJECTED, parsed.focusMode)

        val notification = AaMessages.videoFocusNotification(AaEnums.FOCUS_NATIVE, unsolicited = true)
        assertEquals(AaEnums.FOCUS_NATIVE, AaMessages.parseVideoFocusNotification(notification))
    }

    @Test
    fun `touch input events parse`() {
        val bytes = ProtoWriter().apply {
            uint64(1, 123456)
            int32(2, 3)
            message(3) {
                message(1) {
                    uint32(1, 400)
                    uint32(2, 300)
                    uint32(3, 0)
                }
                uint32(3, AaEnums.TOUCH_PRESS)
            }
        }.toByteArray()

        val event = AaMessages.parseInputEvent(bytes)
        assertEquals(123456, event.timestamp)
        assertEquals(3, event.displayChannel)
        assertEquals(AaEnums.TOUCH_PRESS, event.touchAction)
        assertEquals(AaTouchLocation(400, 300, 0), event.touchLocations.single())
        assertNull(event.buttonScanCode)
    }

    @Test
    fun `button input events parse`() {
        // InputReport.key_event -> KeyEvent.keys[0] -> Key{keycode, down, longpress}
        val bytes = ProtoWriter().apply {
            message(4) {
                message(1) {
                    uint32(1, 0x04)
                    bool(2, true)
                    bool(4, false)
                }
            }
        }.toByteArray()
        val event = AaMessages.parseInputEvent(bytes)
        assertEquals(0x04, event.buttonScanCode)
        assertEquals(true, event.buttonPressed)
    }

    @Test
    fun `key binding request packs keycodes`() {
        assertContentEquals(
            byteArrayOf(0x0a, 0x03, 0x03, 0x04, 0x13),
            AaMessages.keyBindingRequest(listOf(0x03, 0x04, 0x13)),
        )
        assertContentEquals(ByteArray(0), AaMessages.keyBindingRequest(emptyList()))
    }

    @Test
    fun `sensor request and start request share fields`() {
        val bytes = ProtoWriter().apply {
            int32(1, AaEnums.SENSOR_GPS)
            int64(2, 1000)
        }.toByteArray()
        assertEquals(AaEnums.SENSOR_GPS to 1000L, AaMessages.parseSensorStartRequest(bytes))
        assertEquals(
            AaEnums.SENSOR_LOCATION to 0L,
            AaMessages.parseSensorStartRequest(AaMessages.sensorRequest(AaEnums.SENSOR_LOCATION, 0L)),
        )
    }

    @Test
    fun `audio focus messages parse`() {
        assertEquals(
            AaEnums.AUDIO_FOCUS_GAIN,
            AaMessages.parseAudioFocusRequest(AaMessages.audioFocusRequest(AaEnums.AUDIO_FOCUS_GAIN)),
        )
        assertEquals(
            AaEnums.AUDIO_STATE_LOSS,
            AaMessages.parseAudioFocusNotification(AaMessages.audioFocusNotification(AaEnums.AUDIO_STATE_LOSS)),
        )
    }

    @Test
    fun `ping round trips`() {
        assertEquals(987654321L, AaMessages.parsePing(AaMessages.ping(987654321L)))
    }

    @Test
    fun `auth status parses`() {
        assertEquals(0, AaMessages.parseAuthResponse(AaMessages.authResponse(0)))
        assertEquals(-24, AaMessages.parseAuthResponse(AaMessages.authResponse(-24)))
    }

    @Test
    fun `sensor gps event encodes expected fields`() {
        val bytes = AaMessages.sensorGpsEvent(1_000, 37.7749, -122.4194, 5, 10, 90)
        val reader = ProtoReader(bytes)
        val tag = reader.readTag()
        val gps = reader.readMessage(tag)
        var lat = 0
        var lon = 0
        while (gps.hasNext()) {
            val gpsTag = gps.readTag()
            when (gps.fieldNumber(gpsTag)) {
                1 -> gps.readVarint() // timestamp
                2 -> lat = gps.readInt32()
                3 -> lon = gps.readInt32()
                else -> gps.skipField(gpsTag)
            }
        }
        assertEquals(37_774_900, lat)
        assertEquals(-122_419_400, lon)
    }
}

private fun ProtoWriter.uint64(field: Int, value: Long) {
    tag(field, ProtoWriter.WIRE_VARINT)
    varint(value)
}
