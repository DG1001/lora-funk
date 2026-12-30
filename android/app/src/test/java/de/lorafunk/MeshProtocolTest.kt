package de.lorafunk

import org.junit.Assert.*
import org.junit.Test

class MeshProtocolTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test fun textPacketHasExpectedBytes() {
        // Data{portnum=1,payload="Hi"}; MeshPacket{to,decoded,id,want_ack}; ToRadio{packet}
        assertEquals(
            "0a14" + "1578563412" + "2206" + "08011202" + "4869" + "3504030201" + "5001",
            hex(MeshProtocol.textPacket(0x01020304, 0x12345678, "Hi"))
        )
    }

    @Test fun wantConfigIsUnsigned() = assertEquals("18ffffffff0f", hex(MeshProtocol.wantConfig(-1)))

    private fun packet(port: Long, payload: ByteArray, requestId: Int = 0): ByteArray {
        val d = ProtoWriter().varint(1, port).bytes(2, payload)
        if (requestId != 0) d.fixed32(6, requestId)
        val p = ProtoWriter().fixed32(1, 11).fixed32(2, -1).bytes(4, d.build()).fixed32(6, 77).build()
        return ProtoWriter().varint(1, 5).bytes(2, p).build()
    }

    @Test fun parsesIncomingText() = assertEquals(
        FromRadio.Text(11, MeshProtocol.BROADCAST, 77, "Grüße"),
        MeshProtocol.parse(packet(1, "Grüße".toByteArray()))
    )

    @Test fun parsesAckAndError() {
        assertEquals(FromRadio.Ack(11, 42, 0), MeshProtocol.parse(packet(5, byteArrayOf(0x18, 0), 42)))
        assertEquals(FromRadio.Ack(11, 42, 5), MeshProtocol.parse(packet(5, byteArrayOf(0x18, 5), 42)))
    }

    @Test fun parsesNodeAndConfig() {
        val user = ProtoWriter().bytes(1, "!12345678".toByteArray()).bytes(2, "Board B".toByteArray()).build()
        val info = ProtoWriter().varint(1, 0x12345678L).bytes(2, user).build()
        assertEquals(FromRadio.Node(0x12345678, "Board B"), MeshProtocol.parse(ProtoWriter().bytes(4, info).build()))
        assertEquals(FromRadio.ConfigComplete(-1), MeshProtocol.parse(ProtoWriter().varint(7, 0xFFFFFFFFL).build()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTruncatedData() { MeshProtocol.parse(byteArrayOf(0x12, 0x20, 1)) }

    @Test fun splitKeepsEveryWordAndLimit() {
        val text = (1..120).joinToString(" ") { "Übergröße$it" }
        val parts = MeshProtocol.split(text)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.toByteArray().size <= 200 })
        assertEquals(text, parts.joinToString(" "))
    }

    @Test fun splitHandlesLongWordAndEmpty() {
        val word = "ä😀".repeat(100)
        val parts = MeshProtocol.split(word)
        assertTrue(parts.all { it.toByteArray().size <= 200 })
        assertEquals(word, parts.joinToString(""))
        assertTrue(MeshProtocol.split("   ").isEmpty())
    }
}
