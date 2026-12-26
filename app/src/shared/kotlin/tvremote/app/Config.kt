package tvremote.app

import java.security.GeneralSecurityException
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject
import tvremote.core.CubeKey
import tvremote.core.HubInfo

data class CubeConfig(
    val host: String,
    val token: String,
    val certificate: String,
    val name: String,
)

sealed interface GeminiChoice {
    data object NotAsked : GeminiChoice
    data object Skipped : GeminiChoice
    data class Key(val key: String) : GeminiChoice
}

/** [key] identifies this device to the Cube. It is kept from the first setup attempt on, because the TV approves it. */
data class Config(
    val key: CubeKey? = null,
    val cube: CubeConfig? = null,
    val hub: HubInfo? = null,
    val gemini: GeminiChoice = GeminiChoice.NotAsked,
    /** True once setup has asked for the microphone, whatever the answer was. */
    val askedMicrophone: Boolean = false,
    /** Lets the app search YouTube by itself. */
    val youTube: String? = null,
    /** Null until the person changes the list that comes with the app. */
    val channels: String? = null,
    /** Numbers that open channels in the Cube's live guide, learned by playing them once. */
    val cubeNumbers: Map<String, Int> = emptyMap(),
    /** The names of the Cube's apps by package, from the last time it was asked. */
    val apps: Map<String, String> = emptyMap(),
) {
    val isComplete get() = key != null && cube != null && hub != null
}

/** Keeps one text on this device, encrypted for this person. */
interface Storage {
    @Throws(GeneralSecurityException::class)
    fun read(): String?
    fun write(text: String)
}

/** Keeps pairing secrets on this device. */
class ConfigStore(private val storage: Storage) {

    fun load(): Config {
        return try {
            read(JSONObject(storage.read() ?: return Config()))
        } catch (e: GeneralSecurityException) {
            Config()
        } catch (e: JSONException) {
            Config()
        }
    }

    fun save(config: Config) {
        storage.write(write(config).toString())
    }

    private fun write(config: Config) = JSONObject().apply {
        config.key?.let {
            put("key", JSONObject().apply {
                put("private", encode(it.privateKey))
                put("public", encode(it.publicKey))
            })
        }
        config.cube?.let {
            put("cube", JSONObject().apply {
                put("host", it.host)
                put("token", it.token)
                put("certificate", it.certificate)
                put("label", it.name)
            })
        }
        config.hub?.let {
            put("hub", JSONObject().apply {
                put("host", it.host)
                put("mac", it.mac)
                put("type", it.type)
                put("name", it.name)
            })
        }
        when (val choice = config.gemini) {
            GeminiChoice.NotAsked -> Unit
            GeminiChoice.Skipped -> put("gemini", "")
            is GeminiChoice.Key -> put("gemini", choice.key)
        }
        put("askedMicrophone", config.askedMicrophone)
        config.youTube?.let { put("youTube", it) }
        config.channels?.let { put("channels", it) }
        put("apps", JSONObject(config.apps))
        put("cubeNumbers", JSONObject(config.cubeNumbers))
    }

    private fun readGemini(json: JSONObject) = when {
        !json.has("gemini") -> GeminiChoice.NotAsked
        json.getString("gemini").isEmpty() -> GeminiChoice.Skipped
        else -> GeminiChoice.Key(json.getString("gemini"))
    }

    private fun read(json: JSONObject) = Config(
        key = json.optJSONObject("key")?.let {
            CubeKey(decode(it.getString("private")), decode(it.getString("public")))
        },
        cube = json.optJSONObject("cube")?.let {
            CubeConfig(
                it.getString("host"),
                it.getString("token"),
                it.getString("certificate"),
                it.optString("label", DEFAULT_NAME),
            )
        },
        hub = json.optJSONObject("hub")?.let {
            HubInfo(it.getString("host"), it.getString("mac"), it.getInt("type"), it.getString("name"), false)
        },
        gemini = readGemini(json),
        askedMicrophone = json.optBoolean("askedMicrophone"),
        youTube = if (json.has("youTube")) json.getString("youTube") else null,
        channels = if (json.has("channels")) json.getString("channels") else null,
        apps = json.optJSONObject("apps")?.let { saved -> saved.keys().asSequence().associateWith(saved::getString) }.orEmpty(),
        cubeNumbers = json.optJSONObject("cubeNumbers")?.let { saved -> saved.keys().asSequence().associateWith(saved::getInt) }.orEmpty(),
    )

    private fun encode(data: ByteArray) = Base64.getEncoder().encodeToString(data)
    private fun decode(text: String) = Base64.getDecoder().decode(text)

    companion object {
        const val DEFAULT_NAME = "Living Room TV"
    }
}
