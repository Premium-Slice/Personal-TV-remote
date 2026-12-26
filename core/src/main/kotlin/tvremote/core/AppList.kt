package tvremote.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The [id] is the app's package name on the Cube. */
data class CubeApp(val id: String, val name: String, val otherNames: List<String> = emptyList())

/**
 * The apps on the Cube that can be opened by name. Until the Cube has been asked, these are the
 * ones that were there when this list was written.
 */
class AppList(saved: Map<String, String> = emptyMap(), private val onChange: (Map<String, String>) -> Unit = {}) {
    private var names = saved.ifEmpty { known.filterNot { it.key in notInstalledAtFirst }.mapValues { it.value.first() } }

    val all: List<CubeApp>
        @Synchronized get() = names.map { (id, name) -> CubeApp(id, name, known[id].orEmpty()) }.sortedBy { it.name.lowercase() }

    fun find(name: String): CubeApp? {
        val wanted = plain(name)
        if (wanted.isEmpty()) return null
        val apps = all
        return apps.firstOrNull { app -> app.otherNames.any { plain(it) == wanted } } ?: apps.firstOrNull { plain(it.name) == wanted }
    }

    /**
     * Keeps the apps that are [installed]. The Cube also gives names for apps that were removed,
     * and none for apps that did not come from Amazon's store.
     */
    @Synchronized
    fun update(installed: Set<String>, storeNames: Map<String, String>) {
        val found = (installed - YOUTUBE).mapNotNull { id -> (known[id]?.first() ?: storeNames[id]?.let(::short) ?: names[id])?.let { id to it } }.toMap()
        if (found.isEmpty() || found == names) return
        names = found
        onChange(found)
    }

    companion object {
        private const val YOUTUBE = "com.amazon.firetv.youtube"
        private val notInstalledAtFirst = setOf("com.disney.disneyplus", "com.hulu.plus", "com.tubitv.ott", "com.spotify.tv.android")

        /** The first name is the one that is shown. The rest are other ways to say it. */
        private val known = mapOf(
            "com.amazon.firebat" to listOf("Prime Video", "Prime", "Amazon Prime", "Amazon Prime Video"),
            "com.netflix.ninja" to listOf("Netflix"),
            // Every mention of YouTube means SmartTube.
            "app.smarttube.fdroid" to listOf("YouTube", "SmartTube", "Official YouTube", "Regular YouTube"),
            "com.stremio.one" to listOf("Stremio"),
            "com.ixolit.ipvanish" to listOf("IPVanish", "VPN"),
            "com.hbo.hbonow" to listOf("HBO Max", "HBO", "Max"),
            "com.peacock.peacockfiretv" to listOf("Peacock", "Peacock TV"),
            "tv.pluto.android" to listOf("Pluto TV", "Pluto"),
            "com.att.tv" to listOf("DIRECTV", "Direct TV"),
            "tv.twitch.android.viewer" to listOf("Twitch"),
            "com.disney.disneyplus" to listOf("Disney+", "Disney"),
            "com.hulu.plus" to listOf("Hulu"),
            "com.tubitv.ott" to listOf("Tubi", "Tubi TV"),
            "com.spotify.tv.android" to listOf("Spotify"),
            "com.amazon.bueller.music" to listOf("Amazon Music"),
            "com.amazon.bueller.photos" to listOf("Amazon Photos"),
            "com.amazon.shoptv.firetv.client" to listOf("Amazon Live Shopping"),
            "com.amazon.spiderpork" to listOf("Amazon Luna", "Luna"),
            "com.amazon.cloud9" to listOf("Silk Browser", "Silk", "Browser", "Web Browser", "Internet Browser"),
            "com.amazon.venezia" to listOf("Appstore", "Amazon Appstore"),
            "com.esaba.downloader" to listOf("Downloader"),
            "com.ae.video.bplayer" to listOf("BPlayer"),
            "com.guideplus.co" to listOf("Guide Plus"),
            "com.player.bear" to listOf("Bear Player"),
        )

        private fun plain(name: String) = Channels.plain(name)

        /** "Pluto TV - Watch Free Movies" and "Hulu for Fire TV" are store titles, not names. */
        private fun short(title: String) = title.filterNot(Char::isISOControl)
            .split(" - ", ": ", " for Fire TV").first().trim().take(40).ifEmpty { null }

        /** Reads names by package from the Cube's answer, however deeply they are nested. */
        internal fun parse(answer: String): Map<String, String> {
            val found = mutableMapOf<String, String>()
            fun read(value: Any?) {
                when (value) {
                    is JSONArray -> (0 until value.length()).forEach { read(value.opt(it)) }
                    is JSONObject -> {
                        val name = value.optString("name")
                        val id = ID_KEYS.firstNotNullOfOrNull { key -> value.optString(key).takeIf(String::isNotEmpty) }
                        if (name.isNotEmpty() && id != null) found[id] = name
                        value.keys().forEach { read(value.opt(it)) }
                    }
                }
            }
            try {
                read(if (answer.trimStart().startsWith("[")) JSONArray(answer) else JSONObject(answer))
            } catch (e: JSONException) {
                // Names are optional, because the best known apps are listed above.
            }
            return found
        }

        private val ID_KEYS = listOf("appId", "appID", "packageName", "package", "id")
    }
}
