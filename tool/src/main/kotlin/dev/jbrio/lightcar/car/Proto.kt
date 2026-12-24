package dev.jbrio.lightcar.car

import java.io.ByteArrayOutputStream

/**
 * Minimal protobuf wire-format writer.
 *
 * Android Auto messages are protobufs. The Light SDK dependency allowlist does
 * not include a protobuf runtime, so we speak the wire format directly.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun varint(value: Long) {
        var v = value
        while ((v and 0x7FL.inv()) != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    fun tag(field: Int, wireType: Int) {
        require(field > 0) { "field number must be positive" }
        varint(((field.toLong() shl 3) or wireType.toLong()))
    }

    fun raw(bytes: ByteArray) {
        out.write(bytes)
    }

    fun int32(field: Int, value: Int) {
        tag(field, WIRE_VARINT)
        varint(value.toLong())
    }

    fun uint32(field: Int, value: Int) {
        tag(field, WIRE_VARINT)
        varint(value.toLong() and 0xFFFFFFFFL)
    }

    fun sint32(field: Int, value: Int) {
        tag(field, WIRE_VARINT)
        varint(((value shl 1) xor (value shr 31)).toLong() and 0xFFFFFFFFL)
    }

    fun int64(field: Int, value: Long) {
        tag(field, WIRE_VARINT)
        varint(value)
    }

    fun bool(field: Int, value: Boolean) {
        tag(field, WIRE_VARINT)
        varint(if (value) 1L else 0L)
    }

    fun enumValue(field: Int, value: Int) = int32(field, value)

    fun string(field: Int, value: String) {
        bytes(field, value.toByteArray(Charsets.UTF_8))
    }

    fun bytes(field: Int, value: ByteArray) {
        tag(field, WIRE_LENGTH_DELIMITED)
        varint(value.size.toLong())
        raw(value)
    }

    fun message(field: Int, body: ProtoWriter.() -> Unit) {
        val nested = ProtoWriter()
        nested.body()
        bytes(field, nested.toByteArray())
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    companion object {
        const val WIRE_VARINT = 0
        const val WIRE_FIXED64 = 1
        const val WIRE_LENGTH_DELIMITED = 2
        const val WIRE_FIXED32 = 5
    }
}

/** Minimal protobuf wire-format reader. Unknown fields are skipped. */
class ProtoReader(private val data: ByteArray) {
    private var position = 0

    fun hasNext(): Boolean = position < data.size

    fun readTag(): Int {
        val tag = readVarint()
        require(tag != 0L) { "invalid protobuf tag 0" }
        return tag.toInt()
    }

    fun fieldNumber(tag: Int): Int = tag ushr 3

    fun wireType(tag: Int): Int = tag and 0x07

    fun readVarint(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            require(position < data.size) { "truncated varint" }
            val b = data[position++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            require(shift < 70) { "varint too long" }
        }
    }

    fun readInt32(): Int = readVarint().toInt()

    fun readUInt32(): Int = readVarint().toInt()

    fun readInt64(): Long = readVarint()

    fun readBool(): Boolean = readVarint() != 0L

    fun readBytes(): ByteArray {
        val size = readVarint().toInt()
        require(size >= 0 && position + size <= data.size) { "truncated length-delimited field" }
        val result = data.copyOfRange(position, position + size)
        position += size
        return result
    }

    fun readString(): String = String(readBytes(), Charsets.UTF_8)

    fun readMessage(tag: Int): ProtoReader {
        require(wireType(tag) == ProtoWriter.WIRE_LENGTH_DELIMITED) {
            "field ${fieldNumber(tag)} is not length-delimited"
        }
        return ProtoReader(readBytes())
    }

    fun skipField(tag: Int) {
        when (wireType(tag)) {
            ProtoWriter.WIRE_VARINT -> readVarint()
            ProtoWriter.WIRE_FIXED64 -> skip(8)
            ProtoWriter.WIRE_LENGTH_DELIMITED -> skip(readVarint().toInt())
            ProtoWriter.WIRE_FIXED32 -> skip(4)
            else -> throw AaProtocolException("Unsupported protobuf wire type ${wireType(tag)}")
        }
    }

    private fun skip(count: Int) {
        require(count >= 0 && position + count <= data.size) { "truncated protobuf field" }
        position += count
    }
}
