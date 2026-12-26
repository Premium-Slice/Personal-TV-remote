package tvremote.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class HubInfo(val host: String, val mac: String, val type: Int, val name: String, val locked: Boolean)

/**
 * Local control of a Broadlink RM4 hub. Ported from python-broadlink 0.19.0 (MIT, Matthew Garrett).
 * The starting key is public and identical on every hub; the hub issues a private one at sign-in.
 */
class Broadlink(private val hub: HubInfo, private val port: Int = PORT) : Hub {
    private var key = START_KEY
    private var id = 0
    private var count = (0..0x7FFF).random()
    private var signedIn = false

    override fun send(code: TvCode) = send(code.packet())

    @Synchronized
    internal fun send(packet: ByteArray) {
        if (!signedIn) signIn()
        val command = le16(packet.size + 4) + byteArrayOf(2, 0, 0, 0) + packet
        try {
            request(0x6A, command)
        } catch (e: HubRefused) {
            // The hub issues a new key when it restarts, so sign in again once. It refused the
            // packet, which means nothing was transmitted and repeating it is safe.
            signIn()
            request(0x6A, command)
        }
    }

    @Synchronized
    fun signIn() {
        key = START_KEY
        id = 0
        signedIn = false
        val hello = ByteArray(0x50)
        for (i in 0x04 until 0x14) hello[i] = 0x31
        hello[0x1E] = 1
        hello[0x2D] = 1
        "TV Remote".toByteArray().copyInto(hello, 0x30)
        val reply = request(0x65, hello)
        id = le32(reply, 0)
        key = reply.copyOfRange(4, 20)
        signedIn = true
    }

    private fun request(type: Int, payload: ByteArray): ByteArray {
        count = ((count + 1) or 0x8000) and 0xFFFF
        val header = ByteArray(0x38)
        MAGIC.copyInto(header)
        le16(hub.type).copyInto(header, 0x24)
        le16(type).copyInto(header, 0x26)
        le16(count).copyInto(header, 0x28)
        hub.mac.split(":").map { it.toInt(16).toByte() }.reversed().toByteArray().copyInto(header, 0x2A)
        le16(id).copyInto(header, 0x30)
        le16(id ushr 16).copyInto(header, 0x32)
        le16(checksum(payload)).copyInto(header, 0x34)
        val packet = header + crypt(Cipher.ENCRYPT_MODE, payload.copyOf((payload.size + 15) / 16 * 16))
        le16(checksum(packet)).copyInto(packet, 0x20)

        val reply = exchange(packet)
        if (reply.size < 0x38) throw IOException("The Broadlink hub sent an incomplete reply")
        val expected = u16(reply, 0x20)
        reply[0x20] = 0
        reply[0x21] = 0
        if (checksum(reply) != expected) throw IOException("The Broadlink hub sent a damaged reply")
        val error = u16(reply, 0x22)
        if (error != 0) throw HubRefused(error)
        return crypt(Cipher.DECRYPT_MODE, reply.copyOfRange(0x38, reply.size))
    }

    /** Sent once: a lost reply must not turn into a second button press. */
    private fun exchange(packet: ByteArray): ByteArray = DatagramSocket().use { socket ->
        socket.soTimeout = 3000
        socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName(hub.host), port))
        val buffer = DatagramPacket(ByteArray(2048), 2048)
        try {
            socket.receive(buffer)
        } catch (e: SocketTimeoutException) {
            throw IOException("The Broadlink hub did not answer", e)
        }
        buffer.data.copyOf(buffer.length)
    }

    private fun crypt(mode: Int, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/CBC/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(IV))
            doFinal(data)
        }

    class HubRefused(code: Int) :
        IOException("The Broadlink hub refused the request (code $code). Check that Lock device is off")

    companion object {
        const val PORT = 80
        private val MAGIC = hex("5aa5aa555aa5aa55")
        private val START_KEY = hex("097628343fe99e23765c1513accf8b02")
        private val IV = hex("562e17996d093d28ddb3ba695a2e6f58")

        /** Asks every hub on the network to identify itself. */
        fun discover(
            target: String = "255.255.255.255",
            port: Int = PORT,
            millis: Int = 4000,
            local: InetAddress? = null,
        ): List<HubInfo> = DatagramSocket(0, local).use { socket ->
            socket.broadcast = true
            val hello = ByteArray(0x30)
            local?.address?.reversedArray()?.copyInto(hello, 0x18)
            le16(socket.localPort).copyInto(hello, 0x1C)
            hello[0x26] = 6
            le16(checksum(hello)).copyInto(hello, 0x20)

            val found = linkedMapOf<String, HubInfo>()
            val end = System.nanoTime() + millis * 1_000_000L
            while (true) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                socket.send(DatagramPacket(hello, hello.size, InetAddress.getByName(target), port))
                val round = System.nanoTime() + minOf(left, 1000) * 1_000_000
                while (true) {
                    val wait = (round - System.nanoTime()) / 1_000_000
                    if (wait <= 0) break
                    socket.soTimeout = wait.toInt()
                    val reply = DatagramPacket(ByteArray(1024), 1024)
                    try {
                        socket.receive(reply)
                    } catch (e: SocketTimeoutException) {
                        break
                    }
                    if (reply.length >= 0x80) parse(reply)?.let { found[it.mac] = it }
                }
            }
            found.values.toList()
        }

        private fun parse(reply: DatagramPacket): HubInfo? {
            val data = reply.data
            val type = u16(data, 0x34)
            if (type !in RM4_TYPES) return null
            return HubInfo(
                host = reply.address.hostAddress ?: return null,
                mac = (0x3F downTo 0x3A).joinToString(":") { "%02x".format(data[it]) },
                type = type,
                name = String(data, 0x40, 0x3F).substringBefore('\u0000').ifBlank { "Broadlink hub" },
                locked = data[0x7F].toInt() != 0,
            )
        }

        // Every RM4 model in python-broadlink's list. Older hubs use a different packet layout.
        private val RM4_TYPES = setOf(
            0x51DA, 0x5209, 0x520C, 0x520D, 0x5211, 0x5212, 0x5216, 0x521C,
            0x6070, 0x610E, 0x610F, 0x62BC, 0x62BE, 0x6364, 0x648D, 0x6539,
            0x653A, 0x520B, 0x5213, 0x5218, 0x6026, 0x6184, 0x61A2, 0x649B,
            0x653C,
        )

        private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        private fun le16(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte())
        private fun u16(data: ByteArray, at: Int) =
            (data[at].toInt() and 0xFF) or ((data[at + 1].toInt() and 0xFF) shl 8)
        private fun le32(data: ByteArray, at: Int) = u16(data, at) or (u16(data, at + 2) shl 16)
        private fun checksum(data: ByteArray) = data.fold(0xBEAF) { sum, b -> sum + (b.toInt() and 0xFF) } and 0xFFFF
    }
}
