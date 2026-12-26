package tvremote.app

import java.io.File
import java.net.Inet4Address

/** What differs between the phone and the computer. Each also has its own OnBack, painter, pressFeedback, pageOpener and microphoneAccess. */
interface Platform {
    /** What to call this device in messages, such as "phone". */
    val device: String
    val storage: Storage

    /** A private folder for short-lived files. */
    val scratch: File

    /** How to start sharing the screen when the app can't open the list of screens. */
    val mirrorHelp: String

    /** Puts new versions in place. Null if the app can't update itself here. */
    val installer: Installer?

    val microphone: Microphone

    /** True if the system shows a question before the first recording. */
    val asksForMicrophone: Boolean

    /** The device's own way to write out speech. Recordings go to Gemini only where this is null. */
    val speech: Speech?

    /** Plays the short sound for the start or the end of a recording. */
    fun playCue(start: Boolean)

    /** This device's own address on the home network, ignoring any VPN and mobile data. */
    fun localAddress(): Inet4Address?
}

enum class Picture {
    BACK,
    BACKSPACE,
    CHAT,
    DOWN,
    EXIT,
    HOME,
    KEYBOARD,
    LEFT,
    LIVE,
    MENU,
    MIC,
    MUTE,
    PLAY,
    PLAY_PAUSE,
    POWER,
    REMOTE,
    RIGHT,
    SEND,
    SETUP,
    SKIP_AHEAD,
    SKIP_BACK,
    UP,
    VOLUME_DOWN,
    VOLUME_UP,
}

/** Whether the app may record. [ask] shows the system's question, and [help] is for when it was refused. */
class MicrophoneAccess(val allowed: Boolean, val help: String, val ask: (onAnswer: (Boolean) -> Unit) -> Unit)
