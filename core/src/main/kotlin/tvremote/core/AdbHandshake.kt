package tvremote.core

import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec

/** The opening exchange of an ADB connection, used only to find out whether a key is allowed. */
internal class AdbHandshake(host: String, port: Int, private val key: CubeKey) : AutoCloseable {
    private val socket = Socket()

    init {
        try {
            socket.connect(InetSocketAddress(host, port), 3000)
            socket.soTimeout = 5000
        } catch (e: IOException) {
            socket.close()
            throw IOException("The Cube's ADB service did not answer. Turn on ADB Debugging in its Developer Options", e)
        }
    }

    /**
     * True if the Cube already allows this key. Otherwise, [offerKey] makes the TV ask about it, and
     * the caller has to keep this connection open.
     */
    fun authenticate(offerKey: Boolean): Boolean {
        send("CNXN", 0x01000000, 4096, "host::\u0000".toByteArray())
        val challenge = read()
        if (challenge.command == "CNXN") return true
        if (challenge.command != "AUTH") throw IOException("The Cube sent an unexpected ADB reply")
        send("AUTH", SIGNATURE, 0, sign(challenge.payload))
        if (read().command == "CNXN") return true
        if (offerKey) send("AUTH", PUBLIC_KEY, 0, key.publicKey)
        return false
    }

    /** ADB treats its challenge as a SHA-1 digest that has already been computed. */
    private fun sign(challenge: ByteArray): ByteArray = Signature.getInstance("NONEwithRSA").run {
        initSign(KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key.privateKey)))
        update(SHA1_DIGEST_INFO + challenge)
        sign()
    }

    private fun send(command: String, arg0: Int, arg1: Int, payload: ByteArray) {
        val name = ByteBuffer.wrap(command.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int
        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(name).putInt(arg0).putInt(arg1).putInt(payload.size)
            .putInt(payload.sumOf { it.toInt() and 0xFF }).putInt(name.inv())
        socket.getOutputStream().write(header.array() + payload)
    }

    private class Message(val command: String, val payload: ByteArray)

    private fun read(): Message {
        val input = DataInputStream(socket.getInputStream())
        val header = ByteArray(HEADER_SIZE).also(input::readFully)
        val size = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
        if (size !in 0..MAX_PAYLOAD) throw IOException("The Cube sent an unexpected ADB reply")
        return Message(String(header, 0, 4), ByteArray(size).also(input::readFully))
    }

    override fun close() = socket.close()

    private companion object {
        const val HEADER_SIZE = 24
        const val MAX_PAYLOAD = 1 shl 20
        const val SIGNATURE = 2
        const val PUBLIC_KEY = 3
        val SHA1_DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )
    }
}
