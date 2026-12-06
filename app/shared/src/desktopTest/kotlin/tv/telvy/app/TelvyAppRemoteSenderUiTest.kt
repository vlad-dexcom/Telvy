package tv.telvy.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.PlaylistRoute
import tv.telvy.core.navigation.RemoteSenderConnectRoute
import tv.telvy.core.navigation.RemoteSenderControlRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.VideoRoute
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SavedScreen
import tv.telvy.data.remote.api.sender.SavedScreenId
import tv.telvy.data.remote.api.sender.ScreenInfo
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TakeBackResult
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.api.sender.TvPlayback
import tv.telvy.data.remote.testing.FakeRemoteSender
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.player.PlaybackDefaults
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.remote.sender.RemoteSenderTags
import tv.telvy.feature.remote.sender.SenderControlViewModel
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import java.util.Collections
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * remote-sender PR-S2 in the app shell (phones): AC-S36 (mini-controller), AC-S37 (player cast button), AC-S39 (card
 * menus), AC-S41 (Linked TVs), AC-S50 (Watch on phone opens one PlayerRoute). TV and Desktop show nothing of it.
 */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions")
class TelvyAppRemoteSenderUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val sender = FakeRemoteSender()
    private val tv = ScreenInfo(SavedScreenId("local1"), "Living room", ScreenKind.Telvy)
    private val video = Fixtures.video.copy(
        id = PlayerFixtures.videoId,
        title = "Trending clip",
        thumbnails = emptyList()
    )
    private val controllers = Collections.synchronizedList(mutableListOf<FakePlayerController>())
    private val source = FakeYouTubeSource().apply {
        videoDetailsResult = AppResult.Success(
            VideoDetails(video, "", null, null, emptyList(), null, emptyList(), isUpcoming = false),
        )
        streamsResult = AppResult.Success(PlayerFixtures.streamInfo())
        relatedResult = AppResult.Success(emptyList<ContentItem>())
        trendingResult = AppResult.Success(Page(listOf(video), next = null))
        playlistResult = AppResult.Success(
            PlaylistPage(Fixtures.playlist.copy(id = PlaylistId("PLsample")), null, Page(listOf(video), next = null)),
        )
        playlistItemsResult = AppResult.Success(Page(emptyList(), next = null))
        searchSuggestionsResult = AppResult.Success(emptyList())
    }
    private val engine = object : PlayerEngine {
        override fun createController(): PlayerController = FakePlayerController().also { controllers += it }

        override val surfaceRenderer: VideoSurfaceRenderer = object : VideoSurfaceRenderer {
            @androidx.compose.runtime.Composable
            override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) {
                Box(modifier)
            }
        }
        override val frameRateController: FrameRateController = NoOpFrameRateController
        override val defaults: PlaybackDefaults = PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false)
    }

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private val openRequests = SenderOpenRequests()
    private val gate = object : NotificationPermissionGate {
        var asked = false
        var requests = 0
        override fun shouldAsk(): Boolean = !asked
        override fun denied(): Boolean = asked
        override suspend fun request() {
            asked = true
            requests++
        }
        override fun decline() {
            asked = true
        }
    }

    private val senderModule: Module = module {
        single<RemoteSender> { sender }
        single { openRequests }
        single<NotificationPermissionGate> { gate }
        includes(remoteSenderUiModule)
    }

    private fun startPhone(withSender: Boolean = true) {
        val fakes = module {
            single<YouTubeSource> { source }
            single<PlayerEngine> { engine }
        }
        if (withSender) start(fakes, senderModule) else start(fakes)
    }

    private fun connected(
        approval: ApprovalState = ApprovalState.Active,
        videoId: VideoId? = PlayerFixtures.videoId,
    ) = SenderState.Connected(
        tv,
        approval,
        screenOnline = true,
        playback = TvPlayback(
            videoId, TvPlayState.Paused, 30.seconds, Instant.fromEpochMilliseconds(0), 100.seconds, 40, false,
            hasPrevious = false, hasNext = false,
        ),
        queue = null,
    )

    /** Waits in real time: view models without a Main dispatcher run on Dispatchers.Default here. */
    private fun ComposeUiTest.awaitReal(message: String, condition: () -> Boolean) {
        repeat(REAL_WAIT_STEPS) {
            waitForIdle()
            if (condition()) return
            Thread.sleep(REAL_WAIT_STEP_MS)
        }
        waitForIdle()
        assertTrue(condition(), message)
    }

    private fun ComposeUiTest.exists(tag: String): Boolean = onAllNodes(
        hasTestTag(tag)
    ).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.on(route: kotlin.reflect.KClass<*>): Boolean =
        runOnIdle { nav.currentDestination?.hasRoute(route) == true }

    /**
     * AC-S36: on top-level destinations only, while connected; like the bottom bar it takes layout space, so the
     * destination (its content and sheets) ends above it, and it sits above the bottom bar; a tap opens the remote
     * screen.
     */
    @Test
    fun senderAcS36MiniControllerOnTopLevelDestinationsOnly() = runDesktopComposeUiTest(400, 800) {
        startPhone()
        var bottom: Dp = 0.dp
        var area = androidx.compose.ui.geometry.Rect.Zero
        setContent {
            nav = rememberNavController()
            val scope = rememberCoroutineScope()
            val ui = remember { SenderUi(SenderControlViewModel(sender, source, Clock.System), scope) }
            Box(Modifier.requiredSize(400.dp, 800.dp)) {
                CompositionLocalProvider(LocalSenderUi provides ui) {
                    TelvyAppContent(Modifier, DeviceType.Phone, nav) {
                        composable<HomeRoute> {
                            bottom = safeContentPadding.calculateBottomPadding()
                            Box(
                                Modifier.fillMaxSize().onGloballyPositioned { area = it.boundsInRoot() },
                            )
                        }
                        composable<VideoRoute> { Box(Modifier.fillMaxSize()) }
                        remoteSenderDestinations(nav)
                    }
                }
            }
        }
        waitForIdle()
        val idleBottom = bottom
        assertTrue(!exists(RemoteSenderTags.MINI), "hidden while Idle")
        sender.state.value = connected()
        awaitReal("mini shown") { exists(RemoteSenderTags.MINI) }
        val mini = onNodeWithTag(RemoteSenderTags.MINI).getBoundsInRoot()
        val bar = onNodeWithTag(navigationTestTag(NavigationLayout.BottomBar))
            .getBoundsInRoot()
        assertTrue(mini.bottom <= bar.top, "above the bottom bar: $mini / $bar")
        assertEquals(idleBottom, bottom, "the destination's own padding is unchanged")
        val density = onRoot().fetchSemanticsNode().layoutInfo.density.density
        assertTrue(area.bottom / density <= mini.top.value + 0.5f, "content ends above the mini: $area / $mini")
        assertTrue(mini.bottom - mini.top >= 64.dp)
        runOnIdle { nav.navigate(VideoRoute("aaaaaaaaaaa")) }
        waitForIdle()
        assertTrue(!exists(RemoteSenderTags.MINI), "not on a detail route")
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        onNodeWithTag(RemoteSenderTags.MINI).performClick()
        waitForIdle()
        assertTrue(on(RemoteSenderControlRoute::class))
        sender.state.value = SenderState.Idle
        runOnIdle { nav.popBackStack() }
        awaitReal("hidden again") { !exists(RemoteSenderTags.MINI) }
    }

    /**
     * AC-S37: the player's cast button (Phone) opens the sheet; "Play on TV from ‹position›" sends PlayQueue with the
     * player's video and position, pauses the local player and opens the remote screen; Back returns to the player.
     */
    @Test
    fun senderAcS37PlayerCastButtonSendsAndPausesTheLocalPlayer() = runDesktopComposeUiTest(400, 800) {
        startPhone()
        sender.state.value = connected()
        app(DeviceType.Phone, 400.dp, 800.dp)
        runOnIdle { nav.navigate(PlayerRoute(PlayerFixtures.videoId.value)) }
        awaitReal(
            "player loaded"
        ) { controllers.isNotEmpty() && controllers.last().commands.any { it.startsWith("load(") } }
        runOnIdle { controllers.last().becomeReady() }
        awaitReal("cast button") { exists(RemoteSenderTags.BUTTON) }
        onNodeWithTag(RemoteSenderTags.BUTTON).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("sheet") { exists(RemoteSenderTags.PLAY_SHEET) }
        onNodeWithTag(RemoteSenderTags.PLAY_FROM_POSITION).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("remote screen") { on(RemoteSenderControlRoute::class) }
        val command = sender.commands.single() as SenderCommand.PlayQueue
        assertEquals(listOf(PlayerFixtures.videoId), command.videoIds)
        assertEquals(0, command.currentIndex)
        assertTrue(controllers.last().commands.contains("pause"), "${controllers.last().commands}")
        runOnIdle { nav.popBackStack() }
        waitForIdle()
        assertTrue(on(PlayerRoute::class), "Back returns to the paused player")
        assertEquals(1, controllers.size)
    }

    /** AC-S37: not connected → Connect to TV first; after Active the sheet opens over the player. */
    @Test
    fun senderAcS37NotConnectedOpensConnectFirst() = runDesktopComposeUiTest(400, 800) {
        startPhone()
        app(DeviceType.Phone, 400.dp, 800.dp)
        runOnIdle { nav.navigate(PlayerRoute(PlayerFixtures.videoId.value)) }
        awaitReal("cast button") { exists(RemoteSenderTags.BUTTON) }
        onNodeWithTag(RemoteSenderTags.BUTTON).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("connect screen") { on(RemoteSenderConnectRoute::class) }
        onNodeWithTag(RemoteSenderTags.saved(0)).assertDoesNotExist()
        sender.savedScreens.value = listOf(SavedScreen(tv.id!!, tv.name, tv.kind, Instant.fromEpochMilliseconds(0)))
        awaitReal("saved TV") { exists(RemoteSenderTags.saved(0)) }
        sender.state.value = connected(ApprovalState.WaitingForTv)
        onNodeWithTag(RemoteSenderTags.saved(0)).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("waiting") { exists(RemoteSenderTags.WAITING) }
        sender.state.value = connected()
        awaitReal("back on the player with the sheet") { on(PlayerRoute::class) && exists(RemoteSenderTags.PLAY_SHEET) }
    }

    /** AC-S39: Play on TV / Add to TV queue in card menus only while Active, after "Go to channel". */
    @Test
    fun senderAcS39CardMenuEntriesOnlyWhileActive() = runDesktopComposeUiTest(400, 800) {
        startPhone()
        sender.state.value = connected(ApprovalState.WaitingForTv)
        app(DeviceType.Phone, 400.dp, 800.dp)
        val card = "playlist:item:${PlayerFixtures.videoId.value}"
        runOnIdle { nav.navigate(PlaylistRoute("PLsample")) }
        awaitReal("playlist card") { exists(card) }
        assertEquals(listOf("Go to channel"), actions(card))
        sender.state.value = connected()
        awaitReal("entries") { actions(card).size == 3 }
        assertEquals(listOf("Go to channel", "Play on TV", "Add to TV queue"), actions(card))
        customAction(card, "Add to TV queue")
        awaitReal("queued") { sender.commands.isNotEmpty() }
        assertEquals(SenderCommand.AddToQueue(PlayerFixtures.videoId), sender.commands.last())
        customAction(card, "Play on TV")
        awaitReal("remote screen") { on(RemoteSenderControlRoute::class) }
        assertEquals(
            SenderCommand.PlayQueue(listOf(PlayerFixtures.videoId), 0, null, Duration.ZERO),
            sender.commands.last(),
        )
        // Home uses the same slot.
        runOnIdle { nav.navigate(HomeRoute) }
        val home = "home_card_${PlayerFixtures.videoId.value}"
        awaitReal("home card entries") { exists(home) && actions(home).size == 3 }
        assertEquals(listOf("Go to channel", "Play on TV", "Add to TV queue"), actions(home))
    }

    /** AC-S39: TV and Desktop menus are unchanged (no sender). */
    @Test
    fun senderAcS39NoEntriesOnTvAndDesktop() {
        listOf(DeviceType.Tv to (960 to 540), DeviceType.Desktop to (1024 to 768)).forEach { (device, size) ->
            runDesktopComposeUiTest(size.first, size.second) {
                startPhone()
                sender.state.value = connected()
                app(device, size.first.dp, size.second.dp)
                val card = "playlist:item:${PlayerFixtures.videoId.value}"
                runOnIdle { nav.navigate(PlaylistRoute("PLsample")) }
                awaitReal("playlist card") { exists(card) }
                assertEquals(listOf("Go to channel"), actions(card))
                tearDown()
            }
        }
    }

    /** AC-S41: "Linked TVs" on Phone with Forget and Forget all (after confirmation); absent without the sender. */
    @Test
    fun senderAcS41LinkedTvsOnPhoneOnly() = runDesktopComposeUiTest(400, 800) {
        startPhone()
        sender.savedScreens.value = listOf(
            SavedScreen(SavedScreenId("a"), "Bedroom", ScreenKind.Telvy, Instant.fromEpochMilliseconds(2)),
            SavedScreen(SavedScreenId("b"), "Kitchen", ScreenKind.YouTube, Instant.fromEpochMilliseconds(1)),
        )
        app(DeviceType.Phone, 400.dp, 800.dp)
        awaitReal("sender ready") { senderReady() }
        runOnIdle { nav.navigate(SettingsRoute) }
        awaitReal("section") { exists("settings_section_LinkedTvs") }
        onNodeWithTag("settings_section_LinkedTvs").performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("content") { exists(RemoteSenderTags.LINKED_FORGET_ALL) }
        onNodeWithTag(RemoteSenderTags.forgetSaved(1)).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("forget") { sender.calls.contains("forget:b") }
        onNodeWithTag(RemoteSenderTags.LINKED_FORGET_ALL).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("confirmation") { exists("settings_confirm") }
        assertTrue(sender.calls.count { it.startsWith("forget:") } == 1, "nothing before the confirmation")
        onNodeWithTag("settings_confirm").performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("forget all") { sender.calls.contains("forget:a") && sender.calls.count { it == "forget:b" } == 2 }
    }

    @Test
    fun senderAcS41NoLinkedTvsWithoutTheSender() = runDesktopComposeUiTest(400, 800) {
        startPhone(withSender = false)
        app(DeviceType.Phone, 400.dp, 800.dp)
        runOnIdle { nav.navigate(SettingsRoute) }
        awaitReal("settings") { exists("settings_section_Privacy") }
        assertTrue(!exists("settings_section_LinkedTvs"))
    }

    /** AC-S50: Watch on phone from the remote screen opens one PlayerRoute (replacePlayer) at the TV's position. */
    @Test
    fun senderAcS50WatchOnPhoneOpensOnePlayerRoute() = runDesktopComposeUiTest(400, 800) {
        startPhone()
        sender.state.value = connected()
        sender.takeBackResult = TakeBackResult.Open(PlayerFixtures.videoId, null, 42.seconds, tvUpdated = true)
        app(DeviceType.Phone, 400.dp, 800.dp)
        runOnIdle { nav.navigate(PlayerRoute("bbbbbbbbbbb")) }
        waitForIdle()
        runOnIdle { nav.navigate(RemoteSenderControlRoute) }
        awaitReal("remote screen and title") {
            exists(RemoteSenderTags.WATCH_ON_PHONE) &&
                onAllNodes(hasText("Trending clip")).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(RemoteSenderTags.WATCH_ON_PHONE).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("sheet") { exists(RemoteSenderTags.TAKE_BACK_STOP) }
        onNodeWithTag(RemoteSenderTags.TAKE_BACK_STOP).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("player") { on(PlayerRoute::class) }
        val players = runOnIdle { nav.currentBackStack.value.filter { it.destination.hasRoute<PlayerRoute>() } }
        assertEquals(1, players.size)
        assertEquals(
            PlayerRoute(PlayerFixtures.videoId.value, null, 42_000),
            runOnIdle { nav.currentBackStackEntry!!.toRoute<PlayerRoute>() },
        )
        assertEquals("takeBack:Stop", sender.calls.last())
    }

    /** AC-S59: the notification's OPEN_TV_REMOTE opens the remote screen only while a TV is connected. */
    @Test
    fun senderAcS59OpenTvRemoteOnlyWhileConnected() = runDesktopComposeUiTest(400, 800) {
        startPhone()
        gate.asked = true
        app(DeviceType.Phone, 400.dp, 800.dp)
        awaitReal("sender ready") { senderReady() }
        openRequests.post()
        waitForIdle()
        Thread.sleep(REAL_WAIT_STEP_MS)
        waitForIdle()
        assertTrue(on(HomeRoute::class), "Idle: just shows the app")
        sender.state.value = connected(ApprovalState.WaitingForTv)
        openRequests.post()
        awaitReal("remote screen") { on(RemoteSenderControlRoute::class) }
    }

    /**
     * AC-S62: at the first Active connection a one-line rationale, then the system request on Continue; asked once
     * (Not now ends the prompts as well).
     */
    @Test
    fun senderAcS62NotificationRationaleOnceAtTheFirstActiveConnection() = runDesktopComposeUiTest(400, 800) {
        startPhone()
        sender.state.value = connected(ApprovalState.WaitingForTv)
        app(DeviceType.Phone, 400.dp, 800.dp)
        awaitReal("sender ready") { senderReady() }
        assertTrue(!exists(SenderPromptTags.NOTIFICATIONS), "not before Active")
        sender.state.value = connected()
        awaitReal("rationale") { exists(SenderPromptTags.NOTIFICATIONS) }
        val rationale = hasText("Show TV controls in notifications and on the lock screen")
        assertTrue(onAllNodes(rationale).fetchSemanticsNodes().isNotEmpty())
        onNodeWithTag(SenderPromptTags.CONTINUE).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("requested") { gate.requests == 1 }
        assertTrue(!exists(SenderPromptTags.NOTIFICATIONS))
        sender.state.value = SenderState.Idle
        waitForIdle()
        sender.state.value = connected()
        waitForIdle()
        Thread.sleep(REAL_WAIT_STEP_MS)
        waitForIdle()
        assertTrue(!exists(SenderPromptTags.NOTIFICATIONS), "asked once")
        assertEquals(1, gate.requests)
    }

    @Test
    fun senderAcS62NotNowNeverAsksAgain() = runDesktopComposeUiTest(400, 800) {
        startPhone()
        sender.state.value = connected()
        app(DeviceType.Phone, 400.dp, 800.dp)
        awaitReal("rationale") { exists(SenderPromptTags.NOTIFICATIONS) }
        onNodeWithTag(SenderPromptTags.NOT_NOW).performSemanticsAction(SemanticsActions.OnClick)
        awaitReal("dismissed") { !exists(SenderPromptTags.NOTIFICATIONS) }
        assertEquals(0, gate.requests)
        assertTrue(!gate.shouldAsk())
    }

    /**
     * AC-S42: the sender routes are registered without deep links, and external requests (the only path from outside
     * into navigation) never name them.
     */
    @Test
    fun senderAcS42NoDeepLinksToSenderRoutes() {
        val sources = java.io.File("src").walkTopDown().filter { it.extension == "kt" && "Test" !in it.path }.toList()
        val destinations = sources.single { it.name == "RemoteSenderUi.kt" }.readText()
        assertTrue("composable<RemoteSenderConnectRoute> {" in destinations)
        assertTrue("composable<RemoteSenderControlRoute> {" in destinations)
        assertTrue("deepLinks" !in destinations && "navDeepLink" !in destinations)
        sources.filter { it.name.startsWith("External") }.forEach {
            assertTrue("RemoteSender" !in it.readText(), it.name)
        }
    }

    private fun ComposeUiTest.senderReady(): Boolean = runOnIdle {
        runCatching { org.koin.mp.KoinPlatform.getKoin().get<RemoteSender>() }.isSuccess
    }

    private fun ComposeUiTest.actions(tag: String): List<String> =
        onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().first().config.getOrNull(SemanticsActions.CustomActions)
            .orEmpty()
            .map { it.label }.filter { it != "More options" }

    private fun ComposeUiTest.customAction(tag: String, label: String) {
        val action = onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .first { it.label == label }
        runOnIdle { action.action() }
        waitForIdle()
    }

    private companion object {
        const val REAL_WAIT_STEPS = 100
        const val REAL_WAIT_STEP_MS = 50L
    }
}
