package tvremote.core

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdatesTest {
    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val app = ByteArray(200_000) { (it * 7).toByte() }
    private val served = mutableMapOf<String, ByteArray>()
    private val asked = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            asked += exchange.requestURI.path
            val body = served[exchange.requestURI.path]
            exchange.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
            body?.let { exchange.responseBody.use { out -> out.write(it) } }
            exchange.close()
        }
        start()
    }
    private val updates = Updates("http://127.0.0.1:${server.address.port}", Base64.getEncoder().encodeToString(keys.public.encoded))
    private val folder: File = Files.createTempDirectory("update").toFile()

    @AfterTest
    fun stop() {
        server.stop(0)
        folder.deleteRecursively()
    }

    private fun publish(version: String, name: String = "app.apk", change: (String) -> String = { it }) {
        val hash = MessageDigest.getInstance("SHA-256").digest(app).joinToString("") { "%02x".format(it) }
        val content = """{"version":"$version","android":[{"name":"$name","size":${app.size},"sha256":"$hash"}]}"""
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update(content.toByteArray())
            Base64.getEncoder().encodeToString(sign())
        }
        served["/latest/download/update.txt"] = "$signature\n${change(content)}".toByteArray()
        served["/download/v$version/app.apk"] = app
    }

    @Test
    fun findsAndDownloadsNewVersions() {
        publish("1.10.0")
        File(folder, "old.apk").writeText("old")
        val update = updates.find("1.9.3", "android")!!
        assertEquals("1.10.0", update.version)
        assertContentEquals(app, updates.download(update, folder).single().readBytes())
        assertEquals(listOf("app.apk"), folder.list()!!.toList())
        // What is there already isn't fetched twice.
        asked.clear()
        updates.download(update, folder)
        assertEquals(emptyList(), asked)
    }

    @Test
    fun ignoresOldVersionsAndOtherDevices() {
        publish("1.2.0")
        assertNull(updates.find("1.2.0", "android"))
        assertNull(updates.find("1.3.0", "android"))
        assertNull(updates.find("1.1.0", "windows"))
    }

    @Test
    fun refusesChangedLists() {
        publish("2.0.0") { it.replace("2.0.0", "3.0.0") }
        assertTrue("signed" in assertFailsWith<IOException> { updates.find("1.0.0", "android") }.message!!)
        served["/latest/download/update.txt"] = "nonsense".toByteArray()
        assertFailsWith<IOException> { updates.find("1.0.0", "android") }
        publish("2.0.0", name = "../../evil.apk")
        assertFailsWith<IOException> { updates.find("1.0.0", "android") }
        // The app's real key doesn't accept lists that were signed with another one.
        publish("2.0.0")
        assertFailsWith<IOException> { Updates("http://127.0.0.1:${server.address.port}").find("1.0.0", "android") }
    }

    @Test
    fun refusesChangedFiles() {
        publish("2.0.0")
        val update = updates.find("1.0.0", "android")!!
        for (wrong in listOf(app.copyOf().also { it[5]++ }, app.copyOf(100), app + app)) {
            served["/download/v2.0.0/app.apk"] = wrong
            assertFailsWith<IOException> { updates.download(update, folder) }
            assertFalse(File(folder, "app.apk").exists())
        }
    }

    @Test
    fun comparesVersionsAsNumbers() {
        assertTrue(Updates.isNewer("0.10", "0.9.9"))
        assertTrue(Updates.isNewer("0.7.1", "0.7"))
        assertFalse(Updates.isNewer("0.7.0", "0.7"))
        assertFalse(Updates.isNewer("0.8-beta", "0.7"))
        assertFalse(Updates.isNewer("0.6.9", "0.7.0"))
    }
}
