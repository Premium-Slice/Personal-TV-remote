package tvremote.core

/** An earlier request and what the app did or [reply] said, so that "another one" and "the sequel" make sense. */
data class Past(val request: String, val steps: List<Action>, val reply: String = "", val failed: Boolean = false)

/** The last few requests. They are kept only while the app is open. */
class Conversation {
    var past = emptyList<Past>()
        private set

    fun add(request: String, steps: List<Action>, reply: String = "", failed: Boolean = false) {
        past = (past + Past(request, steps, reply, failed)).takeLast(LIMIT)
    }

    /** Notes that the last request with these [steps] did not work. */
    fun failed(steps: List<Action>, reply: String) {
        past = past.map { if (it.steps === steps) it.copy(reply = reply, failed = true) else it }
    }

    /** What "try again" means now, or null if [text] asks for something else. */
    fun retry(text: String): Past? = past.lastOrNull().takeIf { plain(text).matches(RETRY) }

    /** True if [text] only makes sense as an answer to what the app said last. On its own, "ok" is a button. */
    fun isAnswer(text: String): Boolean {
        val last = past.lastOrNull() ?: return false
        return last.steps.isEmpty() && !last.failed && last.reply.isNotEmpty() && plain(text).matches(ANSWER)
    }

    private fun plain(text: String) = text.lowercase().filter { it.isLetter() || it == ' ' }.trim().replace(Regex(" +"), " ")

    private companion object {
        const val LIMIT = 6
        val RETRY = Regex("""(?:please )?(?:(?:ok |okay )?(?:try|do|run) (?:it |that |this )?again|again|retry|one more time)(?: please)?""")
        val ANSWER = Regex("""(?:ok|okay|yes|yeah|yep|yup|sure|no|nope|do it|do that|go ahead|go for it|sounds good|please do)(?: (?:please|thanks|thank you|do it|do that|go ahead|sure))*""")
    }
}
