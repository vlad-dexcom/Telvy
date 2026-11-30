package tv.telvy.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.koin.dsl.module
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.Account
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** home-personalized AC-23 (TelvyApp with fakes): the fallback notice's Sign in and the feed after sign-in. */
@OptIn(ExperimentalTestApi::class)
class TelvyAppHomeUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val expired = Account("0123456789abcdef0123456789abcdef", "Jane Doe", null, emptyList())
    private val renewed = Account("fedcba9876543210fedcba9876543210", "Jane Doe", null, emptyList())
    private val video = Video(
        VideoId("aaaaaaaaaaa"),
        "Personal clip",
        ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
        4.minutes,
        1,
        null,
        emptyList(),
        isLive = false,
    )

    /** The account's credentials were rejected; signing in again makes [renewed] active. */
    private inner class ReauthAuth : AuthRepository {
        override val accounts = MutableStateFlow(listOf(AuthAccount(expired, AccountStatus.SignedIn)))
        override val activeAccount = MutableStateFlow<Account?>(expired)
        override val loadState = MutableStateFlow(AuthLoadState.Loaded)

        override suspend fun isSecureStorageAvailable(): Boolean = true

        override fun signIn(): Flow<DeviceFlowState> = flow {
            accounts.value = listOf(AuthAccount(renewed, AccountStatus.SignedIn))
            activeAccount.value = renewed
            emit(DeviceFlowState.SignedIn(renewed))
        }

        override suspend fun switchTo(accountId: String): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun switchToGuest() {
            activeAccount.value = null
        }

        override suspend fun signOut(accountId: String): AppResult<Unit> = AppResult.Success(Unit)
    }

    private val auth = ReauthAuth()

    /** 401 for the expired account, the personal feed for the renewed one. */
    private val youtube = object : AuthenticatedYouTube by FakeAuthenticatedYouTube() {
        override suspend fun homeFeed(topic: HomeTopic): AppResult<HomeFeed> =
            if (auth.activeAccount.value?.id == renewed.id) {
                val section = FeedSection("Recommended", listOf(FeedEntry(ContentItem.VideoItem(video))), null)
                AppResult.Success(HomeFeed(emptyList(), listOf(section), null))
            } else {
                AppResult.Failure(AppError.AuthRequired(AuthRequiredReason.ReauthRequired, "401"))
            }
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private fun ComposeUiTest.awaitReal(condition: () -> Boolean) {
        repeat(RealWaitSteps) {
            waitForIdle()
            if (condition()) return
            Thread.sleep(RealWaitStepMs)
        }
        waitForIdle()
        assertTrue(condition(), "condition not met in real time")
    }

    /** AC-23: the notice's Sign in opens SignInRoute; after sign-in Home shows the personal feed. */
    @Test
    fun ac23NoticeSignInThenPersonalFeed() = runComposeUiTest {
        start(
            module {
                single<AuthRepository> { auth }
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
        val notice = "Sign in again to see your recommendations. Showing popular videos."
        awaitReal { onAllNodes(hasText(notice)).fetchSemanticsNodes().isNotEmpty() }

        onNodeWithTag("home_notice_action").performSemanticsAction(SemanticsActions.OnClick)
        awaitReal { signInVisited }
        val personalCard = hasContentDescription("Personal clip", substring = true)
        awaitReal { onAllNodes(personalCard).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(runOnIdle { nav.currentDestination?.hasRoute<HomeRoute>() == true })
        assertTrue(onAllNodes(hasText(notice)).fetchSemanticsNodes().isEmpty())
    }
}

private const val RealWaitSteps = 100
private const val RealWaitStepMs = 50L
