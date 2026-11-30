package tv.telvy.feature.auth

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.data.auth.AuthError
import tv.telvy.data.auth.DeviceFlowState
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per AC plus the copy/connection-hint regressions.
class SignInScreenTest {
    private val url = "https://www.google.com/device"
    private val qr = QrEncoder.Default.encode("$url?user_code=ABCD-EFGH")
    private val showCode = SignInUiState.ShowCode("ABCD-EFGH", url, qr, 245.seconds)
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

    /** AC-36: code, URL text and the QR node with its localized description; Compact stacks, Expanded side by side. */
    @Test
    fun ac36ShowCodeContentAndLayouts() = runComposeUiTest {
        var compact by mutableStateOf(true)
        setContent {
            if (compact) {
                Device(DeviceType.Phone, 360, 800) { SignInContent(showCode, {}, {}) }
            } else {
                Device(DeviceType.Desktop, 1280, 800) { SignInContent(showCode, {}, {}) }
            }
        }
        repeat(2) {
            onNodeWithText("ABCD-EFGH").assertExists()
            onNodeWithText("Go to $url on your phone or computer and enter the code").assertExists()
            onNodeWithText("Code expires in 4:05").assertExists()
            onNodeWithContentDescription("QR code to open the sign-in page").assertExists()
            val code = onNodeWithTag(SignInTags.CODE).getUnclippedBoundsInRoot()
            val qrBounds = onNodeWithTag(SignInTags.QR).getUnclippedBoundsInRoot()
            if (compact) {
                assertTrue(qrBounds.top >= code.bottom, "Compact: QR below the code")
            } else {
                assertTrue(qrBounds.right <= code.left, "Expanded: QR left of the code")
                assertTrue(qrBounds.bottom > code.top && qrBounds.top < code.bottom, "Expanded: side by side")
            }
            compact = false
            waitForIdle()
        }
    }

    /** AC-37 (TV): no "Open in browser", Cancel has initial focus; QR at least 200 dp. */
    @Test
    fun ac37TvHasNoBrowserButtonAndFocusesCancel() = runComposeUiTest {
        setContent { Device(DeviceType.Tv, 1920, 1080) { SignInContent(showCode, {}, {}) } }
        waitForIdle()
        assertEquals(0, count(SignInTags.OPEN_BROWSER))
        onNodeWithTag(SignInTags.CANCEL).assertIsFocused()
        assertTrue(onNodeWithTag(SignInTags.QR).getUnclippedBoundsInRoot().let { it.right - it.left } >= 200.dp)
    }

    /** AC-37 (Phone/Desktop): "Open in browser" opens exactly the validated URL. */
    @Test
    fun ac37OpenInBrowserOnPhoneAndDesktop() {
        listOf(DeviceType.Phone, DeviceType.Desktop).forEach { type ->
            runComposeUiTest {
                val opened = mutableListOf<String>()
                val handler = object : UriHandler {
                    override fun openUri(uri: String) {
                        opened += uri
                    }
                }
                setContent {
                    CompositionLocalProvider(LocalUriHandler provides handler) {
                        Device(type, 1280, 800) { SignInContent(showCode, {}, {}) }
                    }
                }
                onNodeWithText("Open in browser").performClick()
                assertEquals(listOf(url), opened, type.name)
                assertTrue(onNodeWithTag(SignInTags.QR).getUnclippedBoundsInRoot().let { it.right - it.left } >= 160.dp)
            }
        }
    }

    /** Bug fix: an explicit Copy button on every device type copies exactly the user code and confirms it. */
    @Test
    fun copyCodeButtonCopiesOnlyTheUserCode() {
        DeviceType.entries.forEach { type ->
            runComposeUiTest {
                val clipboard = RecordingClipboard()
                setContent {
                    CompositionLocalProvider(LocalClipboard provides clipboard) {
                        Device(type, 1920, 1080) { SignInContent(showCode, {}, {}) }
                    }
                }
                onNodeWithText("Copy code").performClick()
                waitUntil { clipboard.texts.isNotEmpty() }
                assertEquals(listOf("ABCD-EFGH"), clipboard.texts, type.name)
                onNodeWithText("Copied").assertExists()
            }
        }
    }

