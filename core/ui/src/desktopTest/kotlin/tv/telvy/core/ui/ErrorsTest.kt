package tv.telvy.core.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.designsystem.theme.TelvyTheme
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** AC-12: localized error messages and retryability. */
@OptIn(ExperimentalTestApi::class)
class ErrorsTest {
    private val previous = Locale.getDefault()
    private val secret = "developer detail https://x/?sig=1"

    private val errors: List<AppError> = listOf(
        AppError.Network(secret),
        AppError.Http(500, secret),
        AppError.Security(secret),
        AppError.Storage(secret),
        AppError.Unknown(secret),
        AppError.Parsing(secret),
    ) + UnavailableReason.entries.map { AppError.Unavailable(it, secret) } +
        AuthRequiredReason.entries.map { AppError.AuthRequired(it, secret) }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    @Test
    fun ac12EveryErrorTypeAndReasonHasADistinctResource() {
        val resources = errors.map { it.messageResource() }
        assertEquals(resources.size, resources.toSet().size)
        var texts = emptyList<String>()
        runComposeUiTest {
            setContent { texts = errors.map { it.localizedMessage() } }
            waitForIdle()
        }
        assertEquals(errors.size, texts.toSet().size)
        texts.forEach { assertFalse(secret in it || "developer" in it, it) }
    }

    @Test
    fun ac12OnlyBotCheckIsRetryableAmongUnavailable() {
        UnavailableReason.entries.forEach {
            assertEquals(it == UnavailableReason.BotCheck, AppError.Unavailable(it, "").isRetryable, it.name)
        }
        assertTrue(AppError.Network("").isRetryable)
        assertTrue(AppError.Http(503, "").isRetryable)
    }

    @Test
    fun ac12AuthRequiredIsNeverRetryableAndPromptsSignIn() = runComposeUiTest {
        AuthRequiredReason.entries.forEach { assertFalse(AppError.AuthRequired(it, "").isRetryable, it.name) }
        setContent {
            TelvyTheme {
                ErrorState(error = AppError.AuthRequired(AuthRequiredReason.ReauthRequired, "x"), onRetry = {})
            }
        }
        onNodeWithText("Your sign-in has expired. Sign in again.").assertExists()
        onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test
    fun ac12ErrorStateHidesRetryForNonRetryableErrors() = runComposeUiTest {
        var retryable by mutableStateOf(true)
        setContent {
            TelvyTheme {
                ErrorState(
                    error = if (retryable) {
                        AppError.Network("x")
                    } else {
                        AppError.Unavailable(UnavailableReason.Private, "x")
                    },
                    onRetry = {},
                )
            }
        }
        onNodeWithText("Retry").assertExists()
        retryable = false
        waitForIdle()
        onNodeWithText("This content is private.").assertExists()
        onNodeWithText("Retry").assertDoesNotExist()
    }
}
