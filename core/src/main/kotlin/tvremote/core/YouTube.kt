package tvremote.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import org.json.JSONException
import org.json.JSONObject

data class VideoChannel(val id: String, val name: String)

data class Video(val id: String, val title: String, val channel: String)

/** What the app can learn about YouTube videos over the internet. */
interface Videos {
    /** False only if YouTube says that there is no such channel. */
    fun hasChannel(handle: String): Boolean

    /** The channel that fits [name] best. Null if there is none, or no YouTube key to search with. */
    fun findChannel(name: String): VideoChannel?

    /** The best matches first. Null if there is no YouTube key to search with. */
    fun search(query: String): List<Video>?

    /** Videos that are being streamed right now. Null if there is no YouTube key to search with. */
    fun liveStreams(query: String): List<Video>?

    /** The second at which [what] happens, or null if it isn't in the video. */
    fun moment(video: Video, what: String): Int?
}

/** Reads the keys each time, because they can be added while the app is open. */
class OnlineVideos(private val youTubeKey: () -> String?, private val geminiKey: () -> String?) : Videos {
    override fun hasChannel(handle: String) = YouTube().hasChannel(handle)

    override fun findChannel(name: String) = youTubeKey()?.let { YouTube(it).findChannel(name) }

    override fun search(query: String) = youTubeKey()?.let { YouTube(it).search(query) }

    override fun liveStreams(query: String) = youTubeKey()?.let { YouTube(it).search(query, live = true) }

    override fun moment(video: Video, what: String): Int? {
        val key = geminiKey() ?: throw IOException("Connect Gemini in Settings first, because it finds the moment in the video")
        return Gemini(key).moment(video, what)
    }
}

/** YouTube's official search. The key is needed for everything except [hasChannel]. */
class YouTube(
    private val key: String = "",
    private val api: String = "https://www.googleapis.com/youtube/v3",
    private val site: String = "https://www.youtube.com",
) {
    /** Fails if Google does not accept the key. It looks up one video, which doesn't count as a search. */
    fun check() {
        get("videos?part=id&id=EwTZ2xpQwpA")
    }

    fun search(query: String, live: Boolean = false): List<Video> = find(if (live) "video&eventType=live" else "video", query) { id, snippet ->
        id.optString("videoId").takeIf { it.matches(ID) }?.let { Video(it, text(snippet, "title"), text(snippet, "channelTitle")) }
    }

    fun findChannel(name: String): VideoChannel? = find("channel", name) { id, snippet ->
        id.optString("channelId").takeIf { it.matches(CHANNEL_ID) }?.let { VideoChannel(it, text(snippet, "title")) }
    }.firstOrNull()

    private fun <T : Any> find(type: String, query: String, read: (JSONObject, JSONObject) -> T?): List<T> {
        val words = URLEncoder.encode(query.take(200), "UTF-8")
        return try {
            val items = JSONObject(get("search?part=snippet&type=$type&maxResults=10&q=$words")).getJSONArray("items")
            (0 until items.length()).map(items::getJSONObject).mapNotNull { read(it.getJSONObject("id"), it.getJSONObject("snippet")) }
        } catch (e: JSONException) {
            throw IOException("YouTube sent something unexpected", e)
        }
    }

    fun hasChannel(handle: String): Boolean {
        val name = URLEncoder.encode(handle, "UTF-8")
        val connection = URI("$site/@$name").toURL().openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "HEAD"
            connection.connectTimeout = 4000
            connection.readTimeout = 6000
            connection.responseCode != 404
        } catch (e: IOException) {
            true
        } finally {
            connection.disconnect()
        }
    }

    private fun get(path: String): String {
        val connection = URI("$api/$path").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5000
            connection.readTimeout = 10_000
            connection.setRequestProperty("x-goog-api-key", key)
            val status = connection.responseCode
            if (status == 200) return connection.inputStream.use { it.readBytes().decodeToString() }
            throw IOException(problem(status, connection.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()))
        } catch (e: SocketTimeoutException) {
            throw IOException("YouTube took too long to answer", e)
        } catch (e: UnknownHostException) {
            throw IOException("I couldn't reach YouTube. Check your internet", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun problem(status: Int, error: String) = when {
        "SERVICE_DISABLED" in error || "accessNotConfigured" in error ->
            "YouTube search isn't turned on for this key yet. Do step 1, wait a few minutes, then try again"
        "API_KEY_SERVICE_BLOCKED" in error -> "This key isn't allowed to use YouTube. Create one with step 2"
        "quota" in error.lowercase() || status == 429 -> "YouTube's free searches are used up for today"
        "API_KEY_INVALID" in error || status == 401 || status == 403 -> "Google didn't accept the YouTube key. Check it in Settings"
        else -> "YouTube couldn't handle that request (error $status)"
    }

    /** YouTube escapes a few characters in titles. */
    private fun text(json: JSONObject, name: String) = json.optString(name)
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private companion object {
        val ID = Regex("""[\w-]{11}""")
        val CHANNEL_ID = Regex("""UC[\w-]{22}""")
    }
}
