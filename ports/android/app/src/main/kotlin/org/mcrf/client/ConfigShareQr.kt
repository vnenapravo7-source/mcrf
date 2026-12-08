package org.mcrf.client

import com.google.zxing.common.BitMatrix
import java.security.MessageDigest
import java.util.Base64

/** QR transport for a configuration link. The reconstructed link still goes through normal import. */
internal object ConfigShareQr {
    const val SIZE = 512
    private const val LINK_PREFIX = ConfigShare.LINK_PREFIX
    private const val FRAME_PREFIX = "mcrf-qr:"
    private const val VERSION = "1"
    private const val CHUNK_SIZE = 1000
    private const val MAX_PARTS = 16
    private const val CHECKSUM_LENGTH = 43
    private val maxFrameLength = FRAME_PREFIX.length + VERSION.length + CHECKSUM_LENGTH +
        CHUNK_SIZE + 4 + 2 * MAX_PARTS.toString().length

    class Frames internal constructor(private val values: List<String>, private val first: BitMatrix) {
        val count: Int get() = values.size

        fun matrix(index: Int): BitMatrix = if (index == 0) first else QrCodec.encode(values[index], SIZE)
    }

    fun prepare(link: String): Frames? {
        if (!link.startsWith(LINK_PREFIX)) return null
        if (link.length - LINK_PREFIX.length !in 1..(MAX_PARTS * CHUNK_SIZE)) return null
        val key = link.substring(LINK_PREFIX.length)
        if (!key.all(::isKeyCharacter)) return null

        val single = try {
            QrCodec.encode(link, SIZE)
        } catch (_: IllegalArgumentException) {
            null // The existing encoder signals that level-M QR has run out of capacity.
        }
        if (single != null) return Frames(listOf(link), single)

        val checksum = checksum(link)
        val chunks = key.chunked(CHUNK_SIZE)
        val values = chunks.mapIndexed { index, chunk ->
            "$FRAME_PREFIX$VERSION:$checksum:${index + 1}:${chunks.size}:$chunk"
        }
        return Frames(values, QrCodec.encode(values.first(), SIZE))
    }

    sealed interface Scan {
        object Ordinary : Scan
        object Invalid : Scan
        object Mismatch : Scan
        object Corrupt : Scan
        data class Progress(val received: Int, val total: Int, val nextMissing: Int) : Scan
        class Complete(val link: String) : Scan
    }

    /** Retains at most one bounded transfer, only for the lifetime of the scanner. */
    class Collector {
        private var transfer: Transfer? = null
        val progress: Scan.Progress? get() = transfer?.let {
            Scan.Progress(it.received, it.parts.size, it.parts.indexOf(null) + 1)
        }

        fun reset() { transfer = null }

        fun accept(text: String): Scan {
            if (!text.startsWith(FRAME_PREFIX, ignoreCase = true)) {
                return if (transfer == null) Scan.Ordinary else Scan.Mismatch
            }
            val part = parse(text) ?: return Scan.Invalid
            val current = transfer ?: Transfer(part.checksum, part.total).also { transfer = it }
            if (current.checksum != part.checksum || current.parts.size != part.total) return Scan.Mismatch

            val previous = current.parts[part.index]
            if (previous != null && previous != part.chunk) return Scan.Mismatch
            if (previous == null) {
                current.parts[part.index] = part.chunk
                current.received++
            }
            progress?.let { if (it.received < it.total) return it }

            val link = buildString {
                append(LINK_PREFIX)
                current.parts.forEach { append(checkNotNull(it)) }
            }
            reset()
            return if (checksum(link) == current.checksum) Scan.Complete(link) else Scan.Corrupt
        }
    }

    private class Transfer(val checksum: String, total: Int) {
        val parts = arrayOfNulls<String>(total)
        var received = 0
    }

    private class Part(val checksum: String, val index: Int, val total: Int, val chunk: String)

    private fun parse(text: String): Part? {
        if (text.length > maxFrameLength || !text.startsWith(FRAME_PREFIX)) return null
        val fields = text.split(':', limit = 6)
        if (fields.size != 6 || fields[1] != VERSION) return null
        val checksum = fields[2]
        if (checksum.length != CHECKSUM_LENGTH || !checksum.all(::isKeyCharacter)) return null
        val index = partNumber(fields[3]) ?: return null
        val total = partNumber(fields[4]) ?: return null
        if (total < 2 || index > total) return null
        val chunk = fields[5]
        if (chunk.isEmpty() || chunk.length > CHUNK_SIZE || (index != total && chunk.length != CHUNK_SIZE) || !chunk.all(::isKeyCharacter)) return null
        return Part(checksum, index - 1, total, chunk)
    }

    private fun partNumber(value: String): Int? = value.toIntOrNull()?.takeIf {
        it in 1..MAX_PARTS && it.toString() == value
    }

    private fun checksum(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII))
    )

    private fun isKeyCharacter(char: Char): Boolean = char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '-' || char == '_'
}
