package tv.telvy.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.ui.LocalRowProbe
import tv.telvy.core.ui.RowCompositionProbe
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * tv-performance AC-32: the personal Home re-creates every row when any row changes (`publish()`). A row whose
 * content did not change recomposes neither itself nor its cards.
 */
@OptIn(ExperimentalTestApi::class)
class HomePerformanceTest {
    private val previous = Locale.getDefault()
    private val probe = RowCompositionProbe()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    /**
     * tv-performance AC-32: row 2 loads its next page (two updates of the whole feed); row 1 does not recompose, and
     * no card that was already shown recomposes (the click lambdas and the row context stay equal).
     */
    @Test
    fun ac32PagingOneRowRecomposesNoOtherRow() = runComposeUiTest {
        val youtube = FakeAuthenticatedYouTube().apply {
            homeFeedResults = mapOf(
                HomeTopic.ForYou to feed(shelf("Recommended", 1..5, "r"), shelf("More", 1..3, "m", next = "more")),
            )
            sectionItemsResult = AppResult.Success(Page((4..6).map { entry(it, "m") }, next = null))
        }
        val auth = TestAuthRepository(accounts = listOf(accountA), active = accountA)
        val viewModel = HomeViewModel(TrendingSource(), auth = { auth }, youtube = { youtube })
        setContent {
            Box(Modifier.requiredSize(1920.dp, 1080.dp)) {
                CompositionLocalProvider(LocalRowProbe provides probe) {
                    TelvyRoot(deviceType = DeviceType.Tv) {
                        HomeScreen(viewModel, onOpenVideo = {}, onOpenChannel = {}, onOpenPlaylist = {}, onSignIn = {})
                    }
                }
            }
        }
        val paged = HomeTags.card(video(6, "m").id)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasTestTag(paged)).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        assertEquals(1, probe.rows["Recommended"], "row body compositions: ${probe.rows}")
        // The first card recomposes once more by design: its initial-focus modifier is dropped once focus landed.
        assertEquals(2, probe.cards[video(1, "r").id.value], "card r1: ${probe.cards}")
        for (n in 2..5) assertEquals(1, probe.cards[video(n, "r").id.value], "card r$n: ${probe.cards}")
        for (n in 1..3) assertEquals(1, probe.cards[video(n, "m").id.value], "card m$n: ${probe.cards}")
    }
}
