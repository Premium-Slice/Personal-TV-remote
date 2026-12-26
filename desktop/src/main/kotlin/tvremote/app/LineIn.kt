package tvremote.app

import java.io.IOException
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineEvent
import javax.sound.sampled.LineUnavailableException

private val format = AudioFormat(SAMPLE_RATE.toFloat(), 16, 1, true, false)

/** The computer's default microphone. */
object LineIn : Microphone {
    override fun open(): Recording {
        val line = try {
            AudioSystem.getTargetDataLine(format).apply { open(format, SAMPLE_RATE) }
        } catch (e: LineUnavailableException) {
            throw IOException(BLOCKED, e)
        } catch (e: IllegalArgumentException) {
            throw IOException(BLOCKED, e)
        }
        line.start()
        return object : Recording {
            override fun read(buffer: ByteArray) = line.read(buffer, 0, buffer.size)
            override fun close() {
                line.stop()
                line.close()
            }
        }
    }

    private const val BLOCKED =
        "I couldn't open a microphone. Plug one in, and in Windows Settings, under Privacy, let desktop apps use the microphone"
}

/** The sound is a nicety, so a computer without speakers records in silence. */
fun playSound(sound: ByteArray) {
    try {
        val clip = AudioSystem.getClip()
        clip.addLineListener { if (it.type == LineEvent.Type.STOP) clip.close() }
        clip.open(format, sound, 0, sound.size)
        clip.start()
    } catch (e: LineUnavailableException) {
        return
    } catch (e: IllegalArgumentException) {
        return
    }
}
