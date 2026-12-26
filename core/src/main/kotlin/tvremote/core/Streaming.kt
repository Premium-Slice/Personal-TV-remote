package tvremote.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.text.Normalizer
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Where a title can be watched. The streaming services come first, and Stremio is there for everything else. */
enum class Place(val label: String, internal val app: String) {
    HBO_MAX("HBO Max", "com.hbo.hbonow"),
    NETFLIX("Netflix", "com.netflix.ninja"),
    PRIME_VIDEO("Prime Video", "com.amazon.firebat"),
    STREMIO("Stremio", CubeShell.STREMIO),
}

/** One link to a title. A service can have several, such as one with a sign language interpreter. */
data class Source(val place: Place, val link: String)

/** A title, or one episode of it, and where it is included. */
data class Listing(
    val id: String,
    val name: String,
    val kind: Kind,
    val year: Int?,
    val season: Int?,
    val episode: Int?,
    val sources: List<Source>,
)

interface Streaming {
    /** With [episodeName], finds that episode of a show. Null if nothing fits well enough. */
    fun find(wanted: Action.WatchTitle, episodeName: String? = null): Listing?

    /** Links that a service lists in other countries, one country at a time. They can lead to another version. */
    fun elsewhere(listing: Listing, place: Place): Sequence<Source>
}

/** Looks up where titles are streaming in JustWatch's catalog. It is sent only the title. */
class JustWatch(private val address: String = "https://apis.justwatch.com/graphql") : Streaming {

    override fun find(wanted: Action.WatchTitle, episodeName: String?): Listing? {
        val kinds = if (wanted.kind == null) Kind.entries else listOf(wanted.kind)
        val filter = JSONObject().put("searchQuery", wanted.title.take(100)).put("objectTypes", JSONArray(kinds.map { it.type }))
        val edges = ask(SEARCH, JSONObject().put("country", COUNTRY).put("filter", filter)).objects("popularTitles", "edges")
        val found = choose(edges.mapNotNull { read(it.optJSONObject("node")) }, wanted) ?: return null
        return detail(found, COUNTRY, wanted.season, wanted.episode, episodeName)
    }

    override fun elsewhere(listing: Listing, place: Place): Sequence<Source> = OTHER_COUNTRIES.asSequence().flatMap { country ->
        try {
            detail(listing, country, listing.season, listing.episode, null).sources.filter { it.place == place }
        } catch (e: IOException) {
            // The next country can still have it.
            emptyList()
        }
    }

    private fun read(node: JSONObject?): Listing? {
        val content = node?.optJSONObject("content") ?: return null
        val kind = Kind.entries.firstOrNull { it.type == node.optString("objectType") } ?: return null
        return Listing(node.optString("id"), content.optString("title"), kind, content.optInt("originalReleaseYear").takeIf { it > 0 }, null, null, emptyList())
    }

    /** A longer or shorter name counts only for the same year, so "Harry Potter" can find the full name of a new show. */
    private fun choose(found: List<Listing>, wanted: Action.WatchTitle): Listing? {
        val name = plain(wanted.title)
        val exact = found.filter { plain(it.name) == name }
        val year = wanted.year
        if (year == null) return exact.firstOrNull()
        return exact.firstOrNull { it.year == year }
            ?: exact.firstOrNull { it.year != null && abs(it.year - year) <= 1 }
            ?: found.firstOrNull { it.year == year && (plain(it.name).startsWith(name) || name.startsWith(plain(it.name))) }
            ?: exact.firstOrNull().takeIf { wanted.kind != null && exact.size == 1 }
    }

    private fun detail(listing: Listing, country: String, season: Int?, episode: Int?, episodeName: String?): Listing {
        val node = ask(DETAIL, JSONObject().put("country", country).put("id", listing.id)).optJSONObject("node") ?: throw unexpected(null)
        val whole = listing.copy(season = null, episode = null, sources = sources(node.objects("offers"), listing.kind == Kind.MOVIE, isEpisode = false))
        if (listing.kind == Kind.MOVIE || episode == null && episodeName == null) return whole
        for (part in node.objects("seasons")) {
            val number = part.optJSONObject("content")?.optInt("seasonNumber") ?: continue
            for (item in part.objects("episodes")) {
                val content = item.optJSONObject("content") ?: continue
                val fits = if (episodeName != null) plain(content.optString("title")) == plain(episodeName) else number == (season ?: 1) && content.optInt("episodeNumber") == episode
                if (!fits) continue
                val sources = sources(item.objects("offers"), plays = true, isEpisode = true)
                // Without a link of its own, the page of the show is the closest.
                return if (sources.isEmpty()) whole else whole.copy(season = number, episode = content.optInt("episodeNumber"), sources = sources)
            }
        }
        return whole
    }

