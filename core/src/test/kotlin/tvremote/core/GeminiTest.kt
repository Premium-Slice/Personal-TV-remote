package tvremote.core

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

class GeminiTest {
    private var status = 200
    private var answer = ""
    private val asked = mutableListOf<String>()
    private var failures = 0
    private var failure = 503
    private var sent = ""
    private var sentKey: String? = null
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            asked += exchange.requestURI.path.substringAfterLast('/').substringBefore(':')
            sent = exchange.requestBody.readBytes().decodeToString()
            sentKey = exchange.requestHeaders.getFirst("x-goog-api-key")
            val reply = answer.toByteArray()
            exchange.sendResponseHeaders(if (asked.size <= failures) failure else status, reply.size.toLong())
            exchange.responseBody.use { it.write(reply) }
        }
        start()
    }
    private val gemini = Gemini("secret", "http://127.0.0.1:${server.address.port}") {}

    @AfterTest
    fun stop() = server.stop(0)

    private fun steps(vararg steps: String, reply: String = "", finish: String = "STOP") {
        val text = JSONObject().put("steps", JSONArray("[${steps.joinToString()}]")).put("reply", reply).toString()
        val content = JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))
        answer = JSONObject()
            .put("candidates", JSONArray().put(JSONObject().put("finishReason", finish).put("content", content)))
            .toString()
    }

    @Test
    fun readsSteps() {
        steps(
            """{"action":"search_stremio","text":"The Office","times":1}""",
            """{"action":"watch_title","text":"Fargo","kind":"movie","year":1996,"season":0,"episode":0,"times":1}""",
            """{"action":"volume_down","text":"","times":3}""",
            """{"action":"watch_channel","text":"31.1","times":1}""",
        )
        assertEquals(
            listOf(Action.SearchStremio("The Office"), Action.WatchTitle("Fargo", Kind.MOVIE, 1996), Action.Press(Button.VOLUME_DOWN, 3), Action.WatchChannel("31-1")),
            gemini.plan("wach teh ofice", Channels("FOX 31-1")).steps,
        )
        assertEquals("secret", sentKey)
        assertTrue("wach teh ofice" in sent && "FOX: 31-1" in sent)
        assertTrue("secret" !in sent)
    }

    @Test
    fun writesOutSpeech() {
        fun says(part: String) { answer = """{"candidates":[{"finishReason":"STOP","content":{"parts":[$part]}}]}""" }
        says("""{"text":" Watch The Office\n"}""")
        assertEquals("Watch The Office", gemini.transcribe(byteArrayOf(1, 2, 3), listOf("Stremio")))
        val body = JSONObject(sent)
        val audio = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData")
        assertEquals("AQID" to "audio/wav", audio.getString("data") to audio.getString("mimeType"))
        assertEquals("Stremio", body.getJSONObject("generationConfig").getJSONObject("audioTranscriptionConfig").getJSONArray("customVocabulary").getString(0))
        assertEquals(listOf("gemini-3.5-transcribe"), asked)
        answer = """{"candidates":[{"finishReason":"STOP","content":{"role":"model"}}]}"""
        assertEquals("", gemini.transcribe(byteArrayOf(1), emptyList()))
    }

    @Test
    fun usesAnotherModelForSpeechWhenBusy() {
        answer = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"mute"}]}}]}"""
        failures = 1
        failure = 503
        assertEquals("mute", gemini.transcribe(byteArrayOf(1), listOf("Stremio")))
        assertEquals(listOf("gemini-3.5-transcribe", "gemini-3.5-flash-lite"), asked)
        assertTrue("Stremio" in sent && "inlineData" in sent)
    }

    @Test
    fun knowsTheCubesChannels() {
        steps("""{"action":"watch_cube_channel","text":"NBC News Now"}""", """{"action":"watch_live_stream","text":"NBC News"}""", """{"action":"wrong_channel","text":""}""")
        assertEquals(
            listOf(Action.WatchCubeChannel("NBC News Now"), Action.WatchLiveStream("NBC News"), Action.WrongCubeChannel),
            gemini.plan("x", Channels(), CubeChannels()).steps,
        )
        assertTrue("Yahoo Finance Live" in sent)
    }

    @Test
    fun refusesWhatIsNotOnTheList() {
        for (bad in listOf(
            """{"action":"shell","text":"reboot","times":1}""",
            """{"action":"digit_1","text":"","times":1}""",
            """{"action":"watch_channel","text":"FOX","times":1}""",
            """{"action":"search_stremio","text":" ","times":1}""",
            """{"text":"","times":1}""",
        )) {
            steps("""{"action":"mute","text":"","times":1}""", bad)
            assertFailsWith<IOException>(bad) { gemini.plan("x", Channels()) }
        }
        steps(*Array(9) { """{"action":"mute","text":"","times":1}""" })
        assertFailsWith<IOException> { gemini.plan("x", Channels()) }
        steps("""{"action":"mute","text":"","times":1}""", finish = "MAX_TOKENS")
        assertFailsWith<IOException> { gemini.plan("x", Channels()) }
    }

    @Test
    fun remembersEarlierRequests() {
        steps("""{"action":"watch_title","text":"The Dark Knight","kind":"movie","year":2008}""")
        val past = Past("play batman begins", listOf(Action.WatchTitle("Batman Begins", Kind.MOVIE, 2005)))
        assertEquals(listOf(Action.WatchTitle("The Dark Knight", Kind.MOVIE, 2008)), gemini.plan("the sequel", Channels(), past = listOf(past)).steps)
        gemini.plan("any", Channels(), past = listOf(past, Past("cooking channel", emptyList(), "It isn't in the list.")))
        assertTrue("you answered: It isn't in the list." in sent)
        assertTrue("play batman begins" in sent && "Batman Begins" in sent && "New request:" in sent)
    }

    @Test
    fun tellsGeminiWhatFailed() {
        steps("""{"action":"power_off","text":""}""")
        gemini.plan("ok", Channels(), past = listOf(Past("christmas parade live tv", emptyList(), "dropped", failed = true)))
        assertTrue("christmas parade live tv => failed before you could answer it" in sent && "Local time: " in sent)
    }

    @Test
    fun aDroppedConnectionIsExplained() {
        server.stop(0)
        assertTrue("dropped" in assertFailsWith<IOException> { gemini.plan("x", Channels()) }.message!!)
    }

    @Test
    fun understandsChannelsGivenByName() {
        val channels = Channels("Arizona Weather / Weather 3-5\nFOX 31-1")
        for ((text, action) in mapOf(
            "3-5" to Action.WatchChannel("3-5"),
            "Arizona Weather" to Action.WatchChannel("3-5"),
            "Arizona Weather / Weather: 3-5" to Action.WatchChannel("3-5"),
            "WeatherNation" to Action.WatchCubeChannel("WeatherNation"),
        )) {
            steps("""{"action":"watch_channel","text":"$text"}""")
            assertEquals(listOf(action), gemini.plan("weather channel", channels, CubeChannels()).steps, text)
        }
        steps("""{"action":"watch_channel","text":"Made Up 99-9"}""")
        assertTrue("Made Up" in assertFailsWith<IOException> { gemini.plan("x", channels, CubeChannels()) }.message!!)
    }

    @Test
    fun readsVideosAndChannels() {
        steps(
            """{"action":"play_video","text":"Chocolate Rain Tay Zonday","handle":"","times":1}""",
            """{"action":"open_video_channel","text":"MrBeast","handle":"@MrBeast","times":1}""",
            """{"action":"open_video_channel","text":"Wolfey VGC","handle":"","times":1}""",
        )
        assertEquals(
            listOf(Action.PlayVideo("Chocolate Rain Tay Zonday"), Action.OpenVideoChannel("MrBeast", "MrBeast"), Action.OpenVideoChannel("Wolfey VGC")),
            gemini.plan("x", Channels()).steps,
        )
        steps(
            """{"action":"go_to_time","text":"","seconds":60,"times":1}""",
            """{"action":"skip_time","text":"","seconds":-30,"times":1}""",
            """{"action":"find_moment","text":"where he sings","seconds":0,"times":1}""",
        )
        assertEquals(
            listOf(Action.GoToTime(60), Action.SkipTime(-30), Action.FindMoment("where he sings")),
            gemini.plan("x", Channels()).steps,
        )
        steps("""{"action":"open_video_channel","text":"x","handle":"a/b?c=d","times":1}""")
        assertFailsWith<IOException> { gemini.plan("x", Channels()) }
    }

    @Test
    fun findsMoments() {
        val video = Video("EwTZ2xpQwpA", "Chocolate Rain", "TayZonday")
        fun reply(json: String) {
            val content = JSONObject().put("parts", JSONArray().put(JSONObject().put("text", json)))
            answer = JSONObject().put("candidates", JSONArray().put(JSONObject().put("finishReason", "STOP").put("content", content))).toString()
        }
        reply("""{"found":true,"time":"03:41"}""")
        assertEquals(221, gemini.moment(video, "where he breathes"))
        assertTrue("watch?v=EwTZ2xpQwpA" in sent && "where he breathes" in sent)
        reply("""{"found":true,"time":"1:00:05"}""")
        assertEquals(3605, gemini.moment(video, "x"))
        reply("""{"found":false,"time":"00:00"}""")
        assertEquals(null, gemini.moment(video, "x"))
        reply("""{"found":true,"time":"soon; reboot"}""")
        assertFailsWith<IOException> { gemini.moment(video, "x") }
    }

    @Test
    fun limitsRepeats() {
        steps("""{"action":"volume_up","text":"","times":500}""")
        assertEquals(listOf(Action.Press(Button.VOLUME_UP, 20)), gemini.plan("x", Channels()).steps)
    }

    @Test
    fun triesAgainWhenGoogleIsOverloaded() {
        steps("""{"action":"power_off","text":""}""")
        for (code in listOf(503, 429)) {
            failure = code
            for (count in 0..3) {
                asked.clear()
                failures = count
                assertEquals(listOf(Action.PowerOff), gemini.plan("x", Channels()).steps)
                assertEquals(count + 1, asked.size)
            }
        }
        assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite"), asked.distinct())
        asked.clear()
        failure = 503
        failures = 9
        assertTrue("overloaded" in assertFailsWith<IOException> { gemini.plan("x", Channels()) }.message!!)
        assertEquals(4, asked.size)
    }

    @Test
    fun explainsProblems() {
        status = 400
        answer = """{"error":{"details":[{"reason":"API_KEY_INVALID"}]}}"""
        assertTrue("key" in assertFailsWith<IOException> { gemini.check() }.message!!)
        status = 429
        answer = ""
        assertTrue("limit" in assertFailsWith<IOException> { gemini.plan("x", Channels()) }.message!!)
    }

    @Test
    fun readsPlacesVersionsAndStreams() {
        steps(
            """{"action":"watch_title","text":"Dune: Part Two","kind":"movie","place":"hbo_max","year":2024}""",
            """{"action":"watch_title","text":"Dune: Part Two","kind":"movie","place":"any","year":2024}""",
            """{"action":"other_version","text":"without ASL"}""",
            """{"action":"other_version","text":""}""",
            """{"action":"new_stream","text":"smaller"}""",
            """{"action":"new_stream","text":"any"}""",
        )
        val title = Action.WatchTitle("Dune: Part Two", Kind.MOVIE, 2024)
        val expected = listOf(
            title.copy(place = Place.HBO_MAX), title, Action.OtherVersion(without = "ASL"), Action.OtherVersion(),
            Action.NewStream(StreamWish.SMALLER), Action.NewStream(),
        )
        assertEquals(expected, gemini.plan("x", Channels("")).steps)
        assertTrue("pick_stream" !in sent, "only the app's own buttons can pick a stream")
    }
}
