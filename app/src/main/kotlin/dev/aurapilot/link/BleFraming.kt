package dev.aurapilot.link

/** Messages longer than one Bluetooth packet: 0xFE, index, total, then a part. Anything else is a whole message. */
internal object BleFraming {
    private const val MAGIC = 0xFE.toByte()
    private const val MAX_MESSAGE = 8192

    fun split(data: ByteArray, mtu: Int): List<ByteArray> {
        val size = minOf(maxOf(mtu - 3, 20), 160) - 3
        val total = maxOf(1, (data.size + size - 1) / size)
        require(total <= 255) { "message is too long for Bluetooth setup" }
        return List(total) { i ->
            byteArrayOf(MAGIC, i.toByte(), total.toByte()) + data.copyOfRange(i * size, minOf(data.size, (i + 1) * size))
        }
    }

    class Assembler {
        private var buffer = ByteArray(0)
        private var total = 0
        private var next = 0

        /** A complete message, or null until one is. A part out of order drops what was collected. */
        fun feed(packet: ByteArray): ByteArray? {
            if (packet.size < 3 || packet[0] != MAGIC) return packet
            val index = packet[1].toInt() and 0xff
            val count = packet[2].toInt() and 0xff
            if (index == 0 || count != total) { buffer = ByteArray(0); total = count; next = 0 }
            if (index != next || index >= total || buffer.size + packet.size - 3 > MAX_MESSAGE) { total = 0; return null }
            buffer += packet.copyOfRange(3, packet.size)
            return if (++next == total) buffer.also { total = 0 } else null
        }
    }
}