    /** Only what a subscription or a free app includes, never renting or buying. */
    private fun sources(offers: List<JSONObject>, plays: Boolean, isEpisode: Boolean): List<Source> = offers
        .filter { it.optString("monetizationType") in INCLUDED }
        .mapNotNull { offer ->
            val name = offer.optJSONObject("package")?.optString("clearName").orEmpty().lowercase()
            val place = SERVICES.entries.firstOrNull { it.value.matches(name) }?.key ?: return@mapNotNull null
            val links = listOf("deeplinkURL", "standardWebURL", "phoneURL").map { direct(offer.optString(it)) }
            when (place) {
                // The TV link starts playing, and the web link of a show is its page.
                Place.HBO_MAX -> (if (plays) links else links.reversed()).firstNotNullOfOrNull { HBO.find(it) }
                    ?.let { 0L to "https://play.hbomax.com/${it.groupValues[1]}" }
                Place.NETFLIX -> {
                    val numbers = links.mapNotNull { NETFLIX.find(it)?.groupValues?.get(1) }
                    // Only the phone link has the number of an episode.
                    val number = if (isEpisode) numbers.lastOrNull() else numbers.firstOrNull()
                    // An original has a lower number than its later editions.
                    number?.let { numbers.first().toLong() to "https://www.netflix.com/${if (plays) "watch" else "title"}/$it?source=30" }
                }
                else -> links.firstNotNullOfOrNull { PRIME.find(it) }?.let { 0L to "https://app.primevideo.com/detail?gti=${it.value}" }
            }?.let { (order, link) -> Triple(place, order, link) }
        }
        .sortedWith(compareBy({ it.first }, { it.second }))
        .map { Source(it.first, it.third) }
        .distinct()

    /** TV links are written as "intent://site/page#Intent;…". */
    private fun direct(link: String) = link.replace("&amp;", "&").let {
        if (it.startsWith("intent://")) "https://" + it.removePrefix("intent://").substringBefore("#") else it
    }

    private fun ask(query: String, variables: JSONObject): JSONObject {
        val connection = URI(address).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 4000
            connection.readTimeout = 6000
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            connection.doOutput = true
            connection.outputStream.use { it.write(JSONObject().put("query", query).put("variables", variables).toString().toByteArray()) }
            if (connection.responseCode != 200) throw IOException("The streaming catalog didn't answer (error ${connection.responseCode})")
            return JSONObject(connection.inputStream.use { it.readBytes().decodeToString() }).optJSONObject("data") ?: throw unexpected(null)
        } catch (e: JSONException) {
            throw unexpected(e)
        } catch (e: SocketTimeoutException) {
            throw IOException("The streaming catalog took too long to answer", e)
        } catch (e: UnknownHostException) {
            throw IOException("I couldn't reach the streaming catalog. Check your internet", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun unexpected(cause: Exception?) = IOException("The streaming catalog sent something unexpected", cause)

    private fun JSONObject.objects(vararg path: String): List<JSONObject> {
        val parent = path.dropLast(1).fold(this as JSONObject?) { json, key -> json?.optJSONObject(key) }
        val items = parent?.optJSONArray(path.last()) ?: return emptyList()
        return (0 until items.length()).mapNotNull(items::optJSONObject)
    }

    private val Kind.type get() = if (this == Kind.MOVIE) "MOVIE" else "SHOW"

    private companion object {
        const val COUNTRY = "US"

        /** Places with an HBO Max of their own. Its ids work everywhere, so another country can list another version. */
        val OTHER_COUNTRIES = listOf("MX", "BR", "ES", "NL")
        val INCLUDED = setOf("FLATRATE", "FREE", "ADS")
        val SERVICES = mapOf(
            Place.HBO_MAX to Regex("(hbo )?max"),
            Place.NETFLIX to Regex("netflix( (standard|basic))?( with ads)?"),
            Place.PRIME_VIDEO to Regex("(amazon )?prime video( with ads)?"),
        )
        val HBO = Regex("""^https://play\.(?:hbo)?max\.com/([\w-]+(?:/[\w-]+)+)""")
        val NETFLIX = Regex("""^https://www\.netflix\.com/(?:watch|title)/(\d{1,12})""")
        val PRIME = Regex("""amzn1\.dv\.gti\.[0-9a-f-]+""")

        const val OFFER = "monetizationType standardWebURL deeplinkURL(platform: ANDROID_TV) package { clearName }"
        val SEARCH = """
            query(${'$'}country: Country!, ${'$'}filter: TitleFilter) {
              popularTitles(country: ${'$'}country, first: 10, filter: ${'$'}filter) {
                edges { node { id objectType content(country: ${'$'}country, language: en) { title originalReleaseYear } } }
              }
            }
        """.trimIndent()
        val DETAIL = """
            query(${'$'}id: ID!, ${'$'}country: Country!) { node(id: ${'$'}id) {
              ... on MovieOrShow { offers(country: ${'$'}country, platform: WEB) { $OFFER } }
              ... on Show { seasons { content(country: ${'$'}country, language: en) { seasonNumber }
                episodes { content(country: ${'$'}country, language: en) { title episodeNumber }
                  offers(country: ${'$'}country, platform: WEB) { $OFFER phoneURL: deeplinkURL(platform: ANDROID) } } } }
            } }
        """.trimIndent()

        fun plain(name: String) = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("""\(.*?\)"""), "").replace("&", "and").replace(Regex("""^the\s+|[^\p{L}\p{N}]"""), "")
    }
}
