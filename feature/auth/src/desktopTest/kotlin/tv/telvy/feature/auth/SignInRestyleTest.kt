package tv.telvy.feature.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.TelvyTypography
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.ui.TelvyIcon
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.util.Locale
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** screens-restyle AC-45, AC-46, AC-48, AC-49 (sign-in, §3.9); AC-47 = SignInScreenTest (auth AC-36…AC-39a). */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per AC plus small pixel helpers.
class SignInRestyleTest {
    private val url = "https://www.google.com/device"
    private val colors = darkTelvyColors()
    private var previousLocale: Locale = Locale.getDefault()

    @BeforeTest
    fun english() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
    }

    @AfterTest
    fun restore() {
        Locale.setDefault(previousLocale)
    }

    private fun showCode(code: String, remaining: Int = 245) =
        SignInUiState.ShowCode(code, url, QrEncoder.Default.encode("$url?user_code=$code"), remaining.seconds)

    @Composable
    private fun Screen(type: DeviceType, width: Int, height: Int, content: @Composable () -> Unit) {
        Box(Modifier.requiredSize(width.dp, height.dp)) { Device(type, width, height, content) }
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    private val sizes = listOf(
        Triple(DeviceType.Tv, 960, 540),
        Triple(DeviceType.Desktop, 1280, 800),
        Triple(DeviceType.Phone, 360, 800),
    )

    /**
     * AC-45: the code node's text is exactly the user code; an 8-character code on TV, Desktop and a 360 dp phone is
     * one line without ellipsis or clipping. A real 11-character code steps down to `headlineMedium` on the phone
     * instead of clipping, and stays `displayLarge` where it fits.
     */
    @Test
    fun ac45CodeIsOneLineAndNeverTruncated() {
        sizes.forEach { (type, width, height) ->
            listOf("ABCD-EFGH", "ABC-DEF-GHI").forEach { code ->
                runComposeUiTest {
                    var typography: TelvyTypography? = null
                    setContent {
                        Screen(type, width, height) {
                            typography = TelvyTheme.typography
                            SignInContent(showCode(code), {}, {})
                        }
                    }
                    waitForIdle()
                    val node = onNodeWithTag(SignInTags.CODE)
                    assertEquals(
                        listOf(code),
                        node.fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text },
                        "$type",
                    )
                    val layout = node.textLayout()
                    assertEquals(1, layout.lineCount, "$type $code")
                    assertFalse(layout.hasVisualOverflow, "$type $code overflow")
                    assertFalse(layout.isLineEllipsized(0), "$type $code ellipsis")
                    val fontSize = layout.layoutInput.style.fontSize
                    val styles = typography!!
                    if (type == DeviceType.Phone && code.length > 9) {
                        assertEquals(styles.headlineMedium.fontSize, fontSize, "$type $code steps down")
                    }
                    if (type != DeviceType.Phone) {
                        assertEquals(styles.displayLarge.fontSize, fontSize, "$type $code displayLarge")
                    }
                    assertEquals("tnum", layout.layoutInput.style.fontFeatureSettings, "tabular figures")
                }
            }
        }
    }

    /**
     * AC-46: with the restyled screen composed (on a white plate), every QR canvas pixel is exactly black or white,
     * the canvas border (quiet zone) is pure white and the QR is not focusable (so no focus ring is drawn on it).
     */
    @Test
    fun ac46QrStaysBlackOnWhiteAndUnfocusable() {
        listOf(DeviceType.Tv, DeviceType.Phone).forEach { type ->
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f)) {
                        Screen(type, 1280, 800) { SignInContent(showCode("ABCD-EFGH"), {}, {}) }
                    }
                }
                waitForIdle()
                val qr = onNodeWithTag(SignInTags.QR)
                assertFalse(SemanticsProperties.Focused in qr.fetchSemanticsNode().config, "QR not focusable")
                val map = qr.captureToImage().toPixelMap()
                for (y in 0 until map.height) {
                    for (x in 0 until map.width) {
                        val c = map[x, y]
                        assertTrue(c == Color.Black || c == Color.White, "$type ($x, $y) = $c")
                        val border = x in setOf(0, map.width - 1) || y in setOf(0, map.height - 1)
                        if (border) {
                            assertEquals(Color.White, c, "$type border ($x, $y)")
                        }
                    }
                }
            }
        }
    }

    private fun ComposeUiTest.countdownPixels(): List<Color> {
        val map = onNodeWithTag(SignInTags.COUNTDOWN).captureToImage().toPixelMap()
        return (0 until map.height).flatMap { y -> (0 until map.width).map { x -> map[x, y] } }
    }

    private fun Color.near(other: Color): Boolean =
        abs(red - other.red) <= TOLERANCE &&
            abs(green - other.green) <= TOLERANCE &&
            abs(blue - other.blue) <= TOLERANCE

    /**
     * AC-48: the connection hint is a TelvyNotice(Warning) with its tag (the code stays visible); the countdown is
     * `onSurfaceVariant` at 61 s and `error` at 59 s.
     */
    @Test
    fun ac48ConnectionHintAndCountdownColour() = runComposeUiTest {
        var state by mutableStateOf(showCode("ABCD-EFGH", remaining = 61))
        setContent { Screen(DeviceType.Desktop, 1280, 800) { SignInContent(state, {}, {}) } }
        waitForIdle()
        val above = countdownPixels()
        assertTrue(above.any { it.near(colors.onSurfaceVariant) }, "61 s: onSurfaceVariant")
        assertFalse(above.any { it.near(colors.error) }, "61 s: no error colour")
        state = showCode("ABCD-EFGH", remaining = 59).copy(connectionProblem = true)
        waitForIdle()
        val below = countdownPixels()
        assertTrue(below.any { it.near(colors.error) }, "59 s: error")
        assertFalse(below.any { it.near(colors.onSurfaceVariant) }, "59 s: no onSurfaceVariant")
        onNodeWithTag(SignInTags.CONNECTION_PROBLEM).assertExists()
        onNodeWithText("No connection. Still waiting for the sign-in, check the network.").assertExists()
        onNodeWithTag(SignInTags.CODE).assertExists()
        // The notice's warning icon is drawn in the error role next to its text.
        val notice = onNodeWithTag(SignInTags.CONNECTION_PROBLEM).captureToImage().toPixelMap()
        val errorPixels = (0 until notice.height).sumOf { y ->
            (0 until notice.width).count {
                notice[it, y].near(colors.error)
            }
        }
        assertTrue(errorPixels > 0)
    }

    /**
     * AC-49: Copy code shows the ContentCopy icon before and the Check icon with "Copied" after; the clipboard holds
     * only the user code (no URL, no whitespace).
     */
    @Test
    fun ac49CopyCodeIconsAndClipboard() = runComposeUiTest {
        val clipboard = TextClipboard()
        setContent {
            CompositionLocalProvider(LocalClipboard provides clipboard) {
                Screen(DeviceType.Desktop, 1280, 800) {
                    SignInContent(showCode("ABCD-EFGH"), {}, {})
                }
            }
        }
        waitForIdle()
        onNodeWithTag(SignInTags.COPY_ICON, useUnmergedTree = true).assertExists()
        onNodeWithTag(SignInTags.COPY_ICON_DONE, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Copy code").assertExists()
        val before = glyph(onNodeWithTag(SignInTags.COPY_ICON, useUnmergedTree = true))
        // A semantics click: no pointer hover/press overlay on the button while its icon is compared.
        onNodeWithTag(SignInTags.COPY_CODE).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { clipboard.texts.isNotEmpty() }
        assertEquals(listOf("ABCD-EFGH"), clipboard.texts)
        onNodeWithText("Copied").assertExists()
        onNodeWithTag(SignInTags.COPY_ICON, useUnmergedTree = true).assertDoesNotExist()
        val after = glyph(onNodeWithTag(SignInTags.COPY_ICON_DONE, useUnmergedTree = true))
        assertTrue(before != after, "the icon changes from ContentCopy to Check")
        // The rendered glyph is the nearer reference (the button may place it at a sub-pixel offset).
        val copy = glyphOf(TelvyIcon.ContentCopy)
        val check = glyphOf(TelvyIcon.Check)
        assertTrue(distance(before, copy) < distance(before, check), "ContentCopy before copying")
        assertTrue(distance(after, check) < distance(after, copy), "Check after copying")
    }

    /** The drawn mask of an icon node: the light glyph pixels over the dark button/screen. */
    private fun ComposeUiTest.glyph(node: SemanticsNodeInteraction): List<Boolean> {
        val map = node.captureToImage().toPixelMap()
        return (0 until map.height).flatMap { y -> (0 until map.width).map { x -> map[x, y].luminance() > HALF } }
    }

    private fun distance(a: List<Boolean>, b: List<Boolean>): Int {
        assertEquals(a.size, b.size)
        return a.indices.count { a[it] != b[it] }
    }

    private fun glyphOf(icon: TelvyIcon): List<Boolean> {
        var mask = emptyList<Boolean>()
        runComposeUiTest {
            setContent {
                Device(DeviceType.Desktop, 1280, 800) {
                    TelvyIcon(icon, null, Modifier.testTag("ref"))
                }
            }
            waitForIdle()
            mask = glyph(onNodeWithTag("ref"))
        }
        return mask
    }

    private companion object {
        const val TOLERANCE = 8f / 255f
        const val HALF = 0.5f
    }
}

/** Records the plain text of every entry set on it. */
@OptIn(ExperimentalComposeUiApi::class)
private class TextClipboard : Clipboard {
    val texts = mutableListOf<String>()

    override suspend fun getClipEntry(): ClipEntry? = null

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val transferable = clipEntry?.nativeClipEntry as Transferable
        texts += transferable.getTransferData(DataFlavor.stringFlavor) as String
    }
}
