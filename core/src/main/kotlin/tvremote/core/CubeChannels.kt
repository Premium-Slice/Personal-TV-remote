package tvremote.core

/** A channel in the Cube's live guide. [row] is only where it was once, because the guide's order changes. */
data class CubeChannel(val name: String, val row: Int, val otherNames: List<String> = emptyList())

/**
 * The channels in the Cube's live guide. Each has a number that opens it directly, which can only
 * be learned by playing it. [saved] holds numbers learned before, and [onLearn] gets each new set.
 */
class CubeChannels(
    text: String = builtIn,
    saved: Map<String, Int> = emptyMap(),
    private val onLearn: (Map<String, Int>) -> Unit = {},
) {
    private val known = text.lines().filter(String::isNotBlank).mapIndexed { row, line ->
        val parts = line.split('\t')
        val names = parts.getOrElse(2) { "" }.split(';').map(String::trim).filter(String::isNotEmpty)
        CubeChannel(parts[0], row, names) to parts.getOrElse(1) { "" }.toIntOrNull()
    }
    val all: List<CubeChannel> = known.map { it.first }

    /** Everyday names win, so "NBC" is the local station. */
    private val byName = all.associateBy { Channels.plain(it.name) } +
        all.flatMap { channel -> channel.otherNames.map { Channels.plain(it) to channel } }

    private var learned = saved
    private val builtInNumbers = known.mapNotNull { (channel, number) -> number?.let { channel.name to it } }.toMap()

    fun find(name: String): CubeChannel? =
        byName[Channels.plain(name)] ?: byName[Channels.plain(name.trim().replace(Channels.EXTRA, ""))]

    @Synchronized
    fun number(channel: CubeChannel): Int? = learned[channel.name] ?: builtInNumbers[channel.name]

    /** A number that belongs to another channel is an old reading, so it is not kept. */
    @Synchronized
    fun learn(channel: CubeChannel, number: Int): Boolean {
        if (all.any { it != channel && number(it) == number }) return false
        if (number(channel) != number) {
            learned = learned + (channel.name to number)
            onLearn(learned)
        }
        return true
    }

    private companion object {
        val builtIn by lazy {
            CubeChannels::class.java.getResourceAsStream("/tvremote/core/cube_channels.txt")!!.use { it.readBytes().decodeToString() }
        }
    }
}
