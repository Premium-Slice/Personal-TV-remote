package tvremote.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import org.jetbrains.skia.EncodedImageFormat
import tvremote.core.CubeKey
import tvremote.core.HubInfo

/** Draws every screen the way the window does, and keeps the pictures in build/screens. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreensTest {
    private val pictures = File("build/screens").apply { mkdirs() }
    private val back = BackStack()
    private var time = 0L

    private fun scene(viewModel: RemoteViewModel) = ImageComposeScene(400, 760, Density(1f)) {
        CompositionLocalProvider(LocalBackStack provides back) { RemoteTheme { App(viewModel) { false } } }
    }

    private fun ImageComposeScene.save(name: String) {
        repeat(20) { time += 50_000_000; render(time) }
        File(pictures, "$name.png").writeBytes(render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }

    @Test
    fun `draws the screens and goes back`() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val platform = DesktopPlatform(Files.createTempDirectory("screens").toFile(), TestLock)
        val setup = RemoteViewModel(platform)
        scene(setup).let { it.save("setup") }
        assertEquals(Screen.SETUP, setup.state.value.screen)

        ConfigStore(platform.storage).save(
            Config(CubeKey(byteArrayOf(1), byteArrayOf(2)), CubeConfig("127.0.0.1", "t", "c", "Den"), HubInfo("127.0.0.1", "aa:aa:aa:aa:aa:aa", 1, "h", false), GeminiChoice.Skipped),
        )
        val viewModel = RemoteViewModel(platform)
        scene(viewModel).let { scene ->
            scene.save("remote")
            scene.sendPointerEvent(PointerEventType.Press, Offset(200f, 680f))
            scene.sendPointerEvent(PointerEventType.Release, Offset(200f, 680f))
            scene.save("typing")
            assertTrue(viewModel.isTyping)
            assertTrue(back.goBack())
            scene.save("closed")
            assertTrue(!viewModel.isTyping)
            for (screen in listOf(Screen.ASK, Screen.SETTINGS, Screen.GEMINI, Screen.MICROPHONE)) {
                viewModel.show(screen)
                scene.save(screen.name.lowercase())
            }
            viewModel.show(Screen.ASK)
            scene.save("ask")
            assertTrue(back.goBack())
            assertEquals(Screen.REMOTE, viewModel.state.value.screen)
        }
    }
}
