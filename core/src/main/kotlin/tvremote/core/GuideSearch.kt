package tvremote.core

import java.io.IOException

/** The channel names on screen from top to bottom, and which of them is highlighted, if any. */
data class GuideView(val names: List<String>, val highlighted: Int?)

/** The live guide on the Cube's screen. */
interface CubeGuide {
    fun goHome()
    fun readGuide(): GuideView

    /** Moves the highlight down by [rows], or up if it is negative. */
    fun moveInGuide(rows: Int)
    fun openHighlighted()

    /** The number of the channel that was opened last. */
    fun lastChannelNumber(): Int?
    fun openCubeChannel(number: Int)
}

/**
 * Highlights a channel in the Cube's guide. The guide's order changes and fast presses can get
 * lost, so nothing counts until the channel's name is read back from the highlighted row.
 */
internal class GuideSearch(
    private val guide: CubeGuide,
    private val openGuide: () -> Unit,
    private val pause: (Long) -> Unit,
    private val cancelled: () -> Boolean,
) {
    class Cancelled : Exception()

    private var reads = 0

    /** Looks around the row where the channel used to be, then through the whole guide. */
    fun find(channel: CubeChannel): Boolean {
        toFirstRow()
        if (channel.row > 0) move(channel.row)
        var below = 0
        if (sweep(channel.name, NEARBY_SCREENS) { below += it }) return true
        move(-below)
        if (sweep(channel.name, NEARBY_SCREENS, up = true) {}) return true
        toFirstRow()
        return sweep(channel.name, MAX_READS) {}
    }

    /** Goes one screen at a time, each overlapping the last. */
    private fun sweep(name: String, screens: Int, up: Boolean = false, moved: (Int) -> Unit): Boolean {
        var before: GuideView? = null
        repeat(screens) {
            val view = read() ?: return false
            if (highlight(name, view)) return true
            // The highlight stops moving at the end of the guide.
            if (view == before) return false
            before = view
            val at = view.highlighted!!
            val last = view.names.lastIndex
            val rows = (if (up) at.takeIf { it > 0 } else (last - at).takeIf { it > 0 }) ?: last
            move(if (up) -rows.coerceAtLeast(1) else rows.coerceAtLeast(1))
            moved(rows.coerceAtLeast(1))
        }
        return false
    }

    private fun highlight(name: String, first: GuideView): Boolean {
        var view = first
        repeat(4) {
            val target = view.names.indexOf(name)
            if (target < 0) return false
            if (target == view.highlighted) return true
            move(target - view.highlighted!!)
            view = read() ?: return false
        }
        return false
    }

    private fun toFirstRow() {
        checkCancelled()
        openGuide()
        for (attempt in 1..GUIDE_CHECKS) {
            pause(1000)
            if (look().names.size >= 3) break
            if (attempt == GUIDE_CHECKS) throw IOException("The Cube's live guide didn't open")
        }
        repeat(8) {
            move(1)
            if (look().highlighted != null) return
        }
        throw IOException("I couldn't reach the channels in the Cube's guide")
    }

    /** Null when no channel is highlighted, such as above the first one. */
    private fun read(): GuideView? {
        repeat(3) { attempt ->
            if (attempt > 0) pause(SETTLE_MILLIS)
            look().takeIf { it.highlighted != null }?.let { return it }
        }
        return null
    }

    private fun look(): GuideView {
        checkCancelled()
        if (++reads > MAX_READS) throw IOException("I looked through the Cube's guide for too long, so I stopped")
        return guide.readGuide().also { checkCancelled() }
    }

    private fun move(rows: Int) {
        checkCancelled()
        if (rows == 0) return
        guide.moveInGuide(rows)
        pause(SETTLE_MILLIS)
    }

    private fun checkCancelled() {
        if (cancelled()) throw Cancelled()
    }

    private companion object {
        const val NEARBY_SCREENS = 7
        const val MAX_READS = 250
        const val GUIDE_CHECKS = 8
        const val SETTLE_MILLIS = 600L
    }
}
