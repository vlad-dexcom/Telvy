package tv.telvy.feature.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.feature.search.voice.MicPermission
import tv.telvy.feature.search.voice.MicPermissionResult
import tv.telvy.feature.search.voice.VoiceEvent
import tv.telvy.feature.search.voice.VoiceInput

internal class InMemoryHistory : SearchHistoryRepository {
    val entries = MutableStateFlow(emptyList<String>())

    override fun observe(limit: Int): Flow<List<String>> = entries.map { it.take(limit) }

    override suspend fun add(query: String) {
        entries.value = listOf(query) + (entries.value - query)
    }

    override suspend fun remove(query: String) {
        entries.value -= query
    }

    override suspend fun clear() {
        entries.value = emptyList()
    }
}

internal class InMemorySettings : Settings {
    private val values = MutableStateFlow<Map<String, Any?>>(emptyMap())

    @Suppress("UNCHECKED_CAST")
    override fun <T> observe(key: SettingKey<T>): Flow<T> = values.map { (it[key.name] ?: key.default) as T }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> get(key: SettingKey<T>): T = (values.value[key.name] ?: key.default) as T

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        values.value += key.name to value
    }

    override suspend fun reset(key: SettingKey<*>) {
        values.value -= key.name
    }
}

/** Recording [VoiceInput]: each [listen] opens a session fed by [send]; cancellation of a session is counted. */
internal class FakeVoiceInput(
    var available: Boolean = true,
    var permission: MicPermission = MicPermission.Granted,
    var requestResult: MicPermissionResult = MicPermissionResult.Granted,
) : VoiceInput {
    val calls = mutableListOf<String>()
    var settingsResult = true
    var cancellations = 0
        private set
    private val sessions = mutableListOf<Channel<VoiceEvent>>()

    override fun isAvailable(): Boolean = available

    override fun micPermission(): MicPermission = permission

    override suspend fun requestMicPermission(): MicPermissionResult {
        calls += "request"
        return requestResult
    }

    override fun openAppSettings(): Boolean {
        calls += "settings"
        return settingsResult
    }

    override fun listen(languageTag: String?): Flow<VoiceEvent> = flow {
        calls += "listen($languageTag)"
        val events = Channel<VoiceEvent>(Channel.UNLIMITED)
        sessions += events
        try {
            for (event in events) {
                emit(event)
                if (event is VoiceEvent.Final || event is VoiceEvent.Failed) return@flow
            }
        } catch (e: CancellationException) {
            cancellations++
            throw e
        }
    }

    fun send(event: VoiceEvent) {
        sessions.last().trySend(event)
    }

    val requests: Int get() = calls.count { it == "request" }
    val listens: Int get() = calls.count { it.startsWith("listen(") }
}
