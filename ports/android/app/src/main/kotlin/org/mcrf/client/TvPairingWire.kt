package org.mcrf.client

import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound3Payload

/** One password-authenticated transfer per TCP session. The PIN never crosses the wire. */
internal object TvPairingWire {
    enum class Transfer(val protocol: String, val sender: String, val receiver: String, val maxBytes: Int) {
        TV("MCRF-TV/2", "phone", "tv", 16 * 1024 * 1024),
        CONFIG("MCRF-SHARE/1", "share-sender", "share-receiver", ConfigShare.MAX_LINK_CHARS);

        fun accepts(value: String): Boolean {
            if (value.length > maxBytes) return false
            if (this == TV) return value.isNotBlank()
            return value.startsWith(ConfigShare.LINK_PREFIX) &&
                value.length > ConfigShare.LINK_PREFIX.length &&
                (ConfigShare.LINK_PREFIX.length until value.length).all { index ->
                    val char = value[index]
                    char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '-' || char == '_'
                }
        }
    }
    private val random = SecureRandom()

    fun newCode(): String = random.nextInt(1_000_000).toString().padStart(6, '0')

    fun exchange(socket: Socket, code: String, outgoing: String?, transfer: Transfer = Transfer.TV): String? {
        require(code.length == 6 && code.all { it in '0'..'9' })
        require(outgoing == null || transfer.accepts(outgoing))
        val protocol = transfer.protocol
        socket.soTimeout = 8_000
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        val sender = outgoing != null
        val pin = code.toCharArray()
        val participant = try {
            JPAKEParticipant(if (sender) transfer.sender else transfer.receiver, pin)
        } finally {
            pin.fill('\u0000')
        }
        val remote = if (sender) transfer.receiver else transfer.sender

        fun write(vararg values: BigInteger) {
            values.forEach { value ->
                val bytes = value.toByteArray()
                output.writeShort(bytes.size)
                output.write(bytes)
            }
            output.flush()
        }
        fun read(): BigInteger {
            val size = input.readUnsignedShort()
            require(size in 1..512)
            return BigInteger(ByteArray(size).also { input.readFully(it) })
        }
        fun proof() = arrayOf(read(), read())

        output.writeInt(protocol.hashCode())
        output.flush()
        require(input.readInt() == protocol.hashCode())
        val first = participant.createRound1PayloadToSend()
        write(first.gx1, first.gx2, *first.knowledgeProofForX1, *first.knowledgeProofForX2)
        participant.validateRound1PayloadReceived(JPAKERound1Payload(remote, read(), read(), proof(), proof()))
        val second = participant.createRound2PayloadToSend()
        write(second.a, *second.knowledgeProofForX2s)
        participant.validateRound2PayloadReceived(JPAKERound2Payload(remote, read(), proof()))
        val material = participant.calculateKeyingMaterial()
        write(participant.createRound3PayloadToSend(material).macTag)
        participant.validateRound3PayloadReceived(JPAKERound3Payload(remote, read()), material)

        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(protocol.toByteArray(Charsets.US_ASCII))
        val key = digest.digest(material.toByteArray())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val nonce = ByteArray(12)
        fun acknowledgment(payload: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            update("$protocol received".toByteArray(Charsets.US_ASCII))
            doFinal(payload)
        }
        try {
            if (outgoing != null) {
                val bytes = outgoing.toByteArray(Charsets.UTF_8)
                require(bytes.size in 1..transfer.maxBytes)
                random.nextBytes(nonce)
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                val encrypted = try { cipher.doFinal(bytes) } finally { bytes.fill(0) }
                output.write(nonce)
                output.writeInt(encrypted.size)
                output.write(encrypted)
                output.flush()
                require(MessageDigest.isEqual(acknowledgment(encrypted), ByteArray(32).also { input.readFully(it) }))
                return null
            }
            input.readFully(nonce)
            val size = input.readInt()
            require(size in 17..transfer.maxBytes + 16)
            val encrypted = ByteArray(size).also { input.readFully(it) }
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            val plain = cipher.doFinal(encrypted)
            val profile = try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(plain)).toString() }
                finally { plain.fill(0) }
            require(transfer.accepts(profile))
            output.write(acknowledgment(encrypted))
            output.flush()
            return profile
        } finally {
            key.fill(0)
        }
    }
}
