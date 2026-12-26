package tvremote.core

import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

enum class CubeButton(internal val action: String, internal val held: Boolean = false) {
    UP("dpad_up"),
    DOWN("dpad_down"),
    LEFT("dpad_left"),
    RIGHT("dpad_right"),
    OK("select", held = true),
    BACK("back"),
    HOME("home"),
    MENU("menu"),
    /** The TV button on Amazon's remote, which opens the live channel guide. */
    LIVE("epg"),
    VOLUME_UP("volume_up"),
    VOLUME_DOWN("volume_down"),
    MUTE("mute"),
}

/**
 * Amazon's Fire TV remote protocol, as documented by firehose-remote (MIT).
 * The Cube's certificate is self-signed, so the first one seen at pairing is remembered and
 * any other certificate is refused after that.
 */
class FireTv(
    private val host: String,
    private var token: String? = null,
    pinnedCertificate: String? = null,
    private val port: Int = 8080,
    private val wakePort: Int = WAKE_PORT,
) : CubeButtons {
    @Volatile
    var certificate: String? = pinnedCertificate
        private set

    private val socketFactory = SSLContext.getInstance("TLS").run {
        init(null, arrayOf(PinningTrustManager()), SecureRandom())
        socketFactory
    }

    fun showPin(deviceName: String) {
        post("/v1/FireTV/pin/display", """{"friendlyName":"$deviceName"}""")
    }

    /** Returns the token that later requests need. */
    fun confirmPin(pin: String): String {
        require(pin.length in 4..8 && pin.all(Char::isDigit)) { "The PIN should be 4 digits" }
        repeat(4) { attempt ->
            if (attempt > 0) Thread.sleep(1000)
            val reply = post("/v1/FireTV/pin/verify", """{"pin":"$pin"}""")
            val value = Regex(""""description"\s*:\s*"([^"]*)"""").find(reply)?.groupValues?.get(1).orEmpty()
            // "OK" means the Cube accepted the PIN but has not issued the token yet.
            if (value.isNotEmpty() && value != "OK") {
                if (value.length > 64 || ' ' in value) throw IOException("The Cube did not accept that PIN")
                token = value
                return value
            }
        }
        throw IOException("The Cube accepted the PIN but did not finish pairing")
    }

    override fun press(button: CubeButton) {
        val path = "/v1/FireTV?action=${button.action}"
        if (!button.held) {
            post(path)
            return
        }
        post(path, """{"keyActionType":"keyDown"}""")
        try {
            Thread.sleep(220)
        } finally {
            // Without this the Cube would treat the button as still held down.
            post(path, """{"keyActionType":"keyUp"}""")
        }
    }

    /** The names of the apps that the Cube knows, by package. Some are no longer installed. */
    override fun appNames(): Map<String, String> = AppList.parse(request("GET", "/v1/FireTV/apps", null, timeout = 6000))

    override fun playPause() {
        post("/v1/media?action=play")
    }

    override fun skip(forward: Boolean) {
        val direction = if (forward) "forward" else "back"
        post("/v1/media?action=scan", """{"direction":"$direction","durationInSeconds":"10","speed":"1"}""")
    }

    /** Types into the box that is open on the TV. The Cube takes one letter at a time. */
    override fun type(text: String) = text.forEach { letter ->
        val escaped = if (letter == '"' || letter == '\\') "\\$letter" else letter.toString()
        post("/v1/FireTV/text", """{"text":"$escaped"}""")
    }

    /** True when the Cube is awake and answering, whether or not this phone is paired. */
    fun isAwake(): Boolean = try {
        request("GET", "/v1/FireTV/status", null, timeout = 1500)
        true
    } catch (e: NotPaired) {
        true
    } catch (e: IOException) {
        false
    }

    /** True when this is the Cube that was paired and it still accepts the pairing. */
    fun acceptsPairing(): Boolean = try {
        request("GET", "/v1/FireTV/status", null, timeout = 4000)
        true
    } catch (e: IOException) {
        false
    }

    /** Wakes the Cube and waits until it answers. */
    override fun wake() = wake(8000)

    fun wake(waitMillis: Int): Boolean {
        try {
            plainHttp(host, wakePort, "POST")
        } catch (e: IOException) {
            // The status check below decides whether the Cube is reachable.
        }
        val end = System.nanoTime() + waitMillis * 1_000_000L
        while (System.nanoTime() < end) {
            if (isAwake()) return true
            Thread.sleep(300)
        }
        return false
    }

    private fun post(path: String, body: String? = null): String = try {
        request("POST", path, body, timeout = 4000)
    } catch (e: ConnectException) {
        // The Cube closes this service when it has been idle. A refused connection means the press
        // never arrived, so it is safe to start the service and send it again.
        if (!wake(8000)) throw e
        request("POST", path, body, timeout = 4000)
    }

    private fun request(method: String, path: String, body: String?, timeout: Int): String {
        val connection = URI("https://$host:$port$path").toURL().openConnection() as HttpsURLConnection
        try {
            connection.sslSocketFactory = socketFactory
            // The address changes and the certificate names no host; the remembered certificate
            // is what identifies this Cube.
            connection.setHostnameVerifier { _, _ -> true }
            connection.requestMethod = method
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            connection.setRequestProperty("X-Api-Key", PUBLIC_API_KEY)
            connection.setRequestProperty("Content-Type", "application/json")
            token?.let { connection.setRequestProperty("X-Client-Token", it) }
            if (method == "POST") {
                connection.doOutput = true
                connection.outputStream.use { it.write(body.orEmpty().toByteArray()) }
            }
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_FORBIDDEN || code == HttpURLConnection.HTTP_UNAUTHORIZED) {
                throw NotPaired()
            }
            if (code !in 200..299) throw IOException("The Cube answered with error $code")
            return connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            if (method == "GET") connection.disconnect()
        }
    }

    class NotPaired : IOException("The Cube no longer accepts this device. Pair it again in Setup")

    private inner class PinningTrustManager : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val print = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
                .joinToString("") { "%02x".format(it) }
            val known = certificate
            if (known == null) {
                certificate = print
            } else if (known != print) {
                throw CertificateException("The Cube's identity has changed. Pair it again in Setup")
            }
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            throw CertificateException("Not used")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        const val WAKE_PORT = 8009

        /** Identical on every Fire TV, so it is not a secret. The token is what grants access. */
        private const val PUBLIC_API_KEY = "0987654321"

        fun isFireTv(host: String, port: Int = WAKE_PORT): Boolean = try {
            "FireTVRemote" in plainHttp(host, port, "GET", connectTimeout = 1200)
        } catch (e: IOException) {
            false
        }

        private fun plainHttp(host: String, port: Int, method: String, connectTimeout: Int = 2000): String =
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), connectTimeout)
                socket.soTimeout = 2500
                socket.getOutputStream().write(
                    ("$method /apps/FireTVRemote HTTP/1.1\r\nHost: $host:$port\r\n" +
                        "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(),
                )
                val reply = StringBuilder()
                val buffer = ByteArray(2048)
                while (reply.length < 8192) {
                    val read = socket.getInputStream().read(buffer)
                    if (read < 0) break
                    reply.append(String(buffer, 0, read))
                    if ("FireTVRemote" in reply) break
                }
                reply.toString()
            }
    }
}
