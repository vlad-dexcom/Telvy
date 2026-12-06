package tv.telvy

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import okio.Path
import org.junit.runner.RunWith
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.test.verify.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.telvy.app.Distribution
import tv.telvy.app.RemoteSenderService
import tv.telvy.app.SenderNotificationIcon
import tv.telvy.app.SenderOpenRequests
import tv.telvy.app.SenderServiceState
import tv.telvy.app.appModules
import tv.telvy.app.remoteModule
import tv.telvy.app.remoteSenderModule
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.DefaultRemoteControl
import tv.telvy.data.remote.RemotePlatform
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemotePlaybackHub
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.sender.DefaultRemoteSender
import tv.telvy.feature.player.PlayerArgs
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.feature.settings.BackupCrypto
import tv.telvy.feature.settings.CrashLogActions
import tv.telvy.feature.settings.RemotePairingResetter
import tv.telvy.feature.settings.SettingsEnvironment
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/** remote-control AC-60 (Android): only Android TV loads the remote module; the TV graph verifies. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RemoteWiringTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun remoteControlAc60PhoneHasNoRemoteBindings() {
        val koin = startTelvy(context, flavorModule)
        assertNull(koin.getOrNull<RemotePlaybackHub>())
        assertNull(koin.getOrNull<RemoteControl>())
        assertNull(koin.getOrNull<RemotePairingResetter>())
    }

    /** remote-sender AC-S30: a phone gets exactly one sender and no receiver; the sender is created lazily. */
    @Test
    fun senderAcS30PhoneHasTheSenderAndNoReceiver() {
        val koin = startTelvy(context, flavorModule)
        val sender = koin.get<RemoteSender>()
        assertSame(koin.get<DefaultRemoteSender>(), sender)
        assertSame(sender, koin.get<RemoteSender>())
        assertNull(koin.getOrNull<RemoteControl>())
        assertNull(koin.getOrNull<DefaultRemoteControl>())
    }

    /** remote-sender AC-S30: a receiver (TV) configuration never creates the sender. */
    @Test
    fun senderAcS30TvHasNoSender() {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val koin = startTelvy(context, flavorModule)
        assertNotNull(koin.get<RemoteControl>())
        assertNull(koin.getOrNull<RemoteSender>())
        assertNull(koin.getOrNull<DefaultRemoteSender>())
        // remote-sender AC-S53: nothing on a receiver can start the background service.
        assertNull(koin.getOrNull<SenderServiceState>())
        assertNull(koin.getOrNull<SenderOpenRequests>())
        assertNull(koin.getOrNull<SenderNotificationIcon>())
    }

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun senderAcS30PhoneGraphVerifies() {
        module { includes(appModules(flavorModule) + remoteSenderModule) }.verify(extraTypes = verifyExtraTypes)
    }

    @Test
    fun remoteControlAc60TvHasExactlyOneRemoteControl() {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val koin = startTelvy(context, flavorModule)
        val remote = koin.get<RemoteControl>()
        assertSame(koin.get<DefaultRemoteControl>(), remote)
        assertSame(remote, koin.get<RemoteControl>())
        assertNotNull(koin.get<RemotePlaybackHub>())
        assertEquals(RemotePlatform.ANDROID_TV, koin.get<RemotePlatform>().screenName)
    }

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun remoteControlAc60TvGraphVerifies() {
        module { includes(appModules(flavorModule) + remoteModule) }.verify(extraTypes = verifyExtraTypes)
    }

    private val verifyExtraTypes: List<kotlin.reflect.KClass<*>> =
        listOf(
            Context::class,
            String::class,
            Boolean::class,
            Path::class,
            Distribution::class,
            HttpClientEngine::class,
            HttpClientConfig::class,
            SqlDriver::class,
            List::class,
            VideoId::class,
            ChannelId::class,
            PlaylistId::class,
            PlayerArgs::class,
            PlayerEngine::class,
            Function0::class,
            Function1::class,
            CoroutineContext::class,
            SettingsEnvironment::class,
            BackupCrypto::class,
            CrashLogActions::class,
            // DefaultRemoteControl's random source has a default value.
            Random::class,
            // DefaultRemoteSender: default sender name and the account-switch flow.
            kotlinx.coroutines.flow.Flow::class,
            // remote-sender PR-S3: AndroidSenderBackground (the not-debounced started state, test hooks).
            kotlinx.coroutines.flow.StateFlow::class,
            kotlin.jvm.functions.Function2::class,
        ) + flavorVerifyExtraTypes

    /**
     * remote-control AC-57 as amended by remote-sender AC-S57 (merged manifest of this variant): the three remote
     * control permissions plus exactly FOREGROUND_SERVICE, FOREGROUND_SERVICE_CONNECTED_DEVICE and POST_NOTIFICATIONS;
     * one non-exported `RemoteSenderService` of type connectedDevice; no wake lock, boot permission, other
     * foreground-service type, receiver or MediaSessionService from the remote modules. The full allow-list is
     * enforced on every variant's merged manifest by the build's manifest check (ManifestSecurityRules).
     */
    @Test
    fun remoteControlAc57ManifestAddsOnlyThePermissions() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
                PackageManager.GET_PROVIDERS or PackageManager.GET_ACTIVITIES,
        )
        val permissions = info.requestedPermissions.orEmpty().toSet()
        listOf(
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.CHANGE_WIFI_MULTICAST_STATE",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
            "android.permission.POST_NOTIFICATIONS",
        ).forEach { assert(it in permissions) { "$it not in $permissions" } }
        listOf("android.permission.WAKE_LOCK", "android.permission.RECEIVE_BOOT_COMPLETED").forEach {
            assert(it !in permissions) { it }
        }
        assertEquals(
            setOf("android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE"),
            permissions.filter { it.startsWith("android.permission.FOREGROUND_SERVICE") }.toSet(),
        )
        val services = info.services.orEmpty()
        val sender = services.single { it.name == "tv.telvy.app.RemoteSenderService" }
        assertEquals(false, sender.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, sender.foregroundServiceType)
        assert(services.none { it.name != sender.name && it.foregroundServiceType != 0 }) { "another FGS" }
        assert(services.none { "MediaSessionService" in it.name || "MediaLibraryService" in it.name })
        val receivers = info.receivers.orEmpty().map { it.name }
        assert(receivers.none { ".remote." in it || "MediaButtonReceiver" in it }) { receivers.toString() }
        val components = listOfNotNull(info.receivers, info.providers, info.activities)
            .flatMap { it.toList() }.map { it.name }
        assert(components.none { ".remote." in it }) { components.toString() }
        // No intent filter for the service: nothing outside the app resolves it.
        val resolved = context.packageManager.queryIntentServices(
            android.content.Intent(RemoteSenderService.ACTION_TOGGLE).setPackage(context.packageName),
            0,
        )
        assert(resolved.isEmpty()) { resolved.toString() }
    }
}
