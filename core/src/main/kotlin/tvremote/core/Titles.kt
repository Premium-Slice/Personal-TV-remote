package tvremote.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import org.json.JSONException
import org.json.JSONObject

enum class Kind(internal val id: String) { SERIES("series"), MOVIE("movie") }

/** A show or movie as Stremio knows it. */
data class Title(val id: String, val kind: Kind, val name: String, val year: String)

/** Looks titles up in Cinemeta, the public catalog that Stremio itself uses. */
class Titles(private val address: String = "https://v3-cinemeta.strem.io") {

    /** Returns only an exact name match, so that a guess never opens the wrong thing. */
    fun find(wanted: Action.WatchTitle): Title? {
        match(wanted.title, wanted.kind, wanted.year)?.let { return it }
        // "The Office TV show" names the kind, but "Scary Movie" is a title, so the full name goes first.
        val named = KIND.find(wanted.title) ?: return null
        val kind = if (named.groupValues[2].lowercase() in listOf("movie", "film")) Kind.MOVIE else Kind.SERIES
        return match(named.groupValues[1], kind, wanted.year)
    }

    private fun match(name: String, kind: Kind?, year: Int?): Title? {
        val kinds = if (kind == null) Kind.entries else listOf(kind)
        val matches = kinds.flatMap { search(name, it) }.filter { plain(it.name) == plain(name) }
        return matches.firstOrNull { year != null && it.year.startsWith(year.toString()) } ?: matches.firstOrNull()
    }

    private fun search(name: String, kind: Kind): List<Title> {
        val query = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        val connection = URI("$address/catalog/${kind.id}/top/search=$query.json").toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 4000
            connection.readTimeout = 6000
            val metas = JSONObject(connection.inputStream.use { it.readBytes().decodeToString() }).optJSONArray("metas")
            return (0 until (metas?.length() ?: 0)).mapNotNull { index ->
                val meta = metas!!.optJSONObject(index) ?: return@mapNotNull null
                val id = meta.optString("id")
                if (!id.matches(ID)) null else Title(id, kind, meta.optString("name"), meta.optString("releaseInfo"))
            }
        } catch (e: JSONException) {
            throw IOException("The title catalog sent something unexpected", e)
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        val ID = Regex("""tt\d{5,12}""")
        val KIND = Regex("""^(.+?),?\s+(?:the\s+)?(tv show|tv series|series|movie|film)(?:,?\s+not the .*)?$""", RegexOption.IGNORE_CASE)

        fun plain(name: String) = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("""\(.*?\)"""), "").replace("&", "and").replace(Regex("""^the\s+|[^\p{L}\p{N}]"""), "")
    }
}
