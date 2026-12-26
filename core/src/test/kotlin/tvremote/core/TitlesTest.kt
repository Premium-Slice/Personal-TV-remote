package tvremote.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TitlesTest {
    private val catalog = mapOf(
        "series" to listOf("tt0386676|The Office|2005–2013", "tt0290978|The Office|2001–2003", "tt2802850|Fargo|2014–"),
        "movie" to listOf("tt0175142|Scary Movie|2000", "tt0116282|Fargo|1996", "bad|The Office|1999"),
    )
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val kind = exchange.requestURI.path.split("/")[2]
            val metas = catalog.getValue(kind).joinToString { line ->
                val (id, name, year) = line.split("|")
                """{"id":"$id","type":"$kind","name":"$name","releaseInfo":"$year"}"""
            }
            val reply = """{"metas":[$metas]}""".toByteArray()
            exchange.sendResponseHeaders(200, reply.size.toLong())
            exchange.responseBody.use { it.write(reply) }
        }
        start()
    }
    private val titles = Titles("http://127.0.0.1:${server.address.port}")

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun findsTheRightTitle() {
        val cases = mapOf(
            Action.WatchTitle("the office") to "tt0386676",
            Action.WatchTitle("office") to "tt0386676",
            Action.WatchTitle("the office tv show, not the movie") to "tt0386676",
            Action.WatchTitle("The Office", Kind.SERIES, 2001) to "tt0290978",
            Action.WatchTitle("The Office", Kind.MOVIE) to null,
            Action.WatchTitle("fargo") to "tt2802850",
            Action.WatchTitle("fargo movie") to "tt0116282",
            Action.WatchTitle("scary movie") to "tt0175142",
            Action.WatchTitle("the ofice") to null,
        )
        for ((wanted, id) in cases) assertEquals(id, titles.find(wanted)?.id, wanted.title)
    }
}
