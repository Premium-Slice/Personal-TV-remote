package tvremote.app

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

object PhoneMicrophone : Microphone {
    // The button asks for permission before it records.
    @SuppressLint("MissingPermission")
    override fun open(): Recording {
        val room = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(room, SAMPLE_RATE),
            )
        } catch (e: IllegalArgumentException) {
            throw IOException("This phone's microphone can't be used", e)
        } catch (e: SecurityException) {
            throw IOException("Allow the microphone for TV Remote first", e)
        }
        try {
            recorder.startRecording()
        } catch (e: IllegalStateException) {
            recorder.release()
            throw IOException("Another app is using the microphone", e)
        }
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            recorder.release()
            throw IOException("Another app is using the microphone")
        }
        return object : Recording {
            override fun read(buffer: ByteArray) = recorder.read(buffer, 0, buffer.size)
            override fun close() {
                recorder.stop()
                recorder.release()
            }
        }
    }
}

/** The phone's sound settings apply, so a phone on silent stays silent. */
fun playSound(sound: ByteArray) {
    val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
        )
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
        )
        .setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(sound.size)
        .build()
    track.write(sound, 0, sound.size)
    track.play()
    thread {
        Thread.sleep(sound.size * 1000L / (SAMPLE_RATE * 2) + 200)
        track.release()
    }
}

/** Before Android 13, the phone's recognition can't take the app's own recording. */
object NoSpeech : Speech {
    override fun listen(names: List<String>) = throw IOException("Talking to the remote needs Android 13 or newer")
}

/**
 * Android's own speech recognition. The app records by itself and passes the sound on, because
 * the recognizer would play its own beep, start late and stop at the first pause.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class PhoneSpeech(private val context: Context) : Speech {
    override fun listen(names: List<String>): Speech.Session = PhoneSession(context, services(), names)

    /** Other makers' assistants can answer to the same request without ever giving results, so Google's go first. */
    private fun services(): List<ComponentName> = context.packageManager
        .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
        .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        .filter { it.packageName in GOOGLE }
        .sortedBy { GOOGLE.indexOf(it.packageName) }

    private companion object {
        val GOOGLE = listOf("com.google.android.tts", "com.google.android.googlequicksearchbox", "com.google.android.as")
    }
}

/** Must be used on the main thread, except for [hear]. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class PhoneSession(
    private val context: Context,
    private val services: List<ComponentName>,
    private val names: List<String>,
) : Speech.Session {
    private val sound = Sound()
    private val result = CompletableDeferred<Unit>()
    private val done = mutableListOf<String>()
    private var partial = ""
    private var problem: IOException? = null
    private var attempt: Attempt? = null
    private var restarts = 0

    override val text get() = (done + partial).filter(String::isNotBlank).joinToString(" ") { it.trim() }

    init {
        tryService(0)
    }

    override fun hear(sound: ByteArray) = this.sound.add(sound)

    override suspend fun finish(): String {
        sound.end()
        // The end of the sound is enough for most recognizers. The rest have to be told.
        withTimeoutOrNull(1_500) { result.await() } ?: run {
            attempt?.recognizer?.stopListening()
            withTimeoutOrNull(4_000) { result.await() }
        }
        val text = text
        if (text.isEmpty() && (problem != null || !result.isCompleted)) throw problem ?: IOException("The phone's speech recognition didn't answer")
        return text
    }

    override fun cancel() {
        sound.end()
        attempt?.close()
        attempt = null
    }

    private fun tryService(index: Int, from: Int = 0) {
        attempt?.close()
        attempt = null
        val service = services.getOrNull(index) ?: return fail(problem ?: IOException("This phone has no speech recognition"))
        attempt = Attempt(index, service, from)
    }

    private fun fail(problem: IOException) {
        this.problem = problem
        result.complete(Unit)
    }

    private inner class Attempt(private val index: Int, service: ComponentName, from: Int) : RecognitionListener {
        private val pipe = ParcelFileDescriptor.createPipe()
        private val player = sound.play(ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]), from)
        val recognizer: SpeechRecognizer = SpeechRecognizer.createSpeechRecognizer(context, service)
        private var closed = false

        init {
            recognizer.setRecognitionListener(this)
            recognizer.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                    // Pauses don't end the request. Only the end of the sound does.
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                    .putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(names.take(MAX_NAMES))),
            )
        }

        fun close() {
            closed = true
            recognizer.destroy()
            // This also stops the player if the recognizer never read the sound.
            pipe[0].close()
        }

        private fun words(results: Bundle?) = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

        private fun keep(results: Bundle?) {
            done += words(results).ifEmpty { partial }
            partial = ""
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!closed) words(partialResults).takeIf(String::isNotEmpty)?.let { partial = it }
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            if (!closed) keep(segmentResults)
        }

        override fun onEndOfSegmentedSession() {
            if (!closed) next()
        }

        override fun onResults(results: Bundle?) {
            if (closed) return
            keep(results)
            next()
        }

        /** Some recognizers stop at a pause anyway, so what came after it goes into another request. */
        private fun next() {
            if (partial.isNotEmpty()) keep(null)
            if (player.reachedEnd || restarts++ == MAX_RESTARTS) result.complete(Unit) else tryService(index, player.position)
        }

        override fun onError(error: Int) {
            if (closed) return
            when {
                error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> next()
                text.isNotEmpty() -> result.complete(Unit)
                else -> {
                    problem = IOException(
                        when (error) {
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs the internet right now. Check your connection"
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow the microphone for TV Remote and for Google in the phone's settings"
                            else -> "The phone's speech recognition didn't work (error $error)"
                        },
                    )
                    tryService(index + 1)
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val MAX_NAMES = 100
        const val MAX_RESTARTS = 15
    }
}

/** Keeps the recording, so that a recognizer that starts late or steps in for another still gets all of it. */
internal class Sound {
    private val lock = Object()
    private val all = object : ByteArrayOutputStream() {
        fun from(position: Int): ByteArray = buf.copyOfRange(position, count)
    }
    private var ended = false

    fun add(sound: ByteArray) = synchronized(lock) {
        all.write(sound)
        lock.notifyAll()
    }

    fun end() = synchronized(lock) {
        ended = true
        lock.notifyAll()
    }

    private fun after(position: Int): ByteArray? = synchronized(lock) {
        while (all.size() <= position && !ended) lock.wait()
        if (all.size() <= position) null else all.from(position)
    }

    fun play(out: ParcelFileDescriptor.AutoCloseOutputStream, from: Int) = Player(out, from)

    inner class Player(out: ParcelFileDescriptor.AutoCloseOutputStream, from: Int) {
        @Volatile
        var position = from
            private set

        val reachedEnd get() = synchronized(lock) { ended && position >= all.size() }

        init {
            thread(name = "speech") {
                try {
                    out.use {
                        while (true) {
                            val sound = after(position) ?: break
                            it.write(sound)
                            position += sound.size
                        }
                    }
                } catch (e: IOException) {
                    // The recognizer closed its end.
                }
            }
        }
    }
}
