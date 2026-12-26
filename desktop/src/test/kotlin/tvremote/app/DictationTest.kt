package tvremote.app

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import tvremote.core.Gemini

@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DictationTest {
    private val log = CopyOnWriteArrayList<String>()
    private var sample: Byte = 20
    private var micProblem: String? = null
    private var ownSpeech: Speech? = null
    private var key = true
    @Volatile private var requests = 0
    private val main = newSingleThreadContext("main")
    private val scope = CoroutineScope(main + SupervisorJob())

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            exchange.requestBody.readBytes()
            requests++
            val reply = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"watch the office"}]}}]}""".toByteArray()
            exchange.sendResponseHeaders(200, reply.size.toLong())
            exchange.responseBody.use { it.write(reply) }
        }
        start()
    }

    private val platform = object : Platform by DesktopPlatform(File("build/none"), TestLock) {
        override val speech get() = ownSpeech
        override val microphone = object : Microphone {
            override fun open(): Recording {
                micProblem?.let { throw IOException(it) }
                log += "open"
                return object : Recording {
                    override fun read(buffer: ByteArray): Int {
                        Thread.sleep(10)
                        buffer.fill(sample)
                        return buffer.size
                    }
                    override fun close() { log += "close" }
                }
            }
        }
        override fun playCue(start: Boolean) { log += "cue $start" }
    }
    private val dictation = Dictation(scope, platform, { if (key) Gemini("k", "http://127.0.0.1:${server.address.port}") {} else null }, { listOf("Stremio") })

    @AfterTest
    fun stop() {
        scope.cancel()
        main.close()
        server.stop(0)
    }

    private fun hold(millis: Long = 200) = runBlocking {
        withContext(main) { dictation.start() }
        delay(millis)
        val levels = dictation.state.value.levels
        withContext(main) { dictation.stop() }
        withTimeout(5000) { dictation.state.first { !it.listening && !it.writing } }
        levels
    }

    @Test
    fun `records while held and writes it out`() {
        val levels = hold()
        assertEquals("watch the office", dictation.heard.value!!.text)
        assertTrue(levels.size > 5 && levels.all { it > 0.3f })
        assertEquals(listOf("open", "cue true", "close", "cue false"), log)
        assertNull(dictation.state.value.problem)
    }

    @Test
    fun `a new recording replaces the last one`() = runBlocking {
        withContext(main) { dictation.start() }
        delay(100)
        hold()
        delay(200)
        assertEquals(1, dictation.heard.value!!.id)
        assertEquals(2, log.count { it == "close" })
    }

    @Test
    fun `explains what went wrong`() {
        fun problem(change: () -> Unit): String { change(); hold(); return dictation.state.value.problem!! }
        assertTrue("Connect Gemini" in problem { key = false })
        assertTrue("silent" in problem { sample = 0 })
        assertEquals("No mic", problem { micProblem = "No mic" })
        micProblem = null
        sample = 20
        hold(30)
        assertTrue("Hold the microphone" in dictation.state.value.problem!!)
    }

    @Test
    fun `never sends the recording to Gemini where the device writes out speech`() {
        var fail = false
        val heard = CopyOnWriteArrayList<Int>()
        ownSpeech = object : Speech {
            override fun listen(names: List<String>) = object : Speech.Session {
                override val text = "mute"
                override fun hear(sound: ByteArray) { heard += sound.size }
                override suspend fun finish(): String { delay(50); if (fail) throw IOException("no"); return "mute it" }
                override fun cancel() { log += "cancel" }
            }
        }
        hold()
        assertEquals(Heard(0, "mute it", true), dictation.heard.value)
        assertTrue(heard.size > 5 && "cancel" in log)
        fail = true
        hold()
        assertEquals("", dictation.heard.value!!.text)
        assertEquals("no", dictation.state.value.problem)
        ownSpeech = object : Speech { override fun listen(names: List<String>) = throw IOException("too old") }
        hold()
        assertEquals("too old", dictation.state.value.problem)
        assertEquals(0, requests)
    }

    @Test
    fun `makes sound files and measures loudness`() {
        val wav = Dictation.wav(byteArrayOf(1, 2))
        assertEquals(46, wav.size)
        assertContentEquals("RIFF".toByteArray(), wav.copyOf(4))
        assertEquals(0f, Dictation.level(ByteArray(100)))
        assertEquals(1f, Dictation.level(ByteBuffer.allocate(4).putInt(0xFF7FFF7F.toInt()).array()))
        assertTrue(Dictation.cue(true).size < SAMPLE_RATE * 2 / 5)
    }
}
