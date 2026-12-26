package tvremote.core

import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

class TextSyncTest {
    private var box = ""

    private inline fun <reified T> fake(): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        when (method.name) {
            "type" -> box += args[0]
            "deleteLetters" -> box = box.dropLast(args[0] as Int)
            "clearText" -> box = ""
            else -> error(method.name)
        }
        null
    } as T

    private val sync = TextSync(fake(), fake())

    @Test
    fun followsAutocorrectAndSwipe() {
        for (typed in listOf("t", "teh", "the ", "the matrix reloaded", "the matrix", "a matrix", "", "Amélie’s")) {
            sync.update(typed)
            assertEquals(TextSync.plain(typed), box)
        }
        assertEquals("Amelie's", box)
    }

    @Test
    fun clearsTextItDidNotType() {
        box = "old"
        sync.clear()
        sync.update("new")
        assertEquals("new", box)
    }
}
