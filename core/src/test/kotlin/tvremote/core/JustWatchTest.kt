package tvremote.core

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

class JustWatchTest {
    private var titles = listOf<String>()
    private val offers = mutableMapOf<String, String>()
    private var status = 200
    private val asked = mutableListOf<JSONObject>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val variables = JSONObject(exchange.requestBody.readBytes().decodeToString()).getJSONObject("variables")
            asked += variables
            val data = if (variables.has("filter")) {
                val edges = titles.map { line ->
                    val (id, type, name, year) = line.split("|")
                    """{"node":{"id":"$id","objectType":"$type","content":{"title":"$name","originalReleaseYear":$year}}}"""
                }
                """{"popularTitles":{"edges":[${edges.joinToString()}]}}"""
            } else {
                val country = variables.getString("country")
                """{"node":{"offers":[${offers["$country page"].orEmpty()}],"seasons":[{"content":{"seasonNumber":1},"episodes":[
                    {"content":{"title":"The Vanishing Glass","episodeNumber":1},"offers":[]},
                    {"content":{"title":"The Sorting Hat","episodeNumber":2},"offers":[${offers["$country episode"].orEmpty()}]}]}]}}"""
            }
            val reply = """{"data":$data}""".toByteArray()
            exchange.sendResponseHeaders(status, reply.size.toLong())
            exchange.responseBody.use { it.write(reply) }
        }
        start()
    }
    private val catalog = JustWatch("http://127.0.0.1:${server.address.port}/")

    @AfterTest
    fun stop() = server.stop(0)

    private fun offer(name: String, tv: String?, web: String?, phone: String? = null, type: String = "FLATRATE") = JSONObject()
        .put("monetizationType", type).put("deeplinkURL", tv ?: JSONObject.NULL).put("standardWebURL", web ?: JSONObject.NULL)
        .put("phoneURL", phone ?: JSONObject.NULL).put("package", JSONObject().put("clearName", name)).toString()

    private fun hbo(id: String) = "intent://play.hbomax.com/video/watch/$id#Intent;launchFlags=0x00800000;scheme=https;end".let {
        offer("HBO Max", it, "https://play.hbomax.com/video/watch/$id", "https://play.hbomax.com/video/watch/$id?utm_source=x")
    }

    private fun netflix(show: Int, episode: Int) = offer(
        "Netflix", "intent://www.netflix.com/watch/$show#Intent;package=com.netflix.ninja;S.source=30;end",
        "https://www.netflix.com/title/$show", "https://www.netflix.com/watch/$episode",
    )

    @Test
    fun findsNewShowsByAShorterNameAndTheYear() {
        titles = listOf("tm1|MOVIE|Harry Potter and the Goblet of Fire|2005", "ts2|SHOW|Harry Potter: Wizards of Baking|2024", "ts3|SHOW|Harry Potter and the Philosopher's Stone|2026")
        offers["US episode"] = listOf(hbo("a966-asl"), hbo("a966-asl"), offer("HBO Max Amazon Channel", "x", "y")).joinToString()
        val listing = catalog.find(Action.WatchTitle("Harry Potter", Kind.SERIES, 2026, 1, 2))!!
        assertEquals("Harry Potter and the Philosopher's Stone" to 2026, listing.name to listing.year)
        assertEquals(listOf(Source(Place.HBO_MAX, "https://play.hbomax.com/video/watch/a966-asl")), listing.sources)
        assertEquals(listOf("SHOW"), asked.first().getJSONObject("filter").getJSONArray("objectTypes").map(Any::toString))
        assertNull(catalog.find(Action.WatchTitle("Harry Potter")), "several fit, and none exactly")

        offers["MX episode"] = hbo("053f")
        offers["BR episode"] = hbo("br")
        val before = asked.size
        assertEquals("https://play.hbomax.com/video/watch/053f", catalog.elsewhere(listing, Place.HBO_MAX).first().link)
        assertEquals(before + 1, asked.size, "it asks about one country at a time")
        assertEquals(2, catalog.elsewhere(listing, Place.HBO_MAX).count())
    }

    @Test
    fun prefersTheOriginalOnNetflix() {
        titles = listOf("ts1|SHOW|Stranger Things|2016")
        offers["US episode"] = listOf(netflix(82939566, 82946793), netflix(80057281, 80077369)).joinToString()
        offers["US page"] = listOf(netflix(82939566, 0), netflix(80057281, 0)).joinToString()
        val episode = catalog.find(Action.WatchTitle("stranger things", Kind.SERIES, 2016, 1, 2))!!
        assertEquals(listOf("80077369", "82946793").map { "https://www.netflix.com/watch/$it?source=30" }, episode.sources.map { it.link })
        val show = catalog.find(Action.WatchTitle("stranger things"))!!
        assertEquals("https://www.netflix.com/title/80057281?source=30", show.sources.first().link)
        val missing = catalog.find(Action.WatchTitle("stranger things", season = 1, episode = 9))!!
        assertEquals(null to show.sources, missing.episode to missing.sources, "the show's page is the closest")
    }

    @Test
    fun ordersServicesAndLeavesOutRenting() {
        titles = listOf("tm1|MOVIE|Dune: Part Two|2024", "tm2|MOVIE|Dune|2021", "tm3|MOVIE|Dune|1984")
        offers["US page"] = listOf(
            offer("Amazon Prime Video with Ads", "intent://watch.amazon.com/watch?asin=B0&amp;time=0#Intent;end", "https://watch.amazon.com/detail?gti=amzn1.dv.gti.220a-b1"),
            offer("Netflix", null, "https://www.netflix.com/title/7", type = "RENT"),
            offer("HBO Max", "intent://play.hbomax.com/video/watch/914b#Intent;end", "https://play.hbomax.com/show/f0a4"),
            offer("HBO Max", "intent://evil.example/video/watch/914b#Intent;end", "https://play.hbomax.com.evil.example/show/f0a4"),
        ).joinToString()
        val listing = catalog.find(Action.WatchTitle("Dune Part Two"))!!
        assertEquals(
            listOf(Source(Place.HBO_MAX, "https://play.hbomax.com/video/watch/914b"), Source(Place.PRIME_VIDEO, "https://app.primevideo.com/detail?gti=amzn1.dv.gti.220a-b1")),
            listing.sources,
        )
        assertEquals("tm3", catalog.find(Action.WatchTitle("Dune", year = 1985))!!.id)
        assertEquals("tm2", catalog.find(Action.WatchTitle("dune"))!!.id)
        assertNull(catalog.find(Action.WatchTitle("the ofice")))
    }

    @Test
    fun findsAnEpisodeByItsName() {
        titles = listOf("ts3|SHOW|Harry Potter and the Philosopher's Stone|2026")
        offers["US episode"] = hbo("a")
        val listing = catalog.find(Action.WatchTitle("Harry Potter and the Philosopher's Stone", Kind.SERIES), "The Sorting Hat")!!
        assertEquals(1 to 2, listing.season to listing.episode)
        assertNull(catalog.find(Action.WatchTitle("Harry Potter and the Philosopher's Stone", Kind.SERIES), "Another Name")!!.episode)
    }

    @Test
    fun explainsProblems() {
        titles = listOf("ts1|SHOW|Fallout|2024")
        status = 500
        assertTrue("500" in assertFailsWith<IOException> { catalog.find(Action.WatchTitle("Fallout")) }.message!!)
    }
}

private fun JSONArray.map(read: (Any) -> String) = (0 until length()).map { read(get(it)) }
