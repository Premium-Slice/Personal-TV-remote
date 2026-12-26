package tvremote.core

/** Infrared codes for the Samsung TV, encoded the way a Broadlink hub expects them. */
enum class TvCode(private val command: Int) {
    POWER_ON(0x99),
    POWER_OFF(0x98),
    HDMI_1(0xE9),
    HDMI_3(0xC2),
    LIVE_TV(0x1B),
    HOME(0x79),
    EXIT(0x2D),
    BACK(0x58),
    UP(0x60),
    DOWN(0x61),
    LEFT(0x65),
    RIGHT(0x62),
    OK(0x68),
    VOLUME_UP(0x07),
    VOLUME_DOWN(0x0B),
    MUTE(0x0F),
    CHANNEL_UP(0x12),
    CHANNEL_DOWN(0x10),
    CHANNEL_LIST(0x6B),
    GUIDE(0x4F),
    DIGIT_0(0x11),
    DIGIT_1(0x04),
    DIGIT_2(0x05),
    DIGIT_3(0x06),
    DIGIT_4(0x08),
    DIGIT_5(0x09),
    DIGIT_6(0x0A),
    DIGIT_7(0x0C),
    DIGIT_8(0x0D),
    DIGIT_9(0x0E),
    DASH(0x23);

    /** Codes that name a state are sent three times to be sure. A key is sent as one short press. */
    fun packet(): ByteArray = when (this) {
        POWER_ON, POWER_OFF, HDMI_1, HDMI_3, LIVE_TV -> Infrared.broadlinkPacket(Infrared.samsung(command, 100_000), repeats = 2)
        else -> Infrared.broadlinkPacket(Infrared.samsung(command, 45_000), repeats = KEY_REPEATS)
    }

    private companion object {
        const val KEY_REPEATS = 0
    }
}

internal object Infrared {
    private const val TICK_MICROS = 32.84
    private const val SAMSUNG_TV_ADDRESS = 0x07

    /** Samsung32: the address twice, the command, then the command inverted, lowest bit first. */
    fun samsung(command: Int, trailingGap: Int): IntArray {
        val bits = SAMSUNG_TV_ADDRESS or (SAMSUNG_TV_ADDRESS shl 8) or
            (command shl 16) or ((command xor 0xFF) shl 24)
        val pulses = mutableListOf(4500, 4500)
        for (i in 0 until 32) {
            pulses += 560
            pulses += if (bits ushr i and 1 == 1) 1690 else 560
        }
        pulses += 560
        pulses += trailingGap
        return pulses.toIntArray()
    }

    /** The hub sends the code once, and then [repeats] more times. */
    fun broadlinkPacket(pulses: IntArray, repeats: Int): ByteArray {
        val body = mutableListOf<Byte>()
        for (pulse in pulses) {
            val ticks = (pulse / TICK_MICROS).toInt()
            if (ticks >= 256) {
                body += 0
                body += (ticks shr 8).toByte()
            }
            body += ticks.toByte()
        }
        val header = byteArrayOf(0x26, repeats.toByte(), body.size.toByte(), (body.size shr 8).toByte())
        return header + body.toByteArray()
    }
}
