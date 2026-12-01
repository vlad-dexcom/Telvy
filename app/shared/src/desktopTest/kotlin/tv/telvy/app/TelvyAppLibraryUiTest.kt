package tv.telvy.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.Account
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import java.util.Collections
import java.util.Locale
import javax.swing.SwingUtilities
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** library AC-26 / AC-27 (TelvyApp with fakes). */
@OptIn(ExperimentalTestApi::class)
class TelvyAppLibraryUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val account = Account("0123456789abcdef0123456789abcdef", "Jane Doe", null, emptyList())
    private val video = Video(
        VideoId("aaaaaaaaaaa"),
        "Watched video",
        ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
        4.minutes,
        1,
        null,
        emptyList(),
        isLive = false,
    )
    private val youtube = FakeAuthenticatedYouTube().apply {
        historyResult = AppResult.Success(Page(listOf(FeedEntry(ContentItem.VideoItem(video))), null))
        subscribedChannelsResult = AppResult.Success(Page(emptyList(), null))
    }

    /** Signing in succeeds at once and makes [account] active. */
    private inner class SigningInAuth : AuthRepository {
        override val accounts = MutableStateFlow(emptyList<AuthAccount>())
        override val activeAccount = MutableStateFlow<Account?>(null)
        override val loadState = MutableStateFlow(AuthLoadState.Loaded)

        override suspend fun isSecureStorageAvailable(): Boolean = true

        override fun signIn(): Flow<DeviceFlowState> = flow {
            accounts.value = listOf(AuthAccount(account, AccountStatus.SignedIn))
            activeAccount.value = account
            emit(DeviceFlowState.SignedIn(account))
        }

        override suspend fun switchTo(accountId: String): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun switchToGuest() {
            activeAccount.value = null
        }

        override suspend fun signOut(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
    }

    /** Waits in real time: work moved off the main thread does not advance with the test clock. */
    private fun ComposeUiTest.awaitReal(condition: () -> Boolean) {
        repeat(RealWaitSteps) {
            waitForIdle()
            if (condition()) return
            Thread.sleep(RealWaitStepMs)
        }
        waitForIdle()
        assertTrue(condition(), "condition not met in real time")
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    /** AC-26: Library is the real screen; Sign in opens SignInRoute and a successful sign-in returns to Library. */
    @Test
    fun ac26SignInFromLibraryReturnsToTheAccountSections() = runComposeUiTest {
        start(
            module {
                single<AuthRepository> { SigningInAuth() }
                single<AuthenticatedYouTube> { youtube }
            },
        )
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        var signInVisited = false
        runOnIdle {
            nav.addOnDestinationChangedListener { _, destination, _ ->
                if (destination.hasRoute<SignInRoute>()) signInVisited = true
            }
        }
        item(TopLevelDestination.Library).performClick()
        waitUntil { onAllNodes(hasText("Nothing watched yet.")).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasText("Liked videos")).assertExists()

        onNode(hasText("Sign in")).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal { signInVisited }
        awaitReal { onAllNodes(hasText("Watched video")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(TopLevelDestination.Library, currentDestination())
        // The navigation's account entry names the account too (account-switcher §3.2): look in Library only.
        onNode(hasText("Jane Doe") and !hasTestTag(NavigationAccountTestTag)).assertExists()
        // History stays selected and now shows the account's history (library §3.5 "Account changes"). Home, still on
        // the back stack, follows the new account too (home-personalized §3.4).
        // Home's Continue watching row loads the same first page (continue-watching §3.4).
        assertEquals(setOf("history(false)"), youtube.calls.filterNot { it.startsWith("homeFeed") }.toSet())

        // Card callbacks use openVideoCard: on Desktop a video card opens the video details.
        onNode(hasText("Watched video")).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertTrue(runOnIdle { nav.currentDestination?.hasRoute<VideoRoute>() == true })
    }

    /**
     * AC-27: Koin start and Home create no AuthenticatedYouTube or PlaybackHistory; Home creates the database off the
     * main thread for a guest's Continue watching row (continue-watching §3.9); Library resolves PlaybackHistory once,
     * off the main thread.
     */
    @Test
    fun ac27LibraryResourcesAreCreatedLazily() = runComposeUiTest {
        val created = Collections.synchronizedList(mutableListOf<String>())
        start(
            module {
                single<AuthenticatedYouTube> {
                    created += "AuthenticatedYouTube"
                    youtube
                }
                single<PlaybackHistory> {
                    created += "PlaybackHistory(main=${SwingUtilities.isEventDispatchThread()})"
                    PlaybackHistory.None
                }
                single { PlaybackHistoryLoader(get<DispatcherProvider>().io) { getKoin().get<PlaybackHistory>() } }
                single<TelvyDatabase> {
                    created += "TelvyDatabase(main=${SwingUtilities.isEventDispatchThread()})"
                    get<DatabaseHandle>().database
                }
            },
        )
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        awaitReal { created.isNotEmpty() }
        waitForIdle()
        assertEquals(listOf("TelvyDatabase(main=false)"), created.toList())
        item(TopLevelDestination.Settings).performClick()
        waitForIdle()
        assertEquals(listOf("TelvyDatabase(main=false)"), created.toList())

        item(TopLevelDestination.Library).performClick()
        awaitReal { created.any { it.startsWith("PlaybackHistory") } }
        assertEquals(listOf("PlaybackHistory(main=false)"), created.filter { it.startsWith("PlaybackHistory") })
    }
}

private const val RealWaitSteps = 100
private const val RealWaitStepMs = 50L
