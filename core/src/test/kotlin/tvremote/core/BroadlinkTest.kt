package tvremote.core

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BroadlinkTest {
    private val hub = FakeHub()

    @AfterTest
    fun stop() = hub.close()

    private fun find() = Broadlink.discover("127.0.0.1", hub.port, 700, InetAddress.getByName("127.0.0.1")).single()

    @Test
    fun findsTheHub() {
        val info = find()
        assertEquals("Den", info.name)
        assertEquals("aa:bb:cc:dd:ee:ff", info.mac)
        assertEquals(0x649B, info.type)
        assertEquals(false, info.locked)
    }

    @Test
    fun sendsTheCodeThatWorkedInTheHardwareTest() {
        Broadlink(find(), hub.port).send(TvCode.POWER_ON)
        assertContentEquals(REFERENCE_POWER_ON, hub.received.single())
    }

    @Test
    fun signsInAgainAfterTheHubRestarts() {
        val broadlink = Broadlink(find(), hub.port)
        broadlink.send(TvCode.POWER_ON)
        hub.restart()
        broadlink.send(TvCode.POWER_OFF)
        assertEquals(2, hub.received.size)
    }

    @Test
    fun aLostReplyIsNotSentTwice() {
        val broadlink = Broadlink(find(), hub.port)
        broadlink.signIn()
        hub.silent = true
        assertFailsWith<java.io.IOException> { broadlink.send(TvCode.POWER_ON) }
        assertEquals(1, hub.received.size)
    }

    private companion object {
        // Made by python-broadlink with the code used in the hardware test.
        val REFERENCE_POWER_ON = "2602460089891133113311331111111111111111111111331133113311111111111111111111113311111111113311331111111111331111113311331111111111331133111111000be5".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}

/** Follows the hub side of python-broadlink's protocol notes. */
private class FakeHub : AutoCloseable {
    private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    val port get() = socket.localPort
    val received = java.util.Collections.synchronizedList(mutableListOf<ByteArray>())
    @Volatile var silent = false
    @Volatile private var session: ByteArray? = null

    private val worker = thread(isDaemon = true) {
        try {
            while (true) {
                val packet = DatagramPacket(ByteArray(2048), 2048)
                socket.receive(packet)
                answer(packet.data.copyOf(packet.length))?.let {
                    socket.send(DatagramPacket(it, it.size, packet.socketAddress))
                }
            }
        } catch (e: java.net.SocketException) {
            // closed
        }
    }

    fun restart() {
        session = null
    }

    private fun answer(data: ByteArray): ByteArray? {
        if (data.size == 0x30) {
            val reply = ByteArray(0x80)
            reply[0x34] = 0x9B.toByte()
            reply[0x35] = 0x64
            "ffeeddccbbaa".chunked(2).map { it.toInt(16).toByte() }.toByteArray().copyInto(reply, 0x3A)
            "Den".toByteArray().copyInto(reply, 0x40)
            return sign(reply)
        }
        val header = ByteArray(0x38)
        if (data[0x26].toInt() == 0x65) {
            val hello = crypt(Cipher.DECRYPT_MODE, START, data.copyOfRange(0x38, data.size))
            check(hello[0x1E].toInt() == 1)
            val key = ByteArray(16) { (it * 7).toByte() }
            session = key
            return sign(header + crypt(Cipher.ENCRYPT_MODE, START, byteArrayOf(5, 0, 0, 0) + key + ByteArray(12)))
        }
        val key = session
        if (key == null) {
            header[0x22] = 0xF9.toByte()
            header[0x23] = 0xFF.toByte()
            return sign(header)
        }
        check(data[0x30].toInt() == 5)
        val body = crypt(Cipher.DECRYPT_MODE, key, data.copyOfRange(0x38, data.size))
        val length = (body[0].toInt() and 0xFF) or (body[1].toInt() shl 8)
        check(body[2].toInt() == 2)
        received += body.copyOfRange(6, length + 2)
        return if (silent) null else sign(header + crypt(Cipher.ENCRYPT_MODE, key, ByteArray(16)))
    }

    private fun sign(reply: ByteArray): ByteArray {
        val sum = reply.fold(0xBEAF) { a, b -> a + (b.toInt() and 0xFF) }
        reply[0x20] = sum.toByte()
        reply[0x21] = (sum shr 8).toByte()
        return reply
    }

    private fun crypt(mode: Int, key: ByteArray, data: ByteArray) = Cipher.getInstance("AES/CBC/NoPadding").run {
        init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(IV))
        doFinal(data)
    }

    override fun close() = socket.close()

    private companion object {
        val START = "097628343fe99e23765c1513accf8b02".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val IV = "562e17996d093d28ddb3ba695a2e6f58".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
