package tvremote.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

/** The files that make up a version for one kind of device. */
data class Update(val version: String, val files: List<UpdateFile>)

data class UpdateFile(val name: String, val size: Long, val sha256: String)

/**
 * Finds new versions among the releases on GitHub. The list of files is signed with the key that signs the app,
 * so a file that somebody else put there is never used.
 */
class Updates(
    private val address: String = "https://github.com/Premium-Slice/Personal-TV-remote/releases",
    private val publicKey: String = PUBLIC_KEY,
) {
    /** Gives null if [current] is the newest version for this [kind] of device. */
    fun find(current: String, kind: String): Update? {
        val list = open("$address/latest/download/$LIST").use { it.readAtMost(MAX_LIST) }.decodeToString()
        val signature = list.substringBefore('\n').trim()
        val content = list.substringAfter('\n', "")
        if (!isSigned(content, signature)) throw IOException("The update isn't signed correctly, so I didn't use it")
        return try {
            val json = JSONObject(content)
            val version = json.getString("version")
            val files = json.optJSONArray(kind)
            if (files == null || files.length() == 0 || !isNewer(version, current)) return null
            Update(version, (0 until files.length()).map { read(files.getJSONObject(it)) })
        } catch (e: JSONException) {
            throw IOException("The update list didn't make sense", e)
        }
    }

    private fun read(json: JSONObject): UpdateFile {
        val file = UpdateFile(json.getString("name"), json.getLong("size"), json.getString("sha256").lowercase())
        if (!file.name.matches(NAME) || file.size !in 1..MAX_FILE) throw IOException("The update list didn't make sense")
        return file
    }

    /** Puts the files in [folder] and removes older ones. Files that are there already are not fetched again. */
    fun download(update: Update, folder: File): List<File> {
        folder.mkdirs()
        folder.listFiles()?.filter { old -> update.files.none { it.name == old.name } }?.forEach(File::delete)
        return update.files.map { wanted ->
            val file = File(folder, wanted.name)
            if (!matches(file, wanted)) {
                fetch("$address/download/v${update.version}/${wanted.name}", file, wanted.size)
                if (!matches(file, wanted)) {
                    file.delete()
                    throw IOException("The update didn't arrive in one piece. I'll try again later")
                }
            }
            file
        }
    }

    private fun fetch(link: String, file: File, size: Long) = open(link).use { source ->
        file.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                total += count
                if (total > size) break
                out.write(buffer, 0, count)
            }
        }
    }

    private fun matches(file: File, wanted: UpdateFile): Boolean {
        if (file.length() != wanted.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { source ->
            val buffer = ByteArray(64 * 1024)
            while (true) digest.update(buffer, 0, source.read(buffer).takeIf { it >= 0 } ?: break)
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == wanted.sha256
    }

    private fun open(link: String): InputStream {
        val connection = URI(link).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        if (connection.responseCode != 200) {
            connection.disconnect()
            throw IOException("GitHub didn't have the update (error ${connection.responseCode})")
        }
        return connection.inputStream
    }

    private fun InputStream.readAtMost(most: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = read(buffer)
            if (count < 0) return out.toByteArray()
            out.write(buffer, 0, count)
            if (out.size() > most) throw IOException("The update list is too long")
        }
    }

    private fun isSigned(content: String, signature: String): Boolean = try {
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)))
        Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update(content.toByteArray())
            verify(Base64.getDecoder().decode(signature))
        }
    } catch (e: GeneralSecurityException) {
        false
    } catch (e: IllegalArgumentException) {
        false
    }

    companion object {
        const val LIST = "update.txt"
        private const val MAX_LIST = 100_000
        private const val MAX_FILE = 200_000_000L
        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")

        /** The public half of the key that signs the app. */
        private const val PUBLIC_KEY =
            "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEApwneSb2LsN6I5EfT2ahC3L0o0Kz8XBdCSjuGTIkgoF7jcS5VIdId8pnL" +
            "SHU4yXrC4SgKWr3bVGkv239cpzNiHondxVZ1K+14aIQtw+zrj6aPnmhi5oRfxEG49F4bkGnpUhBNlHA3tK0mNg3iRE88Blo7XQT+" +
            "IwWHtraJ1PwdqDumHRz1hHOVejYD9tIy8Mdm74WNsu6jwQ5Ud5RJle33EhyU6gt2kFqHPcXVxZJOz4p1UtV0+0dGccP4eQd3D8b8" +
            "jLolYT3CpFfR0uRsJ3uPhBi1KAtYv4btvWNDWxMk75qOCZIhBj/NzJEXbuTgnvxFTjF7L27l8udcusWrZ/3M6Z/5Qe39hLti/ITG" +
            "YXJfkglToqrOL8SAT3DB/kINxjnbbeLgSpmpgiS2wGKihDHonrP1rmC4ixcauSPPw61ukrpy1wqYO6CNz4q1L+yqQTNRdUc20yJs" +
            "b3gRUykYIJ+Fvviy7xq39/7wZQthxrC+SAOmF73ppeit110D5YeMa2wNAgMBAAE="

        internal fun isNewer(version: String, current: String): Boolean {
            val new = numbers(version) ?: return false
            val old = numbers(current) ?: return false
            return (0 until maxOf(new.size, old.size)).map { new.getOrElse(it) { 0 }.compareTo(old.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } == 1
        }

        private fun numbers(version: String): List<Int>? = version.split('.').map { it.toIntOrNull() ?: return null }
    }
}
