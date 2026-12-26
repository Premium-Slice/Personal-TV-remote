package tvremote.core

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class YouTubeTest {
    private var status = 200
    private var answer = ""
    private var asked = ""
    private var sentKey: String? = null
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            asked = exchange.requestURI.toString()
            sentKey = exchange.requestHeaders.getFirst("x-goog-api-key")
            val head = exchange.requestMethod == "HEAD"
            val reply = answer.toByteArray()
            exchange.sendResponseHeaders(status, if (head || reply.isEmpty()) -1 else reply.size.toLong())
            if (!head) exchange.responseBody.use { it.write(reply) }
            exchange.close()
        }
        start()
    }
    private val address = "http://127.0.0.1:${server.address.port}"
    private val youTube = YouTube("secret", address, address)

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun findsVideos() {
        answer = """{"items":[
            {"id":{"videoId":"bad'id"},"snippet":{"title":"x","channelTitle":"y"}},
            {"id":{"videoId":"EwTZ2xpQwpA"},"snippet":{"title":"&quot;Chocolate Rain&quot; &amp; More","channelTitle":"TayZonday"}}]}"""
        assertEquals(listOf(Video("EwTZ2xpQwpA", "\"Chocolate Rain\" & More", "TayZonday")), youTube.search("rain & snow"))
        assertTrue("q=rain+%26+snow" in asked && "secret" !in asked)
        assertEquals("secret", sentKey)
        youTube.search("nbc", live = true)
        assertTrue("type=video&eventType=live&" in asked)
    }

    @Test
    fun findsAChannel() {
        val id = "UC" + "a".repeat(22)
        answer = """{"items":[{"id":{"channelId":"UC/../x"},"snippet":{"title":"bad"}},{"id":{"channelId":"$id"},"snippet":{"title":"Wolfey VGC"}}]}"""
        assertEquals(VideoChannel(id, "Wolfey VGC"), youTube.findChannel("wolfe vgc"))
        assertTrue("type=channel" in asked)
    }

    @Test
    fun explainsProblems() {
        status = 403
        for ((reason, words) in listOf("SERVICE_DISABLED" to "step 1", "API_KEY_SERVICE_BLOCKED" to "step 2", "quotaExceeded" to "used up", "" to "accept")) {
            answer = """{"error":{"details":[{"reason":"$reason"}]}}"""
            assertTrue(words in assertFailsWith<IOException> { youTube.check() }.message!!, reason)
        }
    }

    @Test
    fun checksChannels() {
        assertTrue(youTube.hasChannel("MrBeast"))
        assertEquals("/@MrBeast", asked)
        status = 404
        assertTrue(!youTube.hasChannel("nobody99"))
    }
}
