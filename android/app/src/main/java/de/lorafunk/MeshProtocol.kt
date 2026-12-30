package de.lorafunk

import java.io.ByteArrayOutputStream

/** Minimaler Protobuf-Schreiber, nur für die Felder, die wir brauchen. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun raw(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    fun varint(field: Int, value: Long) = apply { raw((field shl 3).toLong()); raw(value) }

    fun fixed32(field: Int, value: Int) = apply {
        raw(((field shl 3) or 5).toLong())
        for (i in 0..3) out.write((value ushr (8 * i)) and 0xFF)
    }

    fun bytes(field: Int, value: ByteArray) = apply {
        raw(((field shl 3) or 2).toLong()); raw(value.size.toLong()); out.write(value, 0, value.size)
    }

    fun build(): ByteArray = out.toByteArray()
}

class ProtoField(val number: Int, val value: Long, val bytes: ByteArray)

/** Liest alle Felder einer Nachricht. Wirft IllegalArgumentException bei defekten Daten. */
fun readProto(data: ByteArray): List<ProtoField> {
    var pos = 0
    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(pos < data.size && shift < 64) { "Defekter Varint" }
            val b = data[pos++].toInt()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }
    fun take(n: Long): ByteArray {
        require(n >= 0 && n <= data.size - pos) { "Nachricht abgeschnitten" }
        return data.copyOfRange(pos, pos + n.toInt()).also { pos += n.toInt() }
    }
    fun little(b: ByteArray) = b.foldIndexed(0L) { i, acc, x -> acc or ((x.toLong() and 0xFF) shl (8 * i)) }

    val none = ByteArray(0)
    val fields = ArrayList<ProtoField>()
    while (pos < data.size) {
        val tag = varint()
        val number = (tag ushr 3).toInt()
        fields += when ((tag and 7).toInt()) {
            0 -> ProtoField(number, varint(), none)
            1 -> ProtoField(number, little(take(8)), none)
            2 -> ProtoField(number, 0, take(varint()))
            5 -> ProtoField(number, little(take(4)), none)
            else -> throw IllegalArgumentException("Unbekannter Feldtyp")
        }
    }
    return fields
}

sealed class FromRadio {
    data class MyInfo(val nodeNum: Int) : FromRadio()
    data class Node(val nodeNum: Int, val name: String?) : FromRadio()
    data class ConfigComplete(val nonce: Int) : FromRadio()
    data class Text(val from: Int, val to: Int, val id: Int, val text: String) : FromRadio()
    data class Ack(val from: Int, val requestId: Int, val error: Int) : FromRadio()
    object Rebooted : FromRadio()
    object Other : FromRadio()
}

object MeshProtocol {
    const val BROADCAST = -1 // 0xFFFFFFFF
    const val MAX_TEXT_BYTES = 200
    private const val PORT_TEXT = 1L
    private const val PORT_NODEINFO = 4L
    private const val PORT_ROUTING = 5L

    fun wantConfig(nonce: Int): ByteArray =
        ProtoWriter().varint(3, nonce.toLong() and 0xFFFFFFFFL).build()

    fun heartbeat(): ByteArray = ProtoWriter().bytes(7, ByteArray(0)).build()

    fun textPacket(id: Int, to: Int, text: String): ByteArray {
        val data = ProtoWriter().varint(1, PORT_TEXT).bytes(2, text.toByteArray(Charsets.UTF_8)).build()
        // hop_limit bleibt leer: Mit want_ack setzt die Firmware dann ihren eigenen Standardwert.
        val packet = ProtoWriter().fixed32(2, to).bytes(4, data).fixed32(6, id).varint(10, 1).build()
        return ProtoWriter().bytes(1, packet).build()
    }

    fun parse(data: ByteArray): FromRadio {
        for (f in readProto(data)) when (f.number) {
            2 -> return parsePacket(f.bytes)
            3 -> return FromRadio.MyInfo(readProto(f.bytes).firstOrNull { it.number == 1 }?.value?.toInt() ?: 0)
            4 -> {
                val info = readProto(f.bytes)
                val num = info.firstOrNull { it.number == 1 }?.value?.toInt() ?: return FromRadio.Other
                return FromRadio.Node(num, info.firstOrNull { it.number == 2 }?.let { userName(it.bytes) })
            }
            7 -> return FromRadio.ConfigComplete(f.value.toInt())
            8 -> return FromRadio.Rebooted
        }
        return FromRadio.Other
    }

    private fun userName(user: ByteArray): String? =
        readProto(user).firstOrNull { it.number == 2 }?.bytes?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }

    private fun parsePacket(data: ByteArray): FromRadio {
        var from = 0
        var to = 0
        var id = 0
        var decoded: ByteArray? = null
        for (f in readProto(data)) when (f.number) {
            1 -> from = f.value.toInt()
            2 -> to = f.value.toInt()
            4 -> decoded = f.bytes
            6 -> id = f.value.toInt()
        }
        var port = 0L
        var payload = ByteArray(0)
        var requestId = 0
        for (f in readProto(decoded ?: return FromRadio.Other)) when (f.number) {
            1 -> port = f.value
            2 -> payload = f.bytes
            6 -> requestId = f.value.toInt()
        }
        return when (port) {
            PORT_TEXT -> FromRadio.Text(from, to, id, payload.toString(Charsets.UTF_8))
            PORT_NODEINFO -> FromRadio.Node(from, userName(payload))
            PORT_ROUTING -> {
                val fields = readProto(payload)
                val isRoute = fields.any { it.number == 1 || it.number == 2 }
                if (requestId == 0 || isRoute) FromRadio.Other
                else FromRadio.Ack(from, requestId, fields.firstOrNull { it.number == 3 }?.value?.toInt() ?: 0)
            }
            else -> FromRadio.Other
        }
    }

    /** Teilt Text an Wortgrenzen in Stücke, die in ein LoRa-Paket passen (Umlaute zählen 2 Byte). */
    fun split(text: String, maxBytes: Int = MAX_TEXT_BYTES): List<String> {
        fun size(s: String) = s.toByteArray(Charsets.UTF_8).size
        val parts = ArrayList<String>()
        var current = ""
        for (word in text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val joined = if (current.isEmpty()) word else "$current $word"
            if (size(joined) <= maxBytes) { current = joined; continue }
            if (current.isNotEmpty()) parts += current
            current = ""
            // Einzelnes überlanges Wort: zeichenweise teilen, ohne Zeichen zu zerschneiden.
            var i = 0
            while (i < word.length) {
                val n = Character.charCount(word.codePointAt(i))
                val c = word.substring(i, i + n)
                if (size(current + c) > maxBytes) { parts += current; current = "" }
                current += c
                i += n
            }
        }
        if (current.isNotEmpty()) parts += current
        return parts
    }
}
