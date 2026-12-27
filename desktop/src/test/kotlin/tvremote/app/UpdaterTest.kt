package tvremote.app

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import tvremote.core.Updates

class UpdaterTest {
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private var checks = 0
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val app = "app".toByteArray()
            val body = if (exchange.requestURI.path.endsWith("txt")) {
                checks++
                val hash = MessageDigest.getInstance("SHA-256").digest(app).joinToString("") { "%02x".format(it) }
                val list = """{"version":"2.0","android":[{"name":"a.apk","size":3,"sha256":"$hash"}]}"""
                val signature = Signature.getInstance("SHA256withRSA").run {
                    initSign(keys.private)
                    update(list.toByteArray())
                    sign()
                }
                "${Base64.getEncoder().encodeToString(signature)}\n$list".toByteArray()
            } else app
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }
    private val folder: File = Files.createTempDirectory("update").toFile()
    private val installs = mutableListOf<Boolean>()
    private var time = 0L

    private inner class Phone(override val version: String, override var allowed: Boolean, val result: NotInstalled = NotInstalled(null)) : Installer {
        var asked = 0
        override val kind = "android"
        override fun askToAllow() { asked++ }
        override suspend fun install(files: List<File>, quiet: Boolean): NotInstalled {
            assertEquals("app", files.single().readText())
            installs += quiet
            return result
        }
    }

    private fun updater(phone: Phone) = Updater(
        CoroutineScope(Dispatchers.Unconfined), phone, folder,
        Updates("http://127.0.0.1:${server.address.port}", Base64.getEncoder().encodeToString(keys.public.encoded)), { time },
    )

    private fun Updater.settled() = runBlocking { withTimeout(5000) { state.first { !it.working } } }

    @AfterTest
    fun stop() {
        server.stop(0)
        folder.deleteRecursively()
    }

    @Test
    fun `installs quietly once nobody is looking`() {
        val updater = updater(Phone("1.0", allowed = true))
        updater.appHidden(idle = true)
        updater.appShown()
        val state = updater.settled()
        assertEquals("2.0", state.ready)
        assertFalse(state.needsTap)
        updater.appHidden(idle = false)
        assertEquals(emptyList(), installs)
        updater.appHidden(idle = true)
        assertEquals(listOf(true), installs)
        // Android wanted a tap after all, so it asks and doesn't keep trying.
        assertTrue(updater.settled().needsTap)
        updater.appHidden(idle = true)
        assertEquals(1, installs.size)
    }

    @Test
    fun `asks for the setting first and goes on after it`() {
        val phone = Phone("1.0", allowed = false)
        val updater = updater(phone)
        updater.appShown()
        assertTrue(updater.settled().needsTap)
        updater.appHidden(idle = true)
        updater.install()
        assertEquals(1, phone.asked)
        assertEquals(emptyList(), installs)
        phone.allowed = true
        updater.appShown()
        assertEquals(listOf(false), installs)
    }

    @Test
    fun `checks once an hour and says so only when asked`() {
        val updater = updater(Phone("2.0", allowed = true))
        updater.appShown()
        assertNull(updater.settled().message)
        updater.appShown()
        assertEquals(1, checks)
        time += 2 * 60 * 60 * 1000
        updater.appShown()
        updater.settled()
        assertEquals(2, checks)
        updater.check()
        assertEquals("This is the newest version", updater.settled().message)
        server.stop(0)
        updater.check()
        assertTrue("couldn't check" in updater.settled().message!!)
        assertNull(updater.state.value.ready)
    }

    @Test
    fun `shows why an update failed`() {
        val updater = updater(Phone("1.0", allowed = true, result = NotInstalled("No room")))
        updater.appShown()
        updater.settled()
        updater.install()
        assertEquals("No room", updater.settled().message)
        assertEquals("2.0", updater.state.value.ready)
    }

    @Test
    fun `a dismissed notice comes back with the next check`() {
        val updater = updater(Phone("1.0", allowed = true))
        updater.appShown()
        assertFalse(updater.settled().dismissed)
        updater.dismiss()
        updater.appShown()
        assertTrue(updater.settled().dismissed)
        time += 61 * 60 * 1000L
        updater.appShown()
        assertFalse(runBlocking { withTimeout(5000) { updater.state.first { !it.working } } }.dismissed)
        updater.dismiss()
        updater.appHidden(idle = true)
        assertEquals(listOf(true), installs)
    }
}