    /** Bug fix: repeated network failures while polling keep the code on screen with a hint (no error screen). */
    @Test
    fun connectionProblemShowsHintAndKeepsTheCode() = runComposeUiTest {
        var problem by mutableStateOf(true)
        setContent {
            Device(DeviceType.Phone, 360, 800) { SignInContent(showCode.copy(connectionProblem = problem), {}, {}) }
        }
        onNodeWithText("No connection. Still waiting for the sign-in, check the network.").assertExists()
        onNodeWithText("ABCD-EFGH").assertExists()
        problem = false
        waitForIdle()
        assertEquals(0, count(SignInTags.CONNECTION_PROBLEM))
    }

    /** AC-38: StorageUnavailable shows the explanation and Close only (no code, no QR). */
    @Test
    fun ac38StorageUnavailableShowsCloseOnly() = runComposeUiTest {
        var closed = 0
        setContent {
            Device(DeviceType.Tv, 1920, 1080) {
                SignInContent(SignInUiState.Error(SignInErrorReason.StorageUnavailable), {}, { closed++ })
            }
        }
        onNodeWithText("Secret Service keyring", substring = true).assertExists()
        assertEquals(1, count(SignInTags.CLOSE))
        listOf(SignInTags.RETRY, SignInTags.CANCEL, SignInTags.QR, SignInTags.CODE).forEach {
            assertEquals(0, count(it), it)
        }
        onNodeWithText("Close").performClick()
        assertEquals(1, closed)
    }

    /** AC-38: Expired shows "Get new code"; Enter / DirectionCenter trigger retry() (a new sign-in flow). */
    @Test
    fun ac38ExpiredGetNewCodeRetriesWithKeys() = runComposeUiTest {
        val repository = FakeAuthRepository()
        val viewModel = SignInViewModel(repository, Clock.System, fakeQr)
        setContent { Device(DeviceType.Tv, 1920, 1080) { SignInScreen(viewModel, {}, {}) } }
        waitUntil { repository.sessions.size == 1 }
        repository.finish(DeviceFlowState.Failed(AuthError.CodeExpired))
        waitUntil { count(SignInTags.RETRY) == 1 }
        onNodeWithText("Get new code").assertExists()
        waitForIdle()
        onNodeWithTag(SignInTags.RETRY).assertIsFocused()
        press(Key.Enter)
        waitUntil { repository.sessions.size == 2 }
        repository.finish(DeviceFlowState.Failed(AuthError.CodeExpired))
        waitUntil { count(SignInTags.RETRY) == 1 }
        waitForIdle()
        press(Key.DirectionCenter)
        waitUntil { repository.sessions.size == 3 }
        viewModel.cancel()
    }

    /** AC-39: Success invokes onSignedIn exactly once; Cancel invokes cancel() and onClose(). */
    @Test
    fun ac39SuccessIsReportedOnce() = runComposeUiTest {
        val repository = FakeAuthRepository()
        val viewModel = SignInViewModel(repository, Clock.System, fakeQr)
        val signedIn = mutableListOf<String>()
        var closed = 0
        var device by mutableStateOf(DeviceType.Phone)
        setContent {
            Device(device, 1280, 800) { SignInScreen(viewModel, { signedIn += it.id }, { closed++ }) }
        }
        waitUntil { repository.sessions.size == 1 }
        repository.finish(DeviceFlowState.SignedIn(sampleAccount))
        waitUntil { signedIn.isNotEmpty() }
        device = DeviceType.Desktop // recomposition must not report again
        waitForIdle()
        assertEquals(listOf(sampleAccount.id), signedIn)
        assertEquals(0, closed)
    }

    @Test
    fun ac39CancelStopsTheFlowAndCloses() = runComposeUiTest {
        val repository = FakeAuthRepository()
        val viewModel = SignInViewModel(repository, Clock.System, fakeQr)
        var closed = 0
        setContent { Device(DeviceType.Phone, 1280, 800) { SignInScreen(viewModel, {}, { closed++ }) } }
        waitUntil { repository.sessions.size == 1 }
        repository.emit(DeviceFlowState.AwaitingUser("ABCD-EFGH", url, url, Clock.System.now() + 10.minutes))
        waitUntil { count(SignInTags.CANCEL) == 1 }
        onNodeWithTag(SignInTags.CANCEL).performClick()
        waitUntil { repository.cancelled == 1 }
        assertEquals(1, closed)
    }
}

/** Records the plain text of every entry set on it. */
@OptIn(ExperimentalComposeUiApi::class)
private class RecordingClipboard : Clipboard {
    val texts = mutableListOf<String>()

    override suspend fun getClipEntry(): ClipEntry? = null

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val transferable = clipEntry?.nativeClipEntry as Transferable
        texts += transferable.getTransferData(DataFlavor.stringFlavor) as String
    }
}
