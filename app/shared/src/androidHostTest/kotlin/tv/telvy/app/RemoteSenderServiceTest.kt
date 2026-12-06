package tv.telvy.app

import android.Manifest
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import tv.telvy.core.common.DefaultDispatcherProvider
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.remote.api.sender.ApprovalState
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SavedScreenId
import tv.telvy.data.remote.api.sender.ScreenInfo
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.data.remote.api.sender.TvPlayback
import tv.telvy.data.remote.testing.FakeRemoteSender
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.feature.remote.sender.SenderVideoLookup
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** remote-sender §3.13 (PR-S3) on Android: service start/stop, intents, notification, session, permission gate. */
@RunWith(RobolectricTestRunner::class)
@Suppress("TooManyFunctions", "LargeClass")
class RemoteSenderServiceTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val sender = FakeRemoteSender()
    private val serviceState = SenderServiceState()
    private val activityStarted = MutableStateFlow(true)
    private val starts = mutableListOf<Intent>()
    private var startError: RuntimeException? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val logs = RecordingLogSink()
    private val previousSink = Log.sink
    private val clock = object : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(EPOCH_MS)
    }
    private lateinit var lookup: SenderVideoLookup
    private lateinit var background: AndroidSenderBackground

    @BeforeTest
    fun setUp() {
        Log.sink = logs
        Log.minLevel = LogLevel.Debug
        lookup = SenderVideoLookup(sender, FakeYouTubeSource(), clock)
        background = AndroidSenderBackground(
            context = context,
            serviceState = serviceState,
            activityStarted = activityStarted,
            scope = scope,
            loadTexts = { Texts },
            startService = { _, intent ->
                startError?.let { throw it }
                starts += intent
            },
        )
        startKoin {
            modules(
                module {
                    single { background }
                    single { serviceState }
                    single<RemoteSender> { sender }
                    single { lookup }
                    single<Clock> { clock }
                    single<DispatcherProvider> { DefaultDispatcherProvider }
                },
            )
        }
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        stopKoin()
        Log.sink = previousSink
        Log.minLevel = LogLevel.Warn
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun connected(
        approval: ApprovalState = ApprovalState.Active,
        state: TvPlayState = TvPlayState.Paused,
        online: Boolean = true,
    ) = SenderState.Connected(
        Tv,
        approval,
        screenOnline = online,
        playback = TvPlayback(
            videoId = Video,
            state = state,
            position = 30.seconds,
            positionAt = Instant.fromEpochMilliseconds(EPOCH_MS),
            duration = 100.seconds,
            volume = 40,
            muted = false,
            hasPrevious = false,
            hasNext = false,
        ),
        queue = null,
    )

    private var attached = false

    private fun startedService(): ServiceController<RemoteSenderService> {
        sender.state.value = connected()
        if (!attached) background.attach(sender)
        attached = true
        idle()
        val controller = Robolectric.buildService(RemoteSenderService::class.java, starts.last())
            .create()
            .startCommand(0, 1)
        idle()
        return controller
    }

    private fun ServiceController<RemoteSenderService>.send(intent: Intent, id: Int = 2) {
        get().onStartCommand(intent, 0, id)
        idle()
    }

    private fun action(name: String) = Intent(name).setClass(context, RemoteSenderService::class.java)

    // AC-S53 -------------------------------------------------------------------------------------------------------

    @Test
    fun senderAcS53StartsOnlyWhenActiveWhileAnActivityIsStarted() {
        activityStarted.value = false
        background.attach(sender)
        sender.state.value = connected(ApprovalState.WaitingForTv)
        idle()
        sender.state.value = connected()
        idle()
        assertTrue(starts.isEmpty(), "never from the background")
        sender.state.value = connected(ApprovalState.WaitingForTv)
        activityStarted.value = true
        idle()
        assertTrue(starts.isEmpty(), "never while WaitingForTv")
        sender.state.value = connected()
        idle()
        val start = starts.single()
        assertEquals(RemoteSenderService.ACTION_START, start.action)
        assertEquals(ComponentName(context, RemoteSenderService::class.java), start.component)
        serviceState.set(true)
        sender.state.value = connected(state = TvPlayState.Playing)
        idle()
        assertEquals(1, starts.size, "not again while it runs")
    }

    @Test
    fun senderAcS53ServiceRunsInTheForegroundAsConnectedDevice() {
        val controller = startedService()
        val service = controller.get()
        assertNotNull(shadowOf(service).lastForegroundNotification)
        assertEquals(SenderNotifications.NOTIFICATION_ID, shadowOf(service).lastForegroundNotificationId)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, service.foregroundServiceType)
        assertTrue(serviceState.running.value)
        controller.destroy()
        assertFalse(serviceState.running.value)
    }

    @Test
    fun senderAcS53NotificationActionNeverStartsTheService() {
        sender.state.value = connected()
        val controller = Robolectric.buildService(
            RemoteSenderService::class.java,
            action(RemoteSenderService.ACTION_TOGGLE),
        ).create().startCommand(0, 1)
        idle()
        assertNull(shadowOf(controller.get()).lastForegroundNotification)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        assertFalse(serviceState.running.value)
        assertTrue(sender.calls.isEmpty())
    }

    // AC-S54 -------------------------------------------------------------------------------------------------------

    @Test
    fun senderAcS54NotConnectedStopsTheServiceAndReleasesTheSession() {
        listOf(
            SenderState.Idle,
            SenderState.Lost(Tv, tv.telvy.data.remote.api.sender.LostReason.ScreenOffline),
            SenderState.Connecting(Tv),
        ).forEach { end ->
            starts.clear()
            val controller = startedService()
            sender.state.value = end
            idle()
            val shadow = shadowOf(controller.get())
            assertTrue(shadow.isStoppedBySelf, "$end")
            assertTrue(shadow.isForegroundStopped, "$end")
            assertTrue(shadow.notificationShouldRemoved, "$end")
            controller.destroy()
            assertFalse(serviceState.running.value)
        }
    }

    // AC-S58 -------------------------------------------------------------------------------------------------------

    @Test
    fun senderAcS58IntentsMapToCommandsAndIgnoreEverythingElse() {
        val controller = startedService()
        controller.send(Intent("tv.telvy.remote.sender.FORGET").setClass(context, RemoteSenderService::class.java))
        controller.send(Intent().setClass(context, RemoteSenderService::class.java))
        controller.send(action(RemoteSenderService.ACTION_START))
        assertTrue(sender.calls.isEmpty(), "unknown, empty and repeated start intents change nothing")

        controller.send(
            action(RemoteSenderService.ACTION_TOGGLE)
                .putExtra("command", "stopVideo")
                .putExtra("videoId", "aaaaaaaaaaa")
                .setData(Uri.parse("https://example.com/")),
        )
        assertEquals(listOf<SenderCommand>(SenderCommand.Play), sender.commands, "extras and data are ignored")
        sender.state.value = connected(state = TvPlayState.Playing)
        idle()
        controller.send(action(RemoteSenderService.ACTION_TOGGLE))
        controller.send(action(RemoteSenderService.ACTION_SEEK_BACK))
        controller.send(action(RemoteSenderService.ACTION_SEEK_FORWARD))
        assertEquals(
            listOf(
                SenderCommand.Play,
                SenderCommand.Pause,
                SenderCommand.SeekBy(-10.seconds),
                SenderCommand.SeekBy(10.seconds),
            ),
            sender.commands,
        )
        assertTrue(sender.calls.all { it == "background" }, "through sendFromBackground: ${sender.calls}")
        controller.send(action(RemoteSenderService.ACTION_DISCONNECT))
        assertEquals("disconnect", sender.calls.last())
        controller.destroy()
    }

    // AC-S56 -------------------------------------------------------------------------------------------------------

    private fun registerLauncher(): ComponentName {
        val launcher = ComponentName(context.packageName, "tv.telvy.MainActivity")
        val pm = shadowOf(context.packageManager)
        pm.addActivityIfNotPresent(launcher)
        pm.addIntentFilterForActivity(
            launcher,
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
        return launcher
    }

    private fun posted(): Notification {
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        return manager.getNotification(SenderNotifications.NOTIFICATION_ID)
    }

    @Suppress("LongMethod") // One notification, every field of AC-S56.
    @Test
    fun senderAcS56NotificationShowsOnlyWhatTheRemoteScreenShows() {
        val launcher = registerLauncher()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        lookup.remember(Fixtures.video.copy(id = Video, title = "Synthetic title", thumbnails = emptyList()))
        val controller = startedService()
        val notification = posted()
        val extras = notification.extras
        assertEquals("Synthetic title", extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("On Living room", extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(NotificationCompat.CATEGORY_TRANSPORT, notification.category)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(SenderNotifications.CHANNEL_ID, notification.channelId)
        val public = assertNotNull(notification.publicVersion)
        assertEquals("Telvy · Connected to a TV", public.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(public.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertFalse(public.extras.toString().contains("Synthetic title"), "the public version has no title")

        assertEquals(
            listOf("Back 10 seconds", "Play", "Forward 10 seconds", "Disconnect"),
            notification.actions.map { it.title.toString() },
        )
        val actions = listOf(
            RemoteSenderService.ACTION_SEEK_BACK,
            RemoteSenderService.ACTION_TOGGLE,
            RemoteSenderService.ACTION_SEEK_FORWARD,
            RemoteSenderService.ACTION_DISCONNECT,
        )
        notification.actions.zip(actions).forEach { (action, expected) ->
            val pending = shadowOf(action.actionIntent)
            assertTrue(pending.isImmutable, expected)
            assertTrue(pending.isService, expected)
            assertEquals(expected, pending.savedIntent.action)
            assertEquals(ComponentName(context, RemoteSenderService::class.java), pending.savedIntent.component)
            assertNull(pending.savedIntent.extras, expected)
        }
        val content = shadowOf(notification.contentIntent)
        assertTrue(content.isImmutable)
        assertTrue(content.isActivity)
        assertEquals(OpenTvRemoteAction, content.savedIntent.action)
        assertEquals(launcher, content.savedIntent.component)
        assertNull(content.savedIntent.extras)
        assertNull(content.savedIntent.data)

        @Suppress("DEPRECATION") // Bundle.get: every value, whatever its type.
        val everything = listOf(notification, public).joinToString("\n") { n ->
            n.extras.keySet().joinToString { key -> "$key=${n.extras.get(key)}" } +
                n.actions.orEmpty().joinToString { "${it.title} ${shadowOf(it.actionIntent).savedIntent.toUri(0)}" } +
                n.contentIntent?.let { shadowOf(it).savedIntent.toUri(0) }.orEmpty()
        }
        listOf(
            Video.value,
            Tv.id!!.value,
            SyntheticScreenId,
            SyntheticToken,
            SyntheticCode,
            SyntheticDeviceId,
            SyntheticAccount,
        )
            .forEach { assertFalse(it in everything, "leaks $it") }
        controller.destroy()
    }

    @Test
    fun senderAcS56ControlsOmittedWhileNotActiveAndNothingPlayingText() {
        registerLauncher()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val controller = startedService()
        sender.state.value = connected(ApprovalState.WaitingForTv)
        idle()
        assertEquals(listOf("Disconnect"), posted().actions.map { it.title.toString() })
        sender.state.value = connected().copy(playback = null)
        idle()
        assertEquals(
            "Connected to Living room",
            posted().extras.getCharSequence(Notification.EXTRA_TITLE).toString(),
        )
        assertEquals(
            "Nothing is playing on the TV",
            posted().extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        sender.state.value = SenderState.Reconnecting(Tv, 1)
        idle()
        assertEquals("Reconnecting…", posted().extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(listOf("Disconnect"), posted().actions.map { it.title.toString() })
        controller.destroy()
    }

    // AC-S60 / AC-S61 ----------------------------------------------------------------------------------------------

    private fun content(enabled: Boolean, state: TvPlayState = TvPlayState.Playing) = SenderNotificationContent(
        title = "Synthetic title",
        channel = "Synthetic channel",
        text = SenderNotificationText.OnTv,
        tvName = Tv.name,
        playback = connected(state = state).playback,
        controlsEnabled = enabled,
        thumbnails = emptyList(),
    )

    @Test
    fun senderAcS60SessionCommandsAreExactlyTheTable() {
        val actions = mutableListOf<SenderAction>()
        val player = RemoteTvPlayer(Looper.getMainLooper(), clock) { actions += it }
        player.update(content(enabled = true), null)
        idle()
        val all = (0..Player.COMMAND_RELEASE).filter { player.isCommandAvailable(it) }.toSet()
        assertEquals(
            setOf(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_STOP,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE,
            ),
            all,
        )
        listOf(
            Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_SET_VOLUME,
        ).forEach { assertFalse(player.isCommandAvailable(it), "$it") }
        assertEquals(DeviceInfo.PLAYBACK_TYPE_LOCAL, player.deviceInfo.playbackType)
        assertEquals(0, player.deviceInfo.maxVolume)
        assertEquals("Synthetic title", player.mediaMetadata.title.toString())
        assertEquals("Synthetic channel", player.mediaMetadata.artist.toString())
        assertEquals(RemoteTvPlayer.ITEM_UID, player.currentMediaItem?.mediaId, "never the video ID")
        assertTrue(player.playWhenReady)

        player.pause()
        player.play()
        player.seekBack()
        player.seekForward()
        player.seekTo(5_000)
        player.stop()
        idle()
        assertEquals(
            listOf(
                SenderAction.Pause,
                SenderAction.Play,
                SenderAction.SeekBack,
                SenderAction.SeekForward,
                SenderAction.Disconnect,
            ),
            actions,
        )

        player.update(content(enabled = false), null)
        idle()
        assertEquals(
            setOf(Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TIMELINE),
            (0..Player.COMMAND_RELEASE).filter { player.isCommandAvailable(it) }.toSet(),
            "controls unavailable while not Active",
        )
        player.release()
    }

    @Test
    fun senderAcS60PlayingOnlyWhileTheTvPlays() {
        val player = RemoteTvPlayer(Looper.getMainLooper(), clock) { }
        listOf(TvPlayState.Paused, TvPlayState.Buffering, TvPlayState.Ended, TvPlayState.Idle).forEach {
            player.update(content(enabled = true, state = it), null)
            idle()
            assertFalse(player.isPlaying, "$it")
        }
        player.update(content(enabled = true, state = TvPlayState.Playing), null)
        idle()
        assertTrue(player.isPlaying)
        player.release()
    }

    @Test
    fun senderAcS61OnlyTheNotificationTheSystemAndTelvyMayConnect() {
        val player = RemoteTvPlayer(Looper.getMainLooper(), clock) { }
        val tvSession = RemoteTvSession(context, player, null, Texts)
        fun info(pkg: String, uid: Int, hints: Bundle = Bundle.EMPTY) =
            MediaSession.ControllerInfo.createTestOnlyControllerInfo(pkg, 0, uid, 0, 0, false, hints, false)
        val session = tvSession.session
        val policy = controllerPolicy(context)
        val notificationHints = Bundle().apply {
            putBoolean("androidx.media3.session.MediaNotificationManager", true)
        }
        assertFalse(policy(session, info("com.example.listener", OTHER_UID)), "another app")
        assertFalse(policy(session, info("com.android.systemui", OTHER_UID)), "a non-system app named System UI")
        assertTrue(policy(session, info(context.packageName, Process.myUid(), notificationHints)), "media notification")
        assertTrue(policy(session, info(context.packageName, Process.myUid())), "Telvy itself")
        assertTrue(policy(session, info("android", Process.SYSTEM_UID)), "the system")
        assertTrue(
            isAllowedController(OTHER_UID, "com.android.systemui", Process.myUid()) { it == OTHER_UID },
            "System UI as a system app",
        )
        tvSession.release()
    }

    // AC-S62 -------------------------------------------------------------------------------------------------------

    @Test
    fun senderAcS62AskedOnceOnApi33AndNeverBelow() {
        val holder = tv.telvy.app.voice.VoiceActivityHolder()
        val gate = AndroidNotificationPermissionGate(context, holder, sdk = 33)
        assertTrue(gate.shouldAsk())
        assertFalse(gate.denied())
        gate.decline()
        assertFalse(gate.shouldAsk(), "never again")
        assertTrue(gate.denied(), "Linked TVs shows the hint")
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(gate.denied())
        val old = AndroidNotificationPermissionGate(context, holder, sdk = 32)
        context.getSharedPreferences("remote_sender", 0).edit().clear().commit()
        assertFalse(old.shouldAsk())
        assertFalse(old.denied())
    }

    @Test
    fun senderAcS62DeniedPermissionStillStartsTheService() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val controller = startedService()
        assertNotNull(shadowOf(controller.get()).lastForegroundNotification)
        assertTrue(serviceState.running.value)
        controller.destroy()
    }

    @Test
    fun senderAcS62GrantedLaterPostsTheNotification() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val controller = startedService()
        try {
            assertEquals(1, posted().actions.size, "only the foreground start's placeholder")
            shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            background.onPermissionResult()
            idle()
            assertEquals(4, posted().actions.size, "posted again with the content")
        } finally {
            controller.destroy()
        }
    }

    // AC-S64 -------------------------------------------------------------------------------------------------------

    @Test
    fun senderAcS64RefusedStartKeepsTheForegroundSenderAndLogsOnlyTheClass() {
        startError = ForegroundServiceStartNotAllowedException("synthetic $SyntheticScreenId")
        sender.state.value = connected()
        background.attach(sender)
        idle()
        assertTrue(starts.isEmpty())
        assertFalse(serviceState.running.value)
        assertTrue(sender.calls.isEmpty(), "the sender is untouched")
        val record = logs.entries.single { "Background control" in it.message }
        assertEquals("Background control unavailable: ForegroundServiceStartNotAllowedException", record.message)
        assertNull(record.throwable)
    }

    private companion object {
        const val EPOCH_MS = 1_780_000_000_000L
        const val OTHER_UID = 10_999
        const val SyntheticScreenId = "synthscreenSENDER0001xyz"
        const val SyntheticToken = "synthTOKENsender"
        const val SyntheticCode = "123456789012"
        const val SyntheticDeviceId = "synthDEVICEidSENDER0001"
        const val SyntheticAccount = "Synthetic Account"
        val Video = VideoId("dQw4w9WgXcQ")
        val Tv = ScreenInfo(SavedScreenId("synthLocalIdS53"), "Living room", ScreenKind.Telvy)
        val Texts = SenderNotificationTexts(
            channel = "TV remote",
            onTv = "On %1\$s",
            connected = "Connected to %1\$s",
            reconnecting = "Reconnecting…",
            publicText = "Telvy · Connected to a TV",
            videoOnTv = "Video on TV",
            nothingPlaying = "Nothing is playing on the TV",
            seekBack = "Back 10 seconds",
            seekForward = "Forward 10 seconds",
            play = "Play",
            pause = "Pause",
            disconnect = "Disconnect",
        )
    }
}
