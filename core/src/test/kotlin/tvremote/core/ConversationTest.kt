package tvremote.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConversationTest {
    private val conversation = Conversation()

    @Test
    fun tryAgainMeansTheLastRequest() {
        assertNull(conversation.retry("try again"))
        conversation.add("christmas parade live tv", emptyList(), "The connection dropped", failed = true)
        for (text in listOf("Try again", "try that again please", "retry", "Again!")) {
            assertEquals("christmas parade live tv", conversation.retry(text)?.request, text)
        }
        assertNull(conversation.retry("watch born again"))
    }

    @Test
    fun okAnswersOnlyWhatTheAppSaid() {
        assertFalse(conversation.isAnswer("ok"))
        conversation.add("volume up", listOf(Action.Press(Button.VOLUME_UP)))
        assertFalse(conversation.isAnswer("ok"), "it is the OK button here")
        conversation.add("christmas parade", emptyList(), "Should I search YouTube for it?")
        for (text in listOf("Ok", "yes please", "Sure, go ahead", "no")) assertTrue(conversation.isAnswer(text), text)
        assertFalse(conversation.isAnswer("volume up"))
        conversation.add("x", emptyList(), "The connection dropped", failed = true)
        assertFalse(conversation.isAnswer("ok"))
    }

    @Test
    fun remembersFailuresAndForgetsOldRequests() {
        val steps = listOf(Action.OpenApp("Netflix"))
        conversation.add("open netflix", steps)
        conversation.failed(steps, "")
        assertTrue(conversation.past.single().failed)
        repeat(9) { conversation.add("request $it", emptyList(), "no") }
        assertEquals(6, conversation.past.size)
    }
}
