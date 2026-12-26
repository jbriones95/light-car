package dev.jbrio.lightcar.car

/** Input-channel codecs. */
internal object AaInputMessages {
    /** KeyBindingRequest { repeated int32 keycodes = 1 [packed = true] }. */
    fun keyBindingRequest(keycodes: List<Int>): ByteArray = ProtoWriter().apply {
        if (keycodes.isNotEmpty()) {
            val packed = ProtoWriter()
            keycodes.forEach { packed.varint(it.toLong()) }
            bytes(1, packed.toByteArray())
        }
    }.toByteArray()

    fun parseInputEvent(body: ByteArray): AaInputEvent {
        var timestamp = 0L
        var display = 0
        var touchAction: Int? = null
        var locations = emptyList<AaTouchLocation>()
        var scanCode: Int? = null
        var pressed = false
        var longPress = false

        val reader = ProtoReader(body)
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> timestamp = reader.readVarint()
                2 -> display = reader.readInt32()
                3 -> {
                    val touch = reader.readMessage(tag)
                    while (touch.hasNext()) {
                        val touchTag = touch.readTag()
                        when (touch.fieldNumber(touchTag)) {
                            1 -> locations = locations + parseTouchLocation(touch.readMessage(touchTag))
                            3 -> touchAction = touch.readInt32()
                            else -> touch.skipField(touchTag)
                        }
                    }
                }

                4 -> {
                    // KeyEvent { repeated Key keys = 1; Key { keycode, down, metastate, longpress } }
                    val keyEvent = reader.readMessage(tag)
                    while (keyEvent.hasNext()) {
                        val keyTag = keyEvent.readTag()
                        if (keyEvent.fieldNumber(keyTag) == 1) {
                            val key = keyEvent.readMessage(keyTag)
                            while (key.hasNext()) {
                                val field = key.readTag()
                                when (key.fieldNumber(field)) {
                                    1 -> scanCode = key.readUInt32()
                                    2 -> pressed = key.readBool()
                                    4 -> longPress = key.readBool()
                                    else -> key.skipField(field)
                                }
                            }
                        } else {
                            keyEvent.skipField(keyTag)
                        }
                    }
                }

                else -> reader.skipField(tag)
            }
        }
        return AaInputEvent(
            timestamp = timestamp,
            displayChannel = display,
            touchAction = touchAction,
            touchLocations = locations,
            buttonScanCode = scanCode,
            buttonPressed = pressed,
            buttonLongPress = longPress,
        )
    }

    private fun parseTouchLocation(reader: ProtoReader): AaTouchLocation {
        var x = 0
        var y = 0
        var pointer = 0
        while (reader.hasNext()) {
            val tag = reader.readTag()
            when (reader.fieldNumber(tag)) {
                1 -> x = reader.readUInt32()
                2 -> y = reader.readUInt32()
                3 -> pointer = reader.readUInt32()
                else -> reader.skipField(tag)
            }
        }
        return AaTouchLocation(x, y, pointer)
    }
}
