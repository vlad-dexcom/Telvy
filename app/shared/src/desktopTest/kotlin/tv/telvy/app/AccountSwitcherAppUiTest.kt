package tv.telvy.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import tv.telvy.feature.auth.AccountSwitcherTags
import java.util.Collections
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** account-switcher AC-20, AC-25, AC-27, AC-29: the switcher in the real [TelvyApp] (Koin, real screens, fakes). */
@OptIn(ExperimentalTestApi::class)
class AccountSwitcherAppUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val auth = SwitchingAuth()

    /** Home's personal feed: one video named after the identity the request was made as. */
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private val youtube = object : AuthenticatedYouTube by FakeAuthenticatedYouTube() {
        override suspend fun homeFeed(topic: HomeTopic): AppResult<HomeFeed> {
            val name = auth.activeAccount.value?.displayName ?: "guest"
            requests += name
            val section = FeedSection("Recommended", listOf(FeedEntry(ContentItem.VideoItem(clip(name)))), null)
            return AppResult.Success(HomeFeed(emptyList(), listOf(section), null))
        }
    }

    private fun clip(name: String) = Video(
        VideoId(name.take(1).repeat(11)),
        "Clip for $name",
        ChannelRef(ChannelId("UC" + "c".repeat(22)), "Channel"),
        4.minutes,
        1,
        null,
        emptyList(),
        isLive = false,
    )

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private fun startWithFakes() = start(
        module {
            single<AuthRepository> { auth }
            single<AuthenticatedYouTube> { youtube }
        },
    )

    private fun ComposeUiTest.awaitReal(condition: () -> Boolean) {
        repeat(RealWaitSteps) {
            waitForIdle()
            if (condition()) return
            Thread.sleep(RealWaitStepMs)
        }
        waitForIdle()
        assertTrue(condition(), "condition not met in real time")
    }

    private fun ComposeUiTest.shown(description: String) =
        onAllNodes(hasContentDescription(description, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.entryDescription(): String = onNodeWithTag(NavigationAccountTestTag)
        .fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString()

    /** AC-20: no entry on the phone (compact and 840 dp); the bottom bar keeps exactly the four destinations. */
    @Test
    fun ac20PhoneHasNoEntry() {
        listOf(360.dp to 640.dp, 840.dp to 600.dp).forEach { (width, height) ->
            runComposeUiTest {
                startWithFakes()
                app(DeviceType.Phone, width, height)
                TopLevelDestination.entries.forEach { item(it).assertExists() }
                onNodeWithTag(NavigationAccountTestTag).assertDoesNotExist()
                assertTrue(onAllNodes(hasTestTag(AccountSwitcherTags.NOTICE)).fetchSemanticsNodes().isEmpty())
            }
            org.koin.core.context.stopKoin()
        }
    }

    /**
     * AC-25 and AC-29: the entry appears once the repository loaded (the first frame did not wait for it); one press
     * switches A → B, Home drops A's feed and its next request is made as B.
     */
    @Test
    fun ac25SwitchReloadsHomeAsTheNewIdentity() = runComposeUiTest {
        startWithFakes()
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        awaitReal { "Anna Alpha" in entryDescription() }
        awaitReal { shown("Clip for Anna Alpha") }

        onNodeWithTag(NavigationAccountTestTag).performClick()
        awaitReal { shown("Clip for Boris Beta") }
        assertTrue(!shown("Clip for Anna Alpha"), "nothing loaded as A stays in Home")
        assertEquals("Boris Beta", requests.last())
        assertEquals(listOf("switchTo:${BorisAccount.id}"), auth.calls)
        assertTrue("Boris Beta" in entryDescription())
    }

    /** AC-27: "Manage accounts" shows Settings › Accounts; opening Settings later keeps the user's section. */
    @Test
    fun ac27ManageAccountsOpensSettingsAccounts() = runComposeUiTest {
        startWithFakes()
        app(DeviceType.Desktop, 1024.dp, 768.dp)
        awaitReal { "Anna Alpha" in entryDescription() }
        onNodeWithTag(NavigationAccountTestTag).performMouseInput { rightClick(center) }
        awaitReal { onAllNodes(hasTestTag(AccountSwitcherTags.MANAGE)).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag(AccountSwitcherTags.MANAGE).performClick()
        awaitReal { onAllNodes(hasTestTag("settings_pane_Accounts")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(TopLevelDestination.Settings, currentDestination())
        assertTrue(onAllNodes(hasTestTag(AccountSwitcherTags.SHEET)).fetchSemanticsNodes().isEmpty())

        // Another section, away and back through the navigation: no request, the section stays.
        onNodeWithTag("settings_section_Playback").performClick()
        awaitReal { onAllNodes(hasTestTag("settings_pane_Playback")).fetchSemanticsNodes().isNotEmpty() }
        item(TopLevelDestination.Home).performClick()
        waitForIdle()
        item(TopLevelDestination.Settings).performClick()
        awaitReal { onAllNodes(hasTestTag("settings_pane_Playback")).fetchSemanticsNodes().isNotEmpty() }
    }
}

private const val RealWaitSteps = 100
private const val RealWaitStepMs = 50L
