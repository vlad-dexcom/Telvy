@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.network.NetworkConfig
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.remote.api.AppVisibility
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.testing.FakeLoungeServer
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

class MapSettings(initial: Map<SettingKey<*>, Any> = emptyMap()) : Settings {
    val values = MutableStateFlow(initial)

    /** Every key ever written (AC-5: nothing of the pairing data goes here). */
    val written = mutableListOf<String>()

    @Suppress("UNCHECKED_CAST")
    override fun <T> observe(key: SettingKey<T>): Flow<T> = values.map { (it[key] as T?) ?: key.default }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> get(key: SettingKey<T>): T = (values.value[key] as T?) ?: key.default

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        written += key.name
        values.value = values.value + (key to value as Any)
    }

    override suspend fun reset(key: SettingKey<*>) {
        values.value = values.value - key
    }
}

class TestVisibility(foreground: Boolean) : AppVisibility {
    override val isForeground: MutableStateFlow<Boolean> = MutableStateFlow(foreground)
}

/** A [DefaultRemoteControl] on a [FakeLoungeServer], all in the virtual time of [scope]. */
@Suppress("LongParameterList")
class RemoteEnv(
    val scope: TestScope,
    enabled: Boolean = true,
    foreground: Boolean = true,
    val storage: SecureStorage = InMemorySecureStorage(),
    val isReceiver: Boolean = true,
    val discovery: RemoteDiscovery = RemoteDiscovery.None,
    discoveryEnabled: Boolean = true,
) {
    val dispatcher = StandardTestDispatcher(scope.testScheduler)
    val clock = object : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(EPOCH_MS + scope.testScheduler.currentTime)
    }
    val logs = RecordingLogSink().also {
        Log.sink = it
        Log.minLevel = LogLevel.Debug
    }
    val server = FakeLoungeServer(clock, dispatcher)
    val settings = MapSettings(
        mapOf(AppSettings.RemoteControlEnabled to enabled, AppSettings.RemoteDiscoveryEnabled to discoveryEnabled),
    )
    val visibility = TestVisibility(foreground)
    val hub = DefaultRemotePlaybackHub()
    val client = createLoungeHttpClient(NetworkConfig(userAgent = "Telvy/test", maxRetries = 0), server.engine)
    val commands = mutableListOf<RemoteCommand>()
    private var created: DefaultRemoteControl? = null

    val remote: DefaultRemoteControl get() = checkNotNull(created) { "call start()" }

    fun start(): DefaultRemoteControl {
        created?.close()
        val control = DefaultRemoteControl(
            settings = settings,
            secureStorage = storage,
            visibility = visibility,
            hub = hub,
            httpClient = client,
            discovery = discovery,
            platform = RemotePlatform(isReceiver, "Telvy (macOS)"),
            dispatchers = TestDispatcherProvider(dispatcher),
            clock = clock,
            random = Random(SEED),
        )
        created = control
        if (collector == null) {
            collector = scope.backgroundScope.launch(dispatcher) { hub.commands.collect { commands += it } }
        }
        settle()
        return control
    }

    private var collector: kotlinx.coroutines.Job? = null

    fun stop() {
        created?.close()
        created = null
        settle()
    }

    fun settle() {
        repeat(SETTLE_ROUNDS) { scope.runCurrent() }
    }

    fun advance(duration: Duration) {
        scope.advanceTimeBy(duration)
        settle()
    }

    val state: RemoteControlState get() = remote.state.value
    val running: RemoteControlState.Running get() = state as RemoteControlState.Running
    val requests: List<PairingRequest> get() = remote.pairingRequests.value

    fun paths(): List<String> = server.requests.map { it.path }

    fun count(path: String): Int = server.requests.count { it.path == path }

    companion object {
        const val EPOCH_MS = 1_800_000_000_000L
        const val SEED = 7
        const val SETTLE_ROUNDS = 5
    }
}

/** Runs [block] with a started environment and always closes it (its loops never end on their own). */
suspend fun TestScope.withRemote(
    env: RemoteEnv = RemoteEnv(this),
    start: Boolean = true,
    block: suspend RemoteEnv.() -> Unit,
) {
    if (start) env.start()
    try {
        env.block()
    } finally {
        env.stop()
        Log.minLevel = LogLevel.Warn
    }
}
