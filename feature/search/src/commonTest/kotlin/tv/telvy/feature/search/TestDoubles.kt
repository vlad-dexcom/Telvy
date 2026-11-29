package tv.telvy.feature.search

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings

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
