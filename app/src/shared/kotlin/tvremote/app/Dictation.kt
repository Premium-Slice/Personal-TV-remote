package tvremote.app

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tvremote.core.Gemini

/** Sound here is always 16-bit mono at this many samples a second. */
const val SAMPLE_RATE = 16_000

interface Microphone {
    /** Starts recording. Fails with a message for the person if it can't. */
    fun open(): Recording
}

interface Recording : Closeable {
    /** Fills [buffer] with the next sound, and gives the number of bytes. */
    fun read(buffer: ByteArray): Int
}

/** Writes out speech while it is still being recorded. */
interface Speech {
    fun listen(names: List<String>): Session

    interface Session {
        /** What has been understood so far. */
        val text: String
        fun hear(sound: ByteArray)

        /** Waits for the last words after the recording ended. */
        suspend fun finish(): String
        fun cancel()
    }
}

data class VoiceState(
    val listening: Boolean = false,
    /** True from letting go until the words are there. */
    val writing: Boolean = false,
    /** How loud each moment was, from 0 to 1, oldest first. */
    val levels: List<Float> = emptyList(),
    val problem: String? = null,
)

/** Words from recording number [id]. More can follow until they are [final]. */
data class Heard(val id: Int, val text: String, val final: Boolean)

/** Records while the microphone button is held, and turns that into text. A new recording replaces the last one. */
class Dictation(
    private val scope: CoroutineScope,
    private val platform: Platform,
    private val gemini: () -> Gemini?,
    private val names: () -> List<String>,
) {
    private class Hold(val id: Int) {
        val released = CompletableDeferred<Unit>()
        var job: Job? = null
    }

    private var hold: Hold? = null
    private var nextId = 0
    private val _state = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = _state
    private val _heard = MutableStateFlow<Heard?>(null)
    val heard: StateFlow<Heard?> = _heard

    fun start() {
        cancel()
        val hold = Hold(nextId++)
        this.hold = hold
        _state.value = VoiceState(listening = true)
        hold.job = scope.launch {
            try {
                val text = record(hold)
                _heard.value = Heard(hold.id, text, final = true)
                _state.value = VoiceState(problem = if (text.isEmpty()) NOTHING_HEARD else null)
            } catch (e: IOException) {
                _heard.value = Heard(hold.id, "", final = true)
                _state.value = VoiceState(problem = e.message ?: "The microphone didn't work")
            }
        }
    }

    fun stop() {
        hold?.released?.complete(Unit)
    }

    fun cancel() {
        hold?.job?.cancel()
        hold = null
        _state.value = VoiceState()
    }

    fun explain(problem: String?) = _state.update { it.copy(problem = problem) }

    private suspend fun record(hold: Hold): String {
        val names = names()
        val session = platform.speech?.listen(names)
        try {
            val sound = withContext(Dispatchers.IO) { listen(hold, session) }
            _state.value = VoiceState(writing = true)
            // Most of the words are there already, so show them while the last ones arrive.
            session?.text?.takeIf(String::isNotBlank)?.let { _heard.value = Heard(hold.id, it, final = false) }
            if (sound.size < MIN_BYTES) throw IOException("Hold the microphone while you talk, then let go")
            if (sound.all { it == 0.toByte() }) throw IOException("The microphone is silent. Check that it's allowed and not muted on this ${platform.device}")
            return write(sound, session, names)
        } finally {
            session?.cancel()
        }
    }

    private suspend fun write(sound: ByteArray, session: Speech.Session?, names: List<String>): String {
        // A device with its own recognition never sends the recording to Gemini, not even when that fails.
        if (session != null) return session.finish().trim()
        val gemini = gemini() ?: throw IOException("Connect Gemini in Settings to use the microphone here")
        return withContext(Dispatchers.IO) { gemini.transcribe(wav(sound), names) }
    }

    private suspend fun listen(hold: Hold, session: Speech.Session?): ByteArray {
        val all = ByteArrayOutputStream()
        platform.microphone.open().use { recording ->
            platform.playCue(start = true)
            val buffer = ByteArray(BAR_BYTES)
            while (!hold.released.isCompleted && all.size() < MAX_BYTES) {
                val count = recording.read(buffer)
                currentCoroutineContext().ensureActive()
                if (count <= 0) throw IOException("The microphone stopped working")
                val sound = buffer.copyOf(count)
                all.write(sound)
                session?.hear(sound)
                val level = level(sound)
                _state.update { it.copy(levels = (it.levels + level).takeLast(MAX_BARS)) }
            }
        }
        platform.playCue(start = false)
        return all.toByteArray()
    }

    companion object {
        const val MAX_BARS = 64
        const val NOTHING_HEARD = "I didn't hear any words. Hold the microphone and try again"

        /** One bar in the graph covers 40 milliseconds. */
        private const val BAR_BYTES = SAMPLE_RATE * 2 / 25
        private const val MIN_BYTES = SAMPLE_RATE * 2 * 3 / 10
        private const val MAX_BYTES = SAMPLE_RATE * 2 * 60

        /** Speech is mostly between -50 and -10 decibels. */
        internal fun level(sound: ByteArray): Float {
            val samples = ByteBuffer.wrap(sound).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var sum = 0.0
            val count = samples.remaining()
            while (samples.hasRemaining()) sum += samples.get().toDouble().let { it * it }
            val loudness = sqrt(sum / maxOf(count, 1)) / Short.MAX_VALUE
            if (loudness <= 0) return 0f
            return ((20 * log10(loudness) + 50) / 40).coerceIn(0.0, 1.0).toFloat()
        }

        internal fun wav(sound: ByteArray): ByteArray = ByteBuffer.allocate(44 + sound.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + sound.size).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(sound.size).put(sound).array()

        /** Two short notes, going up at the start and down at the end. */
        fun cue(start: Boolean): ByteArray {
            val notes = if (start) listOf(660.0, 990.0) else listOf(880.0, 587.0)
            val length = SAMPLE_RATE * 7 / 100
            val out = ByteBuffer.allocate(notes.size * length * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (note in notes) for (i in 0 until length) {
                // Fading each note in and out avoids clicks.
                val fade = sin(PI * i / length)
                out.putShort((sin(2 * PI * note * i / SAMPLE_RATE) * fade * 0.25 * Short.MAX_VALUE).toInt().toShort())
            }
            return out.array()
        }
    }
}
