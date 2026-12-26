package tvremote.core

import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FireTvTest {
    private val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var verifications = 0
    private val servers = mutableListOf<HttpServer>()

    @AfterTest
    fun stop() = servers.forEach { it.stop(0) }

    private fun cube(port: Int = 0): Int {
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", port), 0)
        server.httpsConfigurator = HttpsConfigurator(selfSigned())
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            requests += "${exchange.requestMethod} ${exchange.requestURI} $body".trim()
            val pin = "/pin/" in exchange.requestURI.path
            val allowed = exchange.requestHeaders.getFirst("X-Api-Key") == "0987654321" &&
                (pin || exchange.requestHeaders.getFirst("X-Client-Token") == "zBMBFhY")
            val reply = when {
                !allowed -> "{}"
                exchange.requestURI.path.endsWith("verify") ->
                    if (verifications++ == 0) """{"description":"OK"}""" else """{"description":"zBMBFhY"}"""
                else -> """{"description":"OK"}"""
            }.toByteArray()
            exchange.sendResponseHeaders(if (allowed) 200 else 403, reply.size.toLong())
            exchange.responseBody.use { it.write(reply) }
        }
        server.start()
        servers += server
        return server.address.port
    }

    private fun selfSigned(): SSLContext {
        val file = File.createTempFile("cube", ".p12").also { it.delete() }
        val exit = ProcessBuilder(
            "${System.getProperty("java.home")}/bin/keytool", "-genkeypair", "-alias", "x", "-keyalg", "RSA",
            "-dname", "CN=cube", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", "secret",
        ).redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor()
        check(exit == 0)
        val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, "secret".toCharArray()) } }
        file.delete()
        val keys = KeyManagerFactory.getInstance("SunX509").apply { init(store, "secret".toCharArray()) }
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
    }

    @Test
    fun answeringIsNotTheSameAsBeingPaired() {
        val port = cube()
        val stranger = FireTv("127.0.0.1", "wrong", port = port)
        assertTrue(stranger.isAwake())
        assertFalse(stranger.acceptsPairing())
        assertTrue(FireTv("127.0.0.1", "zBMBFhY", port = port).acceptsPairing())
    }

    @Test
    fun pairsThenPresses() {
        val cube = FireTv("127.0.0.1", port = cube())
        cube.showPin("TV Remote")
        assertEquals("zBMBFhY", cube.confirmPin("1234"))
        assertNotNull(cube.certificate)
        cube.press(CubeButton.VOLUME_UP)
        cube.press(CubeButton.OK)
        cube.playPause()
        cube.skip(forward = false)
        assertTrue(cube.isAwake())
        assertEquals(
            listOf(
                """POST /v1/FireTV/pin/display {"friendlyName":"TV Remote"}""",
                """POST /v1/FireTV/pin/verify {"pin":"1234"}""",
                """POST /v1/FireTV/pin/verify {"pin":"1234"}""",
                "POST /v1/FireTV?action=volume_up",
                """POST /v1/FireTV?action=select {"keyActionType":"keyDown"}""",
                """POST /v1/FireTV?action=select {"keyActionType":"keyUp"}""",
                "POST /v1/media?action=play",
                """POST /v1/media?action=scan {"direction":"back","durationInSeconds":"10","speed":"1"}""",
                "GET /v1/FireTV/status",
            ),
            requests.toList(),
        )
    }

    @Test
    fun refusesADifferentCertificate() {
        val port = cube()
        val cube = FireTv("127.0.0.1", "zBMBFhY", pinnedCertificate = "00", port = port)
        assertFailsWith<IOException> { cube.press(CubeButton.HOME) }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun reportsLostPairing() {
        assertFailsWith<FireTv.NotPaired> { FireTv("127.0.0.1", "wrong", port = cube()).press(CubeButton.HOME) }
    }

    @Test
    fun wakesAndIdentifies() {
        val wake = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        wake.createContext("/apps/FireTVRemote") { exchange ->
            requests += "wake ${exchange.requestMethod}"
            val reply = "<service><name>FireTVRemote</name></service>".toByteArray()
            exchange.sendResponseHeaders(200, reply.size.toLong())
            exchange.responseBody.use { it.write(reply) }
        }
        wake.start()
        servers += wake
        assertTrue(FireTv.isFireTv("127.0.0.1", wake.address.port))
        assertTrue(FireTv("127.0.0.1", "zBMBFhY", port = cube(), wakePort = wake.address.port).wake())
        assertTrue("wake POST" in requests)
        assertFalse(FireTv.isFireTv("127.0.0.1", 1))
    }

    @Test
    fun aRefusedPressStartsTheServiceAndIsSentOnce() {
        val port = java.net.ServerSocket(0).use { it.localPort }
        val waker = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        waker.createContext("/") { exchange ->
            cube(port)
            exchange.sendResponseHeaders(201, -1)
            exchange.close()
        }
        waker.start()
        servers += waker
        FireTv("127.0.0.1", "zBMBFhY", port = port, wakePort = waker.address.port).press(CubeButton.VOLUME_DOWN)
        assertEquals(1, requests.count { "volume_down" in it })
    }
}
