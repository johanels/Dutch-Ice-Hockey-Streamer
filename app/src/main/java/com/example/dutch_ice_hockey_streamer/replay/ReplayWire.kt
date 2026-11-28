package com.example.dutch_ice_hockey_streamer.replay

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom

/** Versioned, bounded protocol for trusted Wi-Fi only. Tokens authenticate; traffic is NOT encrypted. */
internal object ReplayWire {
    const val PORT = 39871
    const val WINDOW_US = 10_000_000L
    const val RETAIN_US = 15_000_000L
    const val MAX_PACKET = 4 * 1024 * 1024
    const val MAX_CLIP = 128L * 1024 * 1024
    const val MAX_RING = 96L * 1024 * 1024
    // Plus at most one 4 MiB packet currently being written stays below 16 MiB.
    const val MAX_QUEUE = 10L * 1024 * 1024
    const val AUTH = 1
    const val ACCEPT = 2
    const val FORMAT = 3
    const val SAMPLE = 4
    const val REQUEST = 5
    const val PROGRESS = 6
    const val CLIP_BEGIN = 7
    const val CLIP_CHUNK = 8
    const val CLIP_END = 9
    const val ACK = 10
    const val PING = 11
    const val ERROR = 12
    const val VIDEO = 0
    const val AUDIO = 1
    const val KEY_FRAME = 1
    private const val MAGIC = 0x57455250
    private const val VERSION = 2

    data class Packet(val type: Int, val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Packet

            if (type != other.type) return false
            if (!bytes.contentEquals(other.bytes)) return false

            return true
        }

        override fun hashCode(): Int {
            var result = type
            result = 31 * result + bytes.contentHashCode()
            return result
        }
    }

    data class Format(
        val track: Int, val mime: String, val width: Int = 0, val height: Int = 0,
        val sampleRate: Int = 0, val channels: Int = 0, val csd: List<ByteArray> = emptyList()
    )

    fun check(value: Boolean, message: String) {
        if (!value) throw IOException(message)
    }

    fun token(): String = SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')

    fun validToken(token: String) = token.matches(Regex("[0-9]{6}"))
    fun authenticates(expected: String, actual: String): Boolean =
        validToken(actual) && MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII),
            actual.toByteArray(Charsets.US_ASCII))

    fun lanAddress(host: String): InetAddress {
        val parts = host.split('.')
        check(parts.size == 4 && parts.all { it.isNotEmpty() && it.length <= 3 &&
            it.all(Char::isDigit) && (it.toIntOrNull() ?: -1) in 0..255 }, "Use a LAN IPv4 address")
        val octets = parts.map { it.toInt() }
        check((octets[0] == 10 || (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168) ||
            (octets[0] == 169 && octets[1] == 254)) &&
            octets[3] in 1..254, "Address must be private LAN IPv4")
        return InetAddress.getByAddress(octets.map { it.toByte() }.toByteArray())
    }

    fun payload(block: (DataOutputStream) -> Unit): ByteArray =
        ByteArrayOutputStream().also { stream -> DataOutputStream(stream).use(block) }.toByteArray()

    fun input(bytes: ByteArray) = DataInputStream(ByteArrayInputStream(bytes))
    fun exhausted(input: DataInputStream) = check(input.available() == 0, "Trailing payload")

    fun write(out: DataOutputStream, type: Int, bytes: ByteArray = byteArrayOf()) {
        check(type in AUTH..ERROR && bytes.size <= MAX_PACKET, "Invalid outgoing packet")
        out.writeInt(MAGIC)
        out.writeShort(VERSION)
        out.writeByte(type)
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    fun read(input: DataInputStream, maxPayload: Int = MAX_PACKET): Packet {
        check(input.readInt() == MAGIC, "Invalid replay magic")
        check(input.readUnsignedShort() == VERSION, "Unsupported replay version")
        val type = input.readUnsignedByte()
        val size = input.readInt()
        check(type in AUTH..ERROR && size in 0..maxPayload, "Invalid packet header")
        val lengths = when (type) {
            AUTH -> 6..6
            ACCEPT, REQUEST, CLIP_END, ACK, PING -> 0..0
            FORMAT -> 1..(3 * 65536 + 128)
            SAMPLE -> 15..MAX_PACKET
            PROGRESS -> 9..9
            CLIP_BEGIN -> 32..32
            CLIP_CHUNK -> 1..65536
            else -> 1..512
        }
        check(size in lengths, "Invalid message length")
        return Packet(type, ByteArray(size).also { input.readFully(it) })
    }

    fun validate(format: Format) {
        check(format.track in VIDEO..AUDIO, "Invalid track")
        check(if (format.track == VIDEO) format.mime == "video/avc" &&
            format.width in 1..8192 && format.height in 1..8192 else
            format.mime == "audio/mp4a-latm" && format.sampleRate in 8000..192000 &&
                format.channels in 1..8, "Only bounded H264/AAC formats are supported")
        check(format.csd.size in 1..3 && format.csd.all { it.size in 1..65536 },
            "Missing or oversized codec configuration")
    }

    fun encodeFormat(format: Format): ByteArray {
        validate(format)
        return payload {
            it.writeByte(format.track)
            it.writeUTF(format.mime)
            it.writeInt(format.width); it.writeInt(format.height)
            it.writeInt(format.sampleRate); it.writeInt(format.channels)
            it.writeByte(format.csd.size)
            format.csd.forEach { csd -> it.writeInt(csd.size); it.write(csd) }
        }
    }

    fun decodeFormat(bytes: ByteArray): Format = input(bytes).use {
        val track = it.readUnsignedByte()
        val mime = it.readUTF()
        val width = it.readInt(); val height = it.readInt()
        val rate = it.readInt(); val channels = it.readInt()
        val count = it.readUnsignedByte()
        check(count in 1..3, "Invalid codec buffer count")
        val csd = List(count) { _ ->
            val size = it.readInt()
            check(size in 1..65536 && size <= it.available(), "Invalid codec buffer")
            ByteArray(size).also(it::readFully)
        }
        exhausted(it)
        Format(track, mime, width, height, rate, channels, csd).also(::validate)
    }

    /** Both byte and packet ceilings prevent tiny-packet floods as well as oversized streams. */
    class RateLimit(
        private val maxPackets: Int = 1000,
        private val maxBytes: Long = 24L * 1024 * 1024,
        private val now: () -> Long = System::nanoTime
    ) {
        private var epoch = now()
        private var bytes = 0L
        private var packets = 0
        fun accept(size: Int) {
            check(size in 0..MAX_PACKET, "Invalid rate accounting size")
            val time = now()
            if (time - epoch >= 1_000_000_000L) {
                epoch = time; bytes = 0; packets = 0
            }
            bytes += size; packets++
            check(bytes <= maxBytes && packets <= maxPackets, "Replay rate limit exceeded")
        }
    }
}
